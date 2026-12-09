package haven.mobile.feature.watch

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.wallet.WalletSession
import java.math.BigInteger
import kotlinx.coroutines.launch

/**
 * In-app Uniswap buy/sell for one gate token on the chain it was stamped with.
 *
 * Rendered only when a wallet is connected and the token/chain are known;
 * otherwise the caller keeps its existing copy/share affordances and this
 * panel is absent. Quotes are read-only `eth_call`s against the token's
 * WETH pool (fee tier discovered by quoting); every state-changing step is a
 * separate wallet confirmation. Sells land as WETH — see [UniswapTrade].
 */
@Composable
fun UniswapTradePanel(
    wallet: WalletSession,
    address: String,
    chain: HavenChain?,
    tokenAddress: String?,
    modifier: Modifier = Modifier,
) {
    val token = tokenAddress
    if (token == null || chain == null) return

    var isBuy by remember { mutableStateOf(true) }
    var amountText by remember { mutableStateOf("") }
    var quoteText by remember { mutableStateOf<String?>(null) }
    var quoting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var tokenDecimals by remember(token, chain) { mutableStateOf(18) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(token, chain) {
        tokenDecimals = UniswapTrade.tokenDecimals(chain, token)
    }

    val amount = UniswapTrade.parseAmount(amountText, if (isBuy) 18 else tokenDecimals)

    // Live read-only quote as the amount changes. Buy amounts are ETH (18dp);
    // sell amounts are the token (its own decimals, read on-chain above).
    LaunchedEffect(amountText, isBuy, tokenDecimals) {
        quoteText = null
        status = null
        val a = UniswapTrade.parseAmount(amountText, if (isBuy) 18 else tokenDecimals)
            ?: return@LaunchedEffect
        quoting = true
        val quote = if (isBuy) {
            UniswapTrade.quoteBuy(chain, token, a)
        } else {
            UniswapTrade.quoteSell(chain, token, a)
        }
        quoteText = quote?.let {
            UniswapTrade.formatUnits(it.amountOut, if (isBuy) tokenDecimals else 18)
        }
        quoting = false
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row {
            FilterChip(selected = isBuy, onClick = { isBuy = true }, label = { Text("Buy") })
            Spacer(Modifier.width(HavenSpacing.sm))
            FilterChip(selected = !isBuy, onClick = { isBuy = false }, label = { Text("Sell") })
            Spacer(Modifier.width(HavenSpacing.sm))
            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                label = { Text("Amount") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(HavenSpacing.sm))
        when {
            quoting -> Text(
                text = "Quoting…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            quoteText != null -> Text(
                text = if (isBuy) "≈ $quoteText tokens" else "≈ $quoteText WETH",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            amount != null -> Text(
                text = "No Uniswap pool for this token yet",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(HavenSpacing.sm))
        Button(
            onClick = {
                val a: BigInteger = amount ?: return@Button
                scope.launch {
                    busy = true
                    status = if (isBuy) {
                        "Confirm in wallet (swap)…"
                    } else {
                        "Confirm in wallet (approve + swap)…"
                    }
                    val result = try {
                        if (isBuy) {
                            UniswapTrade.executeBuy(wallet, chain, token, address, a)
                        } else {
                            UniswapTrade.executeSell(wallet, chain, token, address, a)
                        }
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    status = result.fold(
                        onSuccess = { "Sent: ${it.take(10)}…${it.takeLast(6)}" },
                        onFailure = { "Failed: ${it.message ?: "wallet rejected"}" },
                    )
                    busy = false
                }
            },
            enabled = amount != null && quoteText != null && !busy && !quoting,
            modifier = Modifier.fillMaxWidth().height(HavenSpacing.touchTarget),
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(HavenSpacing.md))
                Spacer(Modifier.width(HavenSpacing.sm))
            }
            Text(if (isBuy) "Buy in app" else "Sell in app")
        }
        status?.let {
            Spacer(Modifier.height(HavenSpacing.sm))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
