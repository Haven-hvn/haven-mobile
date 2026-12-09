package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import java.math.BigInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Pins the trade helper's pure surface: deployment addresses, calldata layouts,
 * amount parsing, and slippage math. Calldata vectors are built from literal
 * ABI words so encoder drift fails loudly; selectors were computed with
 * keccak-256 and verified against the deployed contracts.
 */
class UniswapTradeTest {

    private val token = "0x1111111111111111111111111111111111111111"
    private val recipient = "0x2222222222222222222222222222222222222222"
    private val wethMainnet = "0xC02aaA39b223FE8D0A0e5C4F27eAD9083C756Cc2"

    @Test
    fun `deployment addresses match official Uniswap v3 tables`() {
        assertEquals(
            "0x61fFE014bA17989E743c5F6cB21bF9697530B21e",
            UniswapTrade.quoterAddress(HavenChain.ETH_MAINNET),
        )
        assertEquals(
            "0x68b3465833fb72A70ecDF485E0e4C7bD8665Fc45",
            UniswapTrade.routerAddress(HavenChain.ETH_MAINNET),
        )
        assertEquals(wethMainnet, UniswapTrade.wethAddress(HavenChain.ETH_MAINNET))
        assertEquals(
            "0x3d4e44Eb1374240CE5F1B871ab261CD16335B76a",
            UniswapTrade.quoterAddress(HavenChain.BASE_MAINNET),
        )
        assertEquals(
            "0x2626664c2603336E57B271c5C0b26F421741e481",
            UniswapTrade.routerAddress(HavenChain.BASE_MAINNET),
        )
        assertEquals(
            "0x4200000000000000000000000000000000000006",
            UniswapTrade.wethAddress(HavenChain.BASE_MAINNET),
        )
        assertEquals(
            "0x82aF49447D8a07e3bd95BD0d56f35241523fBab1",
            UniswapTrade.wethAddress(HavenChain.ARBITRUM_ONE),
        )
        assertEquals(
            "0xEd1f6473345F45b75F8179591dd5bA1888cf2FB3",
            UniswapTrade.quoterAddress(HavenChain.ETH_SEPOLIA),
        )
        assertEquals(
            "0xfff9976782d46cc05630d1f6ebab18b2324d6b14",
            UniswapTrade.wethAddress(HavenChain.ETH_SEPOLIA),
        )
    }

    @Test
    fun `exactInputSingle calldata vector`() {
        assertEquals(
            "0x414bf389" +
                "0000000000000000000000000000000000000000000000000000000000000020" +
                "000000000000000000000000c02aaa39b223fe8d0a0e5c4f27ead9083c756cc2" +
                "0000000000000000000000001111111111111111111111111111111111111111" +
                "0000000000000000000000000000000000000000000000000000000000000bb8" +
                "0000000000000000000000002222222222222222222222222222222222222222" +
                "000000000000000000000000000000000000000000000000000000006553f100" +
                "0000000000000000000000000000000000000000000000000de0b6b3a7640000" +
                "0000000000000000000000000000000000000000000000000000000000003039" +
                "0".repeat(64),
            UniswapTrade.exactInputSingleCalldata(
                tokenIn = wethMainnet,
                tokenOut = token,
                fee = 3000,
                recipient = recipient,
                deadlineSeconds = 1_700_000_000L,
                amountIn = BigInteger.TEN.pow(18),
                amountOutMinimum = BigInteger("12345"),
            ),
        )
    }

    @Test
    fun `quote path calldata vector`() {
        val path = "c02aaa39b223fe8d0a0e5c4f27ead9083c756cc2" + "000bb8" +
            "1111111111111111111111111111111111111111"
        assertEquals(
            "0xcdca1753" +
                "0000000000000000000000000000000000000000000000000000000000000040" +
                "0000000000000000000000000000000000000000000000000de0b6b3a7640000" +
                "000000000000000000000000000000000000000000000000000000000000002b" +
                path + "0".repeat(42),
            UniswapTrade.quotePathCalldata(wethMainnet, 3000, token, BigInteger.TEN.pow(18)),
        )
    }

    @Test
    fun `approve calldata vector`() {
        assertEquals(
            "0x095ea7b3" +
                "00000000000000000000000068b3465833fb72a70ecdf485e0e4c7bd8665fc45" +
                "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
            UniswapTrade.approveCalldata(
                "0x68b3465833fb72A70ecDF485E0e4C7bD8665Fc45",
                UniswapTrade.MAX_UINT,
            ),
        )
    }

    @Test
    fun `amount parsing honours decimals`() {
        assertEquals(BigInteger.TEN.pow(18), UniswapTrade.parseAmount("1"))
        assertEquals(BigInteger("1500000000000000000"), UniswapTrade.parseAmount("1.5"))
        assertEquals(BigInteger("2500000000000000000"), UniswapTrade.parseAmount("2,5"))
        assertEquals(BigInteger("1500000"), UniswapTrade.parseAmount("1.5", decimals = 6))
        assertNull(UniswapTrade.parseAmount(""))
        assertNull(UniswapTrade.parseAmount("0"))
        assertNull(UniswapTrade.parseAmount("-3"))
        assertNull(UniswapTrade.parseAmount("abc"))
        assertNull(UniswapTrade.parseAmount("0.0000000000000000001"))
        assertNull(UniswapTrade.parseAmount("0.0000001", decimals = 6))
    }

    @Test
    fun `slippage math`() {
        val quote = BigInteger("10000")
        assertEquals(BigInteger("9900"), UniswapTrade.minWithSlippage(quote, 100))
        assertEquals(BigInteger.ZERO, UniswapTrade.minWithSlippage(BigInteger("50"), 10_000))
    }

    @Test
    fun `first word decoding`() {
        assertEquals(
            BigInteger("13"),
            UniswapTrade.decodeFirstUint("0x" + "00".repeat(31) + "0d" + "ff".repeat(32)),
        )
        assertNull(UniswapTrade.decodeFirstUint("0x1234"))
    }

    @Test
    fun `unit formatting honours decimals`() {
        assertEquals("1.5", UniswapTrade.formatUnits(BigInteger("1500000000000000000")))
        assertEquals("2", UniswapTrade.formatUnits(BigInteger.TEN.pow(18).multiply(BigInteger("2"))))
        assertEquals("0", UniswapTrade.formatUnits(BigInteger.ZERO))
        assertEquals("1.5", UniswapTrade.formatUnits(BigInteger("1500000"), decimals = 6))
    }
}
