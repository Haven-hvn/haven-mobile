package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain

/**
 * Chain selection for in-app trading.
 *
 * Trading is chain-agnostic: it follows the networks the user picked in
 * Settings (`SettingsRepository.enabledChains`, the same set that gates
 * membership checks), preferring the gate token's own chain when that chain
 * is enabled. **Arbitrum is the default** whenever nothing else applies
 * (no enabled chains yet, or the token's chain isn't among them and Arbitrum
 * itself isn't enabled either — the resolver still lands on Arbitrum, and
 * the trade panel always offers it).
 */
object TradingChains {
    val DEFAULT: HavenChain = HavenChain.ARBITRUM_ONE

    /** Preference order when several enabled chains could serve a trade. */
    private val preference: List<HavenChain> = listOf(
        HavenChain.ARBITRUM_ONE,
        HavenChain.BASE_MAINNET,
        HavenChain.ETH_MAINNET,
        HavenChain.OPTIMISM_MAINNET,
        HavenChain.ETH_SEPOLIA,
    )

    /**
     * The chain a trade should default to: the token's chain when enabled,
     * else Arbitrum when enabled, else the most-preferred enabled chain,
     * else [DEFAULT] (Arbitrum).
     */
    fun resolve(tokenChain: HavenChain?, enabledChains: Set<HavenChain>): HavenChain {
        if (tokenChain != null && tokenChain in enabledChains) return tokenChain
        if (HavenChain.ARBITRUM_ONE in enabledChains) return HavenChain.ARBITRUM_ONE
        return preference.firstOrNull { it in enabledChains } ?: DEFAULT
    }

    /** Chains offered in the trade panel's picker: enabled ones plus the Arbitrum default. */
    fun selectableChains(enabledChains: Set<HavenChain>): List<HavenChain> =
        (listOf(DEFAULT) + preference).filter { it in enabledChains || it == DEFAULT }.distinct()

    /** First public RPC per chain (matches the SDK's built-in lists). */
    fun rpcUrl(chain: HavenChain): String = when (chain) {
        HavenChain.ETH_MAINNET -> "https://ethereum-rpc.publicnode.com"
        HavenChain.BASE_MAINNET -> "https://base-rpc.publicnode.com"
        HavenChain.ARBITRUM_ONE -> "https://arbitrum-rpc.publicnode.com"
        HavenChain.OPTIMISM_MAINNET -> "https://optimism-rpc.publicnode.com"
        HavenChain.ETH_SEPOLIA -> "https://ethereum-sepolia-rpc.publicnode.com"
    }
}
