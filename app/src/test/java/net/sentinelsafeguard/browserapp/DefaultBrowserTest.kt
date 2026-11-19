package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.data.DefaultBrowser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure default-browser decision (1.3.0): which mechanism
 *  an API level uses, what counts as "is the default" on each,
 *  and the Home banner's show rule. The Android glue only
 *  gathers facts; every decision is pinned here. */
class DefaultBrowserTest {

    private val own = "net.sentinelsafeguard.ogrebrowser"

    @Test
    fun roleManagerStartsAtApi29() {
        assertFalse(DefaultBrowser.useRoleManager(26))
        assertFalse(DefaultBrowser.useRoleManager(28))
        assertTrue(DefaultBrowser.useRoleManager(29))
        assertTrue(DefaultBrowser.useRoleManager(35))
        assertEquals(
            DefaultBrowser.Method.INTENT_RESOLUTION,
            DefaultBrowser.methodFor(28),
        )
        assertEquals(
            DefaultBrowser.Method.ROLE_MANAGER,
            DefaultBrowser.methodFor(29),
        )
    }

    @Test
    fun rolePathCountsOnlyTheRole() {
        assertTrue(DefaultBrowser.isDefault(29, roleHeld = true, null, own))
        assertFalse(DefaultBrowser.isDefault(29, roleHeld = false, null, own))
        assertFalse(DefaultBrowser.isDefault(29, roleHeld = null, null, own))
        // A stale intent resolution naming this app must NOT
        // overrule the role the system itself denies.
        assertFalse(DefaultBrowser.isDefault(29, roleHeld = false, own, own))
        assertEquals(
            DefaultBrowser.Status.DEFAULT,
            DefaultBrowser.statusFor(35, roleHeld = true, null, own),
        )
        assertEquals(
            DefaultBrowser.Status.NOT_DEFAULT,
            DefaultBrowser.statusFor(35, roleHeld = false, null, own),
        )
    }

    @Test
    fun legacyPathCountsOnlyTheResolvedPackage() {
        assertTrue(DefaultBrowser.isDefault(28, roleHeld = null, own, own))
        assertFalse(DefaultBrowser.isDefault(28, roleHeld = null, "com.other.browser", own))
        assertFalse(DefaultBrowser.isDefault(28, roleHeld = null, null, own))
        assertFalse(DefaultBrowser.isDefault(28, roleHeld = null, "", own))
        // The role fact is meaningless below API 29 and ignored.
        assertFalse(DefaultBrowser.isDefault(28, roleHeld = true, "com.other.browser", own))
    }

    @Test
    fun homeBannerShowsOnlyWhenNotDefaultAndNotDismissed() {
        assertTrue(DefaultBrowser.shouldShowHomeBanner(isDefault = false, dismissed = false))
        assertFalse(DefaultBrowser.shouldShowHomeBanner(isDefault = true, dismissed = false))
        assertFalse(DefaultBrowser.shouldShowHomeBanner(isDefault = false, dismissed = true))
        assertFalse(DefaultBrowser.shouldShowHomeBanner(isDefault = true, dismissed = true))
    }
}
