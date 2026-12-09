package haven.mobile.core.design.color

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import haven.mobile.core.design.color.Oklch.color as ok

/**
 * Haven brand palette, expressed for mobile.
 *
 * On-brand, not a port of the web design language. What carries over is the brand itself:
 * a single ember accent used sparingly, a near-black "void" ground, a neutral ramp with a
 * faint cool cast, and fixed hues for the four public networks. What does *not* carry over
 * is the web's print apparatus (folios, crop marks, engraved rules, letterpress offsets,
 * grain). Phones are held, scrolled and tapped; the mobile surface follows Material 3
 * structure and elevation instead.
 *
 * Dark only: there is no light palette. Everything is authored in OKLCH (see [Oklch]).
 */
object HavenPalette {

    // ── Hue anchors ──────────────────────────────────────────────────────────────────────
    /** Neutral cast: a cool blue-violet, kept far below the point where greys look tinted. */
    private const val NEUTRAL_HUE = 266f
    /** Warm cast for near-white ink — never pure white, never pure grey. */
    private const val WARM_HUE = 85f
    /** The accent hue (Juice #8867ff, OKLCH H≈289). One accent for the whole product. */
    private const val EMBER_HUE = 288.6f

    // ── Accent (brand accent; token names predate the OpenFileBot rebrand) ────────────────
    /** Accent on dark: Juice #8867ff (L0.626 C0.216 H289), bright enough to survive the void. */
    val EmberBright: Color = ok(0.626f, 0.216f, EMBER_HUE)
    /** Deep ember: the OpenFileBot mark's #6257ff (L0.572 C0.239 H279); the dark scheme's inverse primary. */
    val EmberDeep: Color = ok(0.572f, 0.239f, 278.6f)
    /** Accent hover/lift on dark: Juice #a58bff (L0.710 C0.166 H292). */
    val EmberLift: Color = ok(0.710f, 0.166f, 291.9f)
    val EmberInk: Color = ok(0.160f, 0.018f, 60f)

    // ── Network hues ─────────────────────────────────────────────────────────────────────
    // These encode data (which chain / which store), so they appear only on marks that mean
    // a network. Tuned to read on the void ground.
    val ArkivOnDark: Color = ok(0.830f, 0.200f, 152f)
    val IcpOnDark: Color = ok(0.750f, 0.170f, 274f)
    val EvmOnDark: Color = ok(0.860f, 0.170f, 78f)
    val FilecoinOnDark: Color = ok(0.840f, 0.135f, 208f)

    // ── Void ramp (dark) ─────────────────────────────────────────────────────────────────
    val VoidSunk: Color = ok(0.078f, 0.013f, NEUTRAL_HUE)
    val VoidBase: Color = ok(0.132f, 0.017f, NEUTRAL_HUE)
    val VoidLow: Color = ok(0.158f, 0.018f, NEUTRAL_HUE)
    val VoidContainer: Color = ok(0.186f, 0.020f, NEUTRAL_HUE)
    val VoidHigh: Color = ok(0.216f, 0.021f, NEUTRAL_HUE)
    val VoidHighest: Color = ok(0.248f, 0.022f, NEUTRAL_HUE)
    val VoidBright: Color = ok(0.290f, 0.022f, NEUTRAL_HUE)

    // ── Ink ──────────────────────────────────────────────────────────────────────────────
    val InkOnVoid: Color = ok(0.968f, 0.005f, WARM_HUE)
    val InkOnVoidMuted: Color = ok(0.735f, 0.014f, NEUTRAL_HUE)
    val InkOnVoidFaint: Color = ok(0.560f, 0.016f, NEUTRAL_HUE)

    // ── Status ───────────────────────────────────────────────────────────────────────────
    val AlertOnDark: Color = ok(0.680f, 0.190f, 25f)
}

/**
 * Semantic roles Material 3 has no slot for. Everything a screen needs to colour state —
 * cache residency, attestation trust, which network a piece lives on — resolves here so no
 * feature module ever hard-codes a hex.
 */
