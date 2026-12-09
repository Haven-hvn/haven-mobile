package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import haven.mobile.core.wallet.WalletSession
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Minimal in-app Uniswap v3 trading for gate tokens.
 *
 * Scope is the gate token each item already carries (address + chain stamped on
 * its Arkiv entity): buy it with ETH or sell it back, against the token's
 * WETH pool when one exists. No token picker, no routing-Abstraction layer, no
 * price guarantees beyond the quote at execution time. Replaces the Mint Club
 * bonding-curve execution — for premiere tokens that means a launch with no
 * Uniswap pool simply has nothing to quote yet, and the panel says so.
 *
 * Quotes are read-only `eth_call`s: `QuoterV2.quoteExactInput` over the packed
 * single-hop path, trying each fee tier until one quotes (that discovered fee
 * is then the pool). Execution goes through the connected wallet
 * ([WalletSession.sendTransaction]) to `SwapRouter02.exactInputSingle`, with
 * an ERC-20 approve first on sells when allowance is short. Per-chain
 * deployments are the official Uniswap v3 addresses (verified against each
 * contract's `factory()` on-chain before hardcoding).
 */
object UniswapTrade {

    /** `QuoterV2` per chain. */
    fun quoterAddress(chain: HavenChain): String = when (chain) {
        HavenChain.ETH_MAINNET, HavenChain.ARBITRUM_ONE, HavenChain.OPTIMISM_MAINNET ->
            "0x61fFE014bA17989E743c5F6cB21bF9697530B21e"
        HavenChain.BASE_MAINNET -> "0x3d4e44Eb1374240CE5F1B871ab261CD16335B76a"
        HavenChain.ETH_SEPOLIA -> "0xEd1f6473345F45b75F8179591dd5bA1888cf2FB3"
    }

    /** `SwapRouter02` per chain. */
    fun routerAddress(chain: HavenChain): String = when (chain) {
        HavenChain.ETH_MAINNET, HavenChain.ARBITRUM_ONE, HavenChain.OPTIMISM_MAINNET ->
            "0x68b3465833fb72A70ecDF485E0e4C7bD8665Fc45"
        HavenChain.BASE_MAINNET -> "0x2626664c2603336E57B271c5C0b26F421741e481"
        HavenChain.ETH_SEPOLIA -> "0x3bFA4769FB09eefC5a80d6E87c3B9C650f7Ae48E"
    }

    /** Wrapped native token (the ETH side of every pool we quote). */
    fun wethAddress(chain: HavenChain): String = when (chain) {
        HavenChain.ETH_MAINNET -> "0xC02aaA39b223FE8D0A0e5C4F27eAD9083C756Cc2"
        HavenChain.BASE_MAINNET, HavenChain.OPTIMISM_MAINNET ->
            "0x4200000000000000000000000000000000000006"
        HavenChain.ARBITRUM_ONE -> "0x82aF49447D8a07e3bd95BD0d56f35241523fBab1"
        HavenChain.ETH_SEPOLIA -> "0xfff9976782d46cc05630d1f6ebab18b2324d6b14"
    }

    /** First public RPC per chain (matches the SDK's built-in lists). */
    fun rpcUrl(chain: HavenChain): String = when (chain) {
        HavenChain.ETH_MAINNET -> "https://ethereum-rpc.publicnode.com"
        HavenChain.BASE_MAINNET -> "https://base-rpc.publicnode.com"
        HavenChain.ARBITRUM_ONE -> "https://arbitrum-rpc.publicnode.com"
        HavenChain.OPTIMISM_MAINNET -> "https://optimism-rpc.publicnode.com"
        HavenChain.ETH_SEPOLIA -> "https://ethereum-sepolia-rpc.publicnode.com"
    }

    // Selectors: keccak(sig)[0..4], verified against the deployed contracts.
    const val SEL_QUOTE_EXACT_INPUT = "cdca1753" // quoteExactInput(bytes,uint256)
    const val SEL_EXACT_INPUT_SINGLE = "414bf389" // exactInputSingle((address,address,uint24,address,uint256,uint256,uint256,uint160))
    const val SEL_APPROVE = "095ea7b3" // approve(address,uint256)
    const val SEL_ALLOWANCE = "dd62ed3e" // allowance(address,address)
    const val SEL_DECIMALS = "313ce567" // decimals()

    /** Fee tiers tried, in order, when discovering a token's pool by quoting. */
    val FEE_TIERS = listOf(3000, 500, 10000, 100)

    const val DEFAULT_SLIPPAGE_BPS = 100
    private const val DEADLINE_SECONDS = 300L
    val MAX_UINT: BigInteger = BigInteger.valueOf(2).pow(256).subtract(BigInteger.ONE)

    fun encAddress(value: String): String {
        val clean = value.trim().removePrefix("0x").lowercase()
        require(clean.length == 40 && clean.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Not an address: $value"
        }
        return clean.padStart(64, '0')
    }

    fun encUint(value: BigInteger): String {
        require(value.signum() >= 0) { "Negative uint: $value" }
        return value.toString(16).padStart(64, '0')
    }

    private fun encUint(value: Long): String = encUint(BigInteger.valueOf(value))

    /** Packed single-hop path: tokenIn (20B) ‖ fee (3B) ‖ tokenOut (20B), as hex without `0x`. */
    fun swapPath(tokenIn: String, fee: Int, tokenOut: String): String {
        fun addrBytes(a: String): String {
            val clean = a.trim().removePrefix("0x").lowercase()
            require(clean.length == 40 && clean.all { it in '0'..'9' || it in 'a'..'f' }) {
                "Not an address: $a"
            }
            return clean
        }
        return addrBytes(tokenIn) + fee.toString(16).padStart(6, '0') + addrBytes(tokenOut)
    }

    /** `quoteExactInput(bytes path, uint256 amountIn)` calldata. */
    fun quotePathCalldata(tokenIn: String, fee: Int, tokenOut: String, amountIn: BigInteger): String {
        val path = swapPath(tokenIn, fee, tokenOut)
        val paddedPath = path.padEnd(((path.length + 63) / 64) * 64, '0')
        // Head: offset to the bytes tail (64 = two head words), then amountIn.
        return "0x$SEL_QUOTE_EXACT_INPUT" + encUint(64) + encUint(amountIn) + encUint(43) + paddedPath
    }

    /**
     * `exactInputSingle((address,address,uint24,address,uint256,uint256,uint256,uint160))` calldata:
     * tokenIn, tokenOut, fee, recipient, deadline, amountIn, amountOutMinimum, sqrtPriceLimitX96 (0).
     */
    fun exactInputSingleCalldata(
        tokenIn: String,
        tokenOut: String,
        fee: Int,
        recipient: String,
        deadlineSeconds: Long,
        amountIn: BigInteger,
        amountOutMinimum: BigInteger,
    ): String =
        "0x$SEL_EXACT_INPUT_SINGLE" + encUint(32) +
            encAddress(tokenIn) + encAddress(tokenOut) + encUint(fee.toLong()) +
            encAddress(recipient) + encUint(deadlineSeconds) + encUint(amountIn) +
            encUint(amountOutMinimum) + encUint(0)

    /** `approve(address,uint256)` calldata. */
    fun approveCalldata(spender: String, amount: BigInteger): String =
        "0x$SEL_APPROVE${encAddress(spender)}${encUint(amount)}"

    /** `allowance(address,address)` call data for `eth_call`. */
    fun allowanceCalldata(owner: String, spender: String): String =
        "0x$SEL_ALLOWANCE${encAddress(owner)}${encAddress(spender)}"

    /** Parses "1.5" into base units for [decimals]. Null when malformed or non-positive. */
    fun parseAmount(text: String, decimals: Int = 18): BigInteger? {
        val clean = text.trim().replace(",", ".")
        if (clean.isEmpty()) return null
        val bd = runCatching { BigDecimal(clean) }.getOrNull() ?: return null
        if (bd.signum() <= 0) return null
        if (bd.scale() > decimals) return null
        return try {
            bd.movePointRight(decimals).toBigIntegerExact()
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** Amount-out floor after [slippageBps] of protection. */
    fun minWithSlippage(amountOut: BigInteger, slippageBps: Int = DEFAULT_SLIPPAGE_BPS): BigInteger =
        amountOut
            .subtract(amountOut.multiply(slippageBps.toBigInteger()).divide(10_000.toBigInteger()))
            .max(BigInteger.ZERO)

    /** Decodes the first uint256 word of an `eth_call` result. */
    fun decodeFirstUint(hex: String): BigInteger? {
        val clean = hex.trim().removePrefix("0x")
        if (clean.length < 64) return null
        return try {
            BigInteger(clean.substring(0, 64), 16)
        } catch (_: Exception) {
            null
        }
    }

    /** Human rendering of base-unit [amount] with [decimals], trimmed to 6dp. */
    fun formatUnits(amount: BigInteger, decimals: Int = 18): String {
        if (decimals == 0) return amount.toString()
        val s = amount.toString().padStart(decimals + 1, '0')
        val whole = s.dropLast(decimals)
        val frac = s.takeLast(decimals).trimEnd('0').take(6)
        return if (frac.isEmpty()) whole else "$whole.$frac"
    }

    private val http = OkHttpClient()
    private val jsonMedia = "application/json".toMediaType()

    /**
     * Raw `eth_call` returning the result hex, or null on any failure. The gas
     * allowance is explicit: quoter simulation (callback swap) is routinely
     * starved by RPC default caps and reverts empty without it.
     */
    suspend fun ethCall(chain: HavenChain, to: String, data: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", 1)
                    .put("method", "eth_call")
                    .put(
                        "params",
                        JSONArray()
                            .put(JSONObject().put("to", to).put("data", data).put("gas", "0x2faf080"))
                            .put("latest"),
                    )
                    .toString()
                    .toRequestBody(jsonMedia)
                val req = Request.Builder().url(rpcUrl(chain)).post(body).build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val text = resp.body?.string() ?: return@runCatching null
                    JSONObject(text).optString("result", null)?.takeIf { it.startsWith("0x") }
                }
            }.getOrNull()
        }

    /** ERC-20 `decimals()`; 18 when the token doesn't answer (the common case). */
    suspend fun tokenDecimals(chain: HavenChain, token: String): Int {
        val raw = ethCall(chain, token, "0x$SEL_DECIMALS") ?: return 18
        val value = decodeFirstUint(raw) ?: return 18
        return try {
            value.toInt().coerceIn(0, 36)
        } catch (_: Exception) {
            18
        }
    }

    /** A discovered pool fee plus its quote for a concrete [amountIn]. */
    data class Quote(val fee: Int, val amountOut: BigInteger)

    /**
     * Quotes [amountIn] of [tokenIn] → [tokenOut], trying each fee tier until
     * one quotes. Null when no tier has a pool for the pair (or every quote
     * reverts) — that absence is the "not tradable here" answer, not an error.
     */
    suspend fun quoteExactIn(
        chain: HavenChain,
        tokenIn: String,
        tokenOut: String,
        amountIn: BigInteger,
    ): Quote? {
        for (fee in FEE_TIERS) {
            val raw = ethCall(
                chain,
                quoterAddress(chain),
                quotePathCalldata(tokenIn, fee, tokenOut, amountIn),
            ) ?: continue
            val amountOut = decodeFirstUint(raw) ?: continue
            if (amountOut.signum() > 0) return Quote(fee, amountOut)
        }
        return null
    }

    /** ETH → token quote for [ethAmountWei]. */
    suspend fun quoteBuy(chain: HavenChain, token: String, ethAmountWei: BigInteger): Quote? =
        quoteExactIn(chain, wethAddress(chain), token, ethAmountWei)

    /** Token → ETH quote for [tokenAmount] base units. */
    suspend fun quoteSell(chain: HavenChain, token: String, tokenAmount: BigInteger): Quote? =
        quoteExactIn(chain, token, wethAddress(chain), tokenAmount)

    /** ERC-20 `allowance(owner, spender)` on [erc20]. */
    suspend fun allowance(chain: HavenChain, erc20: String, owner: String, spender: String): BigInteger? {
        val raw = ethCall(chain, erc20, allowanceCalldata(owner, spender)) ?: return null
        return decodeFirstUint(raw)
    }

    private fun deadlineSeconds(): Long =
        System.currentTimeMillis() / 1000 + DEADLINE_SECONDS

    /**
     * Executes a buy with native ETH: the router wraps `msg.value` to WETH and
     * swaps in one transaction. Returns the swap tx hash or a failure; the
     * wallet confirmation is the user's signature on exactly this calldata.
     */
    suspend fun executeBuy(
        wallet: WalletSession,
        chain: HavenChain,
        token: String,
        me: String,
        ethAmountWei: BigInteger,
        slippageBps: Int = DEFAULT_SLIPPAGE_BPS,
    ): Result<String> {
        val quote = quoteBuy(chain, token, ethAmountWei)
            ?: return Result.failure(IllegalStateException("No Uniswap pool for this token"))
        return wallet.sendTransaction(
            routerAddress(chain),
            exactInputSingleCalldata(
                tokenIn = wethAddress(chain),
                tokenOut = token,
                fee = quote.fee,
                recipient = me,
                deadlineSeconds = deadlineSeconds(),
                amountIn = ethAmountWei,
                amountOutMinimum = minWithSlippage(quote.amountOut, slippageBps),
            ),
            chain.chainId,
            valueHex = "0x" + ethAmountWei.toString(16),
        )
    }

    /**
     * Executes a sell: approves the router when allowance is short (separate
     * wallet confirmation), then swaps token → WETH. Proceeds land as WETH in
     * the wallet — unwrapping is left to the user, deliberately: a multicall
     * unwrap would need the realized amount on-chain, and WETH is spendable
     * everywhere ETH is, via the same routers.
     */
    suspend fun executeSell(
        wallet: WalletSession,
        chain: HavenChain,
        token: String,
        me: String,
        tokenAmount: BigInteger,
        slippageBps: Int = DEFAULT_SLIPPAGE_BPS,
    ): Result<String> {
        val quote = quoteSell(chain, token, tokenAmount)
            ?: return Result.failure(IllegalStateException("No Uniswap pool for this token"))
        val router = routerAddress(chain)
        val allowed = allowance(chain, token, me, router) ?: BigInteger.ZERO
        if (allowed < tokenAmount) {
            val approval = wallet.sendTransaction(token, approveCalldata(router, MAX_UINT), chain.chainId)
            if (approval.isFailure) return approval
        }
        return wallet.sendTransaction(
            router,
            exactInputSingleCalldata(
                tokenIn = token,
                tokenOut = wethAddress(chain),
                fee = quote.fee,
                recipient = me,
                deadlineSeconds = deadlineSeconds(),
                amountIn = tokenAmount,
                amountOutMinimum = minWithSlippage(quote.amountOut, slippageBps),
            ),
            chain.chainId,
        )
    }
}
