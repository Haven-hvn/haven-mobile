package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The one-time notification-permission ask: only on API 33+, only while
 * ungranted, and only once per install — whatever the user answered.
 */
class NotificationPermissionPolicyTest {

    @Test
    fun `below API 33 the permission does not exist and is never requested`() {
        assertFalse(NotificationPermissionPolicy.shouldRequest(sdkInt = 32, granted = false, askedBefore = false))
        assertFalse(NotificationPermissionPolicy.shouldRequest(sdkInt = 26, granted = false, askedBefore = false))
    }

    @Test
    fun `first ungranted run on API 33+ requests`() {
        assertTrue(NotificationPermissionPolicy.shouldRequest(sdkInt = 33, granted = false, askedBefore = false))
        assertTrue(NotificationPermissionPolicy.shouldRequest(sdkInt = 36, granted = false, askedBefore = false))
    }

    @Test
    fun `already granted never requests`() {
        assertFalse(NotificationPermissionPolicy.shouldRequest(sdkInt = 33, granted = true, askedBefore = false))
        assertFalse(NotificationPermissionPolicy.shouldRequest(sdkInt = 36, granted = true, askedBefore = false))
    }

    @Test
    fun `asked before (granted, denied or dismissed) never requests again`() {
        assertFalse(NotificationPermissionPolicy.shouldRequest(sdkInt = 33, granted = false, askedBefore = true))
        assertFalse(NotificationPermissionPolicy.shouldRequest(sdkInt = 36, granted = true, askedBefore = true))
    }
}
