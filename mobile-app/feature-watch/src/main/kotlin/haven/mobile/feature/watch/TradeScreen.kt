package haven.mobile.feature.watch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.arkiv.ArkivClient
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.component.HavenTopBar
import haven.mobile.core.design.component.MonoIdentifier
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.LaunchStage
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Route id shared with the app module's route table. */
const val TRADE_ROUTE: String = "trade"

fun NavGraphBuilder.tradeRoute(navController: NavController) {
    composable(route = TRADE_ROUTE) {
        TradeScreen()
    }
}

/**
 * One tradable token in the standalone Trade tab: a gate token from a launch or
 * a library item, or any contract address the reader pastes in. Trading is no
 * longer only reachable behind a locked video/premiere — with nothing launched
 * yet the tab still works for arbitrary tokens with a Uniswap v4 pool.
 */
data class TradeToken(
    val address: String,
    val chain: HavenChain?,
    /** Human label when known (launch/item title); null for a pasted address. */
    val label: String? = null,
    val source: String,
)

/** Address-shaped = 0x + 40 hex chars. Pure so the manual-entry gate is testable. */
fun isTokenAddressShaped(value: String): Boolean {
    val t = value.trim()
    return t.length == 42 && t.startsWith("0x") && t.drop(2).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}

/**
 * Distinct tradable tokens from launch stages and library items, launches first
 * (they are the ones with nothing unlocked yet), then gate tokens. Pure.
 */
fun distinctTradeTokens(launches: List<LaunchStage>, items: List<MediaItem>): List<TradeToken> {
    val seen = mutableSetOf<String>()
    val out = mutableListOf<TradeToken>()
    fun add(address: String, chain: HavenChain?, label: String?, source: String) {
        val a = address.trim()
        if (!isTokenAddressShaped(a)) return
        val key = a.lowercase() + "|" + (chain?.name ?: "")
        if (!seen.add(key)) return
        out += TradeToken(address = a, chain = chain, label = label?.takeIf { it.isNotBlank() }, source = source)
    }
    launches.forEach { stage ->
        if (stage.gateToken.isNotBlank()) add(stage.gateToken, stage.gateChain, stage.title, "Launch")
    }
    items.forEach { item ->
        val gate = item.gate ?: return@forEach
        add(gate.tokenAddress, HavenChain.parse(gate.chain), item.title, "Gate token")
    }
    return out
}

