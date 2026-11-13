package net.sentinelsafeguard.browserapp

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import net.sentinelsafeguard.browserapp.ui.reducedMotion
import net.sentinelsafeguard.browserapp.ui.shakeKeyframeOffsets
import net.sentinelsafeguard.browserapp.ui.shakeKeyframeTimes
import net.sentinelsafeguard.browserapp.ui.staggerCount
import net.sentinelsafeguard.browserapp.ui.staggerDelayMs
import net.sentinelsafeguard.browserapp.ui.STAGGER_CAP

/**
 * Pins the launcher icon package and the family motion law.
 *
 * OWNER PICK, 2026-11-12: Concept C — the ONION RINGS (glowing
 * emerald concentric rings inside the Sentinel triangle outline
 * on near-black). Scope: launcher icon + notification silhouette
 * ONLY — unchanged by the rename (owner: "the icon is fine").
 *
 * IN-APP BRANDING — OWNER RULING 2026-11-13 (the Ogre rename):
 * the browser carries its OWN OGRE LOGO on the branding surfaces
 * (home hero + About), byte-pinned below. The Sentinel Safeguard
 * logo is OUT of this app entirely (no surface, no asset in the
 * tree); Sentinel Safeguard LLC remains only as a copyright text
 * line in About. Any silent artwork swap — regenerated,
 * recompressed, "improved" — fails this suite until a human
 * re-pins deliberately with the change recorded.
 */
class IconAndMotionTest {

    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("res dir not found from ${File("").absolutePath}")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun launcherIconBytesArePinned() {
        val res = resDir()
        val pins = mapOf(
            "mipmap-mdpi/ic_launcher.png" to
                "5ce81114334662b6db18d37f65120c4c129ed36d7ad595e99154e6937eab7c71",
            "mipmap-mdpi/ic_launcher_round.png" to
                "d5c46d5c954237f7069ef6bb3f0a661f3aea37586d5af4f7802dd927f8f162a1",
            "mipmap-mdpi/ic_launcher_foreground.png" to
                "e60c26ba3fe5749dbad232c549c5e0d868f8c47f3ed185ab538089225aae261f",
            "mipmap-xxxhdpi/ic_launcher.png" to
                "53128318102fa578cebcd0705c0aa7e4551c30c0352b24773c4cee04cc2cb064",
        )
        for ((path, pin) in pins) {
            val f = File(res, path)
            assertTrue("$path exists", f.isFile)
            assertEquals("$path bytes", pin, sha256(f))
        }
        for (dir in listOf("mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi")) {
            for (name in listOf("ic_launcher.png", "ic_launcher_round.png", "ic_launcher_foreground.png", "ic_launcher_background.png")) {
                assertTrue("$dir/$name exists", File(res, "$dir/$name").isFile)
            }
        }
        assertTrue(File(res, "mipmap-anydpi-v26/ic_launcher.xml").isFile)
        assertTrue(File(res, "mipmap-anydpi-v26/ic_launcher_round.xml").isFile)
    }

    @Test
    fun inAppLogoIsTheOgreLogoByteForByte() {
        val logo = File(resDir(), "drawable-nodpi/ogre_logo.png")
        assertTrue(logo.isFile)
        assertEquals(
            "87f4da328b8bb2d27984487c9b77d9953539f410b98eb530492d7fab9500f12e",
            sha256(logo),
        )
    }

    @Test
    fun motionLawHolds() {
        assertTrue(reducedMotion(0f))
        assertFalse(reducedMotion(1f))
        assertEquals(0, staggerCount(0))
        assertEquals(STAGGER_CAP, staggerCount(50))
        assertEquals(0, staggerDelayMs(0))
        assertEquals(shakeKeyframeTimes().size, shakeKeyframeOffsets().size)
        assertEquals(0f, shakeKeyframeOffsets().first())
        assertEquals(0f, shakeKeyframeOffsets().last())
    }
}
