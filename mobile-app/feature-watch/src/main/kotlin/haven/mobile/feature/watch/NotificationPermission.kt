package haven.mobile.feature.watch

/**
 * When the app may ask for `POST_NOTIFICATIONS`.
 *
 * Media3's playback notification — the lockscreen/shade surface with play,
 * pause and skip for the service player — is suppressed entirely on API 33+
 * until the user grants the notification permission (the service still plays;
 * the controls just never appear). Nothing else in the app needs it.
 *
 * The ask happens once, at the moment playback first stages (see
 * `NowPlayingViewModel`): that is the context the permission is for. It is
 * never repeated — accepting the rationale and answering the system prompt,
 * dismissing the rationale, and denying the prompt all count as the one ask,
 * mirroring the one-time file-export warning's prefs pattern in `WatchScreen`.
 * Device-global rather than per-wallet: the permission itself is per-app
 * device state, and re-asking on every identity switch would just nag.
 */
object NotificationPermissionPolicy {

    /** API 33 (Android 13) introduced the runtime notification permission. */
    const val FIRST_SDK_WITH_PERMISSION = 33

    fun shouldRequest(sdkInt: Int, granted: Boolean, askedBefore: Boolean): Boolean =
        sdkInt >= FIRST_SDK_WITH_PERMISSION && !granted && !askedBefore
}

/** SharedPreferences file for the one-time ask (device-global, not per-wallet). */
internal const val NOTIFICATION_PERMISSION_PREFS = "haven_notification_permission"

/** True once the user has been asked — whatever they answered. */
internal const val NOTIFICATION_PERMISSION_ASKED_KEY = "asked"