@HiltViewModel
class TradeViewModel @Inject constructor(
    private val arkivClient: ArkivClient,
    private val mediaRepository: MediaRepository,
    val walletSession: WalletSession,
    settingsRepository: SettingsRepository,
) : ViewModel() {

    val enabledChains: StateFlow<Set<HavenChain>> = settingsRepository.enabledChains
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val launches = MutableStateFlow<List<LaunchStage>>(emptyList())
    private val libraryItems = MutableStateFlow<List<MediaItem>>(emptyList())

    val tokens: StateFlow<List<TradeToken>> = combine(launches, libraryItems) { l, i ->
        distinctTradeTokens(l, i)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Live premiere stages, shown in the merged Trade tab below the token lists. */
    val stages: StateFlow<List<LaunchStage>> = launches

    init {
        viewModelScope.launch {
            mediaRepository.observeAccessible().collect { libraryItems.value = it }
        }
        refreshLaunches()
    }

    fun refreshLaunches() {
        viewModelScope.launch {
            arkivClient.listLaunches().onSuccess { launches.value = it }
        }
    }

    fun connect() {
        viewModelScope.launch {
            if (walletSession.address.value != null) walletSession.reconnect() else walletSession.connect()
        }
    }
}

@Composable
fun TradeScreen(viewModel: TradeViewModel = hiltViewModel()) {
    val tokens by viewModel.tokens.collectAsState()
    val stages by viewModel.stages.collectAsState()
    var expandedStageId by remember { mutableStateOf<String?>(null) }
    val walletAddress by viewModel.walletSession.address.collectAsState()
    val isLive by viewModel.walletSession.isLive.collectAsState()
    val enabledChains by viewModel.enabledChains.collectAsState()
    var selected by remember { mutableStateOf<TradeToken?>(null) }
    var manualAddress by remember { mutableStateOf("") }
    var manualChain by remember { mutableStateOf<HavenChain?>(null) }
    val scope = rememberCoroutineScope()

    val chainOptions = enabledChains.ifEmpty { HavenChain.entries.toSet() }
    val activeChain = manualChain ?: selected?.chain ?: chainOptions.firstOrNull()

    Column(modifier = Modifier.fillMaxSize()) {
        HavenTopBar(title = "Trade", subtitle = "Uniswap v4 · your enabled networks")
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
        ) {
            if (walletAddress == null) {
                Text(
                    text = "Connect a wallet to trade. Browsing tokens below needs no wallet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                Button(onClick = { viewModel.connect() }) { Text("Connect wallet") }
                Spacer(Modifier.height(HavenSpacing.md))
            } else if (!isLive) {
                Text(
                    text = "Wallet stored but not connected — reconnect to sign trades.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                Button(onClick = { viewModel.connect() }) { Text("Reconnect wallet") }
                Spacer(Modifier.height(HavenSpacing.md))
            }

            Text("Any token", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = "Paste a token contract address to trade it — no launch or gated video needed. " +
                    "Tokens without a Uniswap v4 pool on the selected network say so instead of failing silently.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(HavenSpacing.sm))
            OutlinedTextField(
                value = manualAddress,
                onValueChange = { manualAddress = it.trim() },
                label = { Text("Token contract address (0x…)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(HavenSpacing.sm))
            Row {
                chainOptions.forEach { chain ->
                    FilterChip(
                        selected = chain == activeChain,
                        onClick = { manualChain = chain },
                        label = { Text(chain.label) },
                    )
                    Spacer(Modifier.width(HavenSpacing.sm))
                }
            }
            Spacer(Modifier.height(HavenSpacing.sm))
            OutlinedButton(
                onClick = {
                    if (isTokenAddressShaped(manualAddress)) {
                        selected = TradeToken(
                            address = manualAddress.trim(),
                            chain = activeChain,
                            label = null,
                            source = "Manual",
                        )
                    }
                },
                enabled = isTokenAddressShaped(manualAddress),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Trade this token") }
            if (manualAddress.isNotEmpty() && !isTokenAddressShaped(manualAddress)) {
                Spacer(Modifier.height(HavenSpacing.xs))
                Text(
                    text = "Enter a full 0x token contract address.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = "From launches & gates",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(HavenSpacing.sm))
            if (tokens.isEmpty()) {
                Text(
                    text = "No launches or gate tokens yet. When creators publish them they appear here — " +
                        "until then, paste any token address above.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                tokens.forEach { token ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selected = token }
                            .padding(vertical = HavenSpacing.sm),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = token.label ?: "Token",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            MonoIdentifier(value = token.address, head = 6, tail = 4)
                        }
                        Text(
                            text = listOfNotNull(token.source, token.chain?.label).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = "Launches",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = "Live premiere stages. Tap one to trade its gate token right here — buying in pumps the reveal.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(HavenSpacing.sm))
            if (stages.isEmpty()) {
                Text(
                    text = "No launches live right now. Premieres appear here as creators publish them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                stages.forEach { stage ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandedStageId = if (expandedStageId == stage.id) null else stage.id }
                            .padding(vertical = HavenSpacing.sm),
                    ) {
                        Text(
                            text = stage.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Stage ${stage.stageIndex + 1}/${stage.stageTotal} \u00b7 unlocks at ${formatUsdCompact(stage.marketCapTargetUsd)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (stage.gateToken.isNotBlank()) {
                            MonoIdentifier(value = stage.gateToken, head = 6, tail = 4)
                        }
                        if (expandedStageId == stage.id) {
                            Spacer(Modifier.height(HavenSpacing.sm))
                            if (walletAddress != null && stage.gateToken.isNotBlank()) {
                                TradePanel(
                                    wallet = viewModel.walletSession,
                                    address = walletAddress!!,
                                    tokenChain = stage.gateChain,
                                    enabledChains = enabledChains,
                                    tokenAddress = stage.gateToken,
                                    modifier = Modifier.fillMaxWidth(),
                                    onTraded = { viewModel.refreshLaunches() },
                                )
                            } else if (stage.gateToken.isBlank()) {
                                Text(
                                    text = "This stage has no gate token attached yet.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    text = "Connect a wallet above to trade this token.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            selected?.let { token ->
                Spacer(Modifier.height(HavenSpacing.lg))
                Text(
                    text = token.label?.let { "Trade — $it" } ?: "Trade token",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                if (walletAddress != null) {
                    TradePanel(
                        wallet = viewModel.walletSession,
                        address = walletAddress!!,
                        tokenChain = token.chain,
                        enabledChains = enabledChains,
                        tokenAddress = token.address,
                        modifier = Modifier.fillMaxWidth(),
                        onTraded = { scope.launch { viewModel.refreshLaunches() } },
                    )
                } else {
                    Text(
                        text = "Connect a wallet above to buy or sell this token.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(HavenSpacing.xxl))
        }
    }
}