@Immutable
data class HavenAccents(
    val cacheCached: Color,
    val cacheFetching: Color,
    val cacheExpired: Color,
    val cacheMissing: Color,
    val attestVerified: Color,
    val attestUnverified: Color,
    val attestFailed: Color,
    val protocolArkiv: Color,
    val protocolIcp: Color,
    val protocolEvm: Color,
    val protocolFilecoin: Color,
    /** Ember at low alpha — chip and badge backgrounds that must not read as buttons. */
    val sealWash: Color,
    /** Ember at mid alpha — hairline edges on ember-tinted surfaces. */
    val sealEdge: Color,
    /** Skeleton base and highlight for loading placeholders. */
    val skeleton: Color,
    val skeletonSheen: Color,
) {
    companion object {
        val Void: HavenAccents = HavenAccents(
            cacheCached = HavenPalette.ArkivOnDark,
            cacheFetching = HavenPalette.FilecoinOnDark,
            cacheExpired = HavenPalette.EvmOnDark,
            cacheMissing = HavenPalette.InkOnVoidFaint,
            attestVerified = HavenPalette.ArkivOnDark,
            attestUnverified = HavenPalette.InkOnVoidFaint,
            attestFailed = HavenPalette.AlertOnDark,
            protocolArkiv = HavenPalette.ArkivOnDark,
            protocolIcp = HavenPalette.IcpOnDark,
            protocolEvm = HavenPalette.EvmOnDark,
            protocolFilecoin = HavenPalette.FilecoinOnDark,
            sealWash = HavenPalette.EmberBright.copy(alpha = 0.14f),
            sealEdge = HavenPalette.EmberBright.copy(alpha = 0.42f),
            skeleton = HavenPalette.VoidHigh,
            skeletonSheen = HavenPalette.VoidBright,
        )
    }
}

internal val LocalHavenAccents = staticCompositionLocalOf { HavenAccents.Void }

/**
 * The only scheme. A media app is used in the dark, and the archive should feel like a
 * room with the lights down rather than a document.
 */
internal val HavenVoidScheme: ColorScheme = darkColorScheme(
    primary = HavenPalette.EmberBright,
    onPrimary = HavenPalette.EmberInk,
    primaryContainer = Oklch.color(0.330f, 0.105f, 288.6f),
    onPrimaryContainer = Oklch.color(0.900f, 0.070f, 288.6f),
    inversePrimary = HavenPalette.EmberDeep,

    secondary = Oklch.color(0.760f, 0.030f, 250f),
    onSecondary = Oklch.color(0.180f, 0.015f, 260f),
    secondaryContainer = Oklch.color(0.260f, 0.025f, 258f),
    onSecondaryContainer = Oklch.color(0.900f, 0.015f, 254f),

    tertiary = HavenPalette.FilecoinOnDark,
    onTertiary = Oklch.color(0.160f, 0.020f, 215f),
    tertiaryContainer = Oklch.color(0.280f, 0.055f, 212f),
    onTertiaryContainer = Oklch.color(0.900f, 0.045f, 208f),

    background = HavenPalette.VoidBase,
    onBackground = HavenPalette.InkOnVoid,
    surface = HavenPalette.VoidBase,
    onSurface = HavenPalette.InkOnVoid,
    surfaceVariant = HavenPalette.VoidHigh,
    onSurfaceVariant = HavenPalette.InkOnVoidMuted,
    surfaceTint = HavenPalette.EmberBright,
    surfaceBright = HavenPalette.VoidBright,
    surfaceDim = HavenPalette.VoidSunk,
    surfaceContainerLowest = HavenPalette.VoidSunk,
    surfaceContainerLow = HavenPalette.VoidLow,
    surfaceContainer = HavenPalette.VoidContainer,
    surfaceContainerHigh = HavenPalette.VoidHigh,
    surfaceContainerHighest = HavenPalette.VoidHighest,

    inverseSurface = HavenPalette.InkOnVoid,
    inverseOnSurface = HavenPalette.VoidBase,

    error = HavenPalette.AlertOnDark,
    onError = Oklch.color(0.160f, 0.020f, 25f),
    errorContainer = Oklch.color(0.300f, 0.110f, 25f),
    onErrorContainer = Oklch.color(0.910f, 0.060f, 25f),

    outline = Oklch.color(0.480f, 0.016f, 266f),
    outlineVariant = Oklch.color(0.300f, 0.014f, 266f),
    scrim = Color.Black,
)
