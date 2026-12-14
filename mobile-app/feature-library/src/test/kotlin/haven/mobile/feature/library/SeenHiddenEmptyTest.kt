package haven.mobile.feature.library

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeenHiddenEmptyTest {

    private fun explains(
        hideSeen: Boolean = true,
        queryBlank: Boolean = true,
        offlineOnly: Boolean = false,
        favouritesOnly: Boolean = false,
        followingOnly: Boolean = false,
    ) = seenHiddenExplainsEmpty(hideSeen, queryBlank, offlineOnly, favouritesOnly, followingOnly)

    @Test
    fun `hide-opened alone with no other filter explains the empty list`() {
        assertTrue(explains())
    }

    @Test
    fun `any other active filter owns the empty copy instead`() {
        assertFalse(explains(offlineOnly = true))
        assertFalse(explains(favouritesOnly = true))
        assertFalse(explains(followingOnly = true))
        assertFalse(explains(queryBlank = false))
        assertFalse(explains(hideSeen = false))
    }
}
