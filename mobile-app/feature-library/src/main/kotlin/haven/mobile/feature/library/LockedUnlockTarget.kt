package haven.mobile.feature.library

import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.MediaItem

/**
 * Where a locked feed card's chest sends the reader — the place buying what this item's
 * gate asks for actually happens, per gate kind:
 *
 *  - A premiere trades on the Launches tab (premiere sheet, in-app buy panel), filtered
 *    to this item's launch by gate token via [haven.mobile.core.domain.FEED_LAUNCH_QUERY_KEY]
 *    — the reader knows nothing else about a locked item, not even its title, so the tab
 *    has to find the launch for them.
 *  - Any other gate trades on the open market: the Trade pill opens the gate
 *    token's market page directly (there is no Communities tab anymore).
 */
internal sealed interface LockedUnlockTarget {
    data class Launches(val query: String?) : LockedUnlockTarget
    data object Market : LockedUnlockTarget
}

internal fun MediaItem.lockedUnlockTarget(): LockedUnlockTarget =
    if (isPremiereGate()) {
        LockedUnlockTarget.Launches(query = launchSearchToken())
    } else {
        LockedUnlockTarget.Market
    }

/**
 * The premiere facts, mirroring the Watch premiere sheet's detection (`MediaItem.premiereGate()` in
 * feature-watch): a sealed v4 market-cap gate on the content layer, or a legacy V4 gate
 * on either layer. Kept local rather than reaching across features — the sheet still owns
 * rendering; this only needs the yes/no and the token.
 */
internal fun MediaItem.isPremiereGate(): Boolean =
    sealedPremiereGate() != null || premiereV4Gate() != null

private fun MediaItem.sealedPremiereGate(): GateMetadata.Sealed? =
    (encryptionMetadata as? GateMetadata.Sealed)?.takeIf { it.isMarketCapGate && it.marketCapTarget != null }

private fun MediaItem.premiereV4Gate(): GateMetadata.V4? =
    (encryptionMetadata as? GateMetadata.V4) ?: (cidEncryptionMetadata as? GateMetadata.V4)

/**
 * The token the Launches search should be pre-filtered by. Resolution order mirrors the
 * premiere sheet's: entity gate attributes, then the gate JSON's `tokenAddress`, then an
 * address-shaped legacy `gateReference` — address-shaped spellings win so the filter
 * matches the launch's recorded gate token exactly, and any other non-blank spelling is
 * the fallback.
 */
internal fun MediaItem.launchSearchToken(): String? {
    val candidates = listOfNotNull(
        gate?.tokenAddress,
        sealedPremiereGate()?.tokenAddress,
        premiereV4Gate()?.tokenAddress,
        premiereV4Gate()?.gateReference?.takeIf { it.isAddressShaped() },
    )
    return candidates.firstOrNull { it.isAddressShaped() }
        ?: candidates.firstOrNull { it.isNotBlank() }
}

private fun String.isAddressShaped(): Boolean {
    val t = trim()
    return t.startsWith("0x") && t.length >= 10 && t.drop(2).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}
