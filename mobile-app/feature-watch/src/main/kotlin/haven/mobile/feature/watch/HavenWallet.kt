package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import haven.mobile.core.wallet.WalletSession
import studio.zaha.uniswap.eth.BlockTag
import studio.zaha.uniswap.flow.CallsStatus
import studio.zaha.uniswap.flow.TxReceipt
import studio.zaha.uniswap.flow.Wallet
import studio.zaha.uniswap.permit2.Eip712Domain
import studio.zaha.uniswap.permit2.TypedDataField
import studio.zaha.uniswap.sdk.WalletBatchCall
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger

/**
 * Adapts Haven's [WalletSession] (WalletConnect over AppKit) to the SDK flow
 * module's [Wallet] surface.
 *
 * Signing goes through `signTypedDataV4` (full EIP-712 JSON), sending through
 * `sendTransaction`. Receipts are polled over the chain's public RPC
 * (`eth_getTransactionReceipt`) since WalletSession exposes no waiter.
 * EIP-5792 atomic batches are **not** offered: this wallet stack has no
 * `wallet_sendCalls`, so capabilities report unsupported and the flow
 * controllers fall back to sequential transactions.
 */
class HavenWallet(
    private val session: WalletSession,
    private val chain: HavenChain,
    private val rpc: OkHttpEthRpc,
) : Wallet {
    override val address: String?
        get() = session.address.value

    override suspend fun signTypedData(
        domain: Eip712Domain,
        types: Map<String, List<TypedDataField>>,
        message: Map<String, Any?>,
    ): String {
        val domainJson = JSONObject()
            .put("name", domain.name)
            .put("chainId", domain.chainId)
            .put("verifyingContract", domain.verifyingContract)
        val typesJson = JSONObject()
        for ((typeName, fields) in types) {
            val fieldsJson = JSONArray()
            for (field in fields) {
                fieldsJson.put(JSONObject().put("name", field.name).put("type", field.type))
            }
            typesJson.put(typeName, fieldsJson)
        }
        val payload = JSONObject()
            .put("domain", domainJson)
            .put("types", typesJson)
            .put("primaryType", "PermitBatch")
            .put("message", toJsonObject(message))
        return session.signTypedDataV4(payload.toString(), chain.chainId)
            .getOrElse { throw it }
    }

    override suspend fun sendTransaction(to: String, data: String, value: BigInteger): String =
        session.sendTransaction(to, data, chain.chainId, valueHex = "0x" + value.toString(16))
            .getOrElse { throw it }

    override suspend fun waitForTransactionReceipt(hash: String, confirmations: Int): TxReceipt {
        // Poll for the receipt, then wait out the remaining confirmations cheaply
        // by block height. Bounded: ~2 minutes of polling.
        repeat(60) {
            val receipt = rpc.rawCall(
                "eth_getTransactionReceipt",
                JSONArray().put(hash),
            ) as? Map<*, *>
            if (receipt != null) {
                val status = (receipt["status"] as? String) == "0x1"
                val blockHex = receipt["blockNumber"] as? String
                val blockNumber = blockHex?.let { runCatching { BigInteger(it.removePrefix("0x"), 16) }.getOrNull() }
                if (confirmations > 1 && blockNumber != null) {
                    waitForConfirmations(blockNumber, confirmations)
                }
                return TxReceipt(hash = hash, status = status, blockNumber = blockNumber)
            }
            delay(2_000)
        }
        throw IllegalStateException("Transaction $hash not mined within 2 minutes")
    }

    private suspend fun waitForConfirmations(receiptBlock: BigInteger, confirmations: Int) {
        val target = receiptBlock + BigInteger.valueOf((confirmations - 1).toLong())
        repeat(60) {
            val latest = rpc.rawCall(
                "eth_blockNumber",
                JSONArray(),
            ) as? String ?: return
            val latestNumber = runCatching {
                BigInteger(latest.removePrefix("0x"), 16)
            }.getOrNull() ?: return
            if (latestNumber >= target) return
            delay(2_000)
        }
    }

    override suspend fun getCapabilities(chainId: Int?): Map<String, Any?>? = null

    override suspend fun sendCalls(
        calls: List<WalletBatchCall>,
        capabilities: Map<String, Any?>?,
    ): String = throw UnsupportedOperationException(
        "Atomic wallet batches are not supported by this wallet",
    )

    override suspend fun waitForCallsStatus(id: String): CallsStatus =
        throw UnsupportedOperationException("Atomic wallet batches are not supported by this wallet")

    private fun toJsonObject(message: Map<String, Any?>): JSONObject {
        val json = JSONObject()
        for ((key, value) in message) {
            json.put(key, toJsonValue(value))
        }
        return json
    }

    private fun toJsonValue(value: Any?): Any = when (value) {
        is Map<*, *> -> toJsonObject(value.entries.associate { it.key.toString() to it.value })
        is List<*> -> JSONArray(value.map { toJsonValue(it) })
        is BigInteger -> value.toString()
        null -> JSONObject.NULL
        else -> value
    }
}
