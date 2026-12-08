package haven.mobile.core.domain

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The feed lock rule, pinned: encrypted content this wallet cannot open is locked;
 * everything else — its own work, gate-satisfied content, and ungated content — is not.
 */
class FeedLockTest {

    @Test
    fun `encrypted and not accessible is locked`() {
        assertTrue(feedLockedFor(isEncrypted = true, accessible = false))
    }

    @Test
    fun `encrypted and accessible is not locked`() {
        assertFalse(feedLockedFor(isEncrypted = true, accessible = true))
    }

    @Test
    fun `ungated content is never locked`() {
        assertFalse(feedLockedFor(isEncrypted = false, accessible = false))
        assertFalse(feedLockedFor(isEncrypted = false, accessible = true))
    }
}
