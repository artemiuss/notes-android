package io.github.artemiuss.notes.updates

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VersionTest {
    private fun version(text: String) = assertNotNull(Version.parse(text), text)

    @Test
    fun `versions are compared number by number, and a pre-release comes before its release`() {
        val ascending = listOf(
            "0.3.3", "0.4.0-alpha", "0.4.0-alpha.1", "0.4.0-alpha.beta", "0.4.0-beta.2", "0.4.0-beta.11", "0.4.0-rc.1",
            "0.4.0", "0.4.1", "0.9.0", "0.10.0", "1.0.0-1", "1.0.0-9999999999999999999", "1.0.0-10000000000000000000", "1.0.0--1", "1.0", "1.0.0.1", "2.0.0", "10.0.0",
        )
        for ((i, a) in ascending.withIndex()) for ((j, b) in ascending.withIndex()) {
            assertEquals(i.compareTo(j), version(a).compareTo(version(b)).coerceIn(-1, 1), "$a and $b")
        }
        assertEquals(0, version("0.4").compareTo(version("0.4.0")))
        assertEquals(0, version("0.4.0").compareTo(version("00.04.0")))
    }

    @Test
    fun `other texts are no versions`() {
        val others = listOf(
            "", "v", "4", "latest", "0.4.", ".4", "0..4", "0.4.0-", "0.4.0 ", " 0.4.0", "0.4.0\n", "0.4.0/../..", "0.4.0?x=1",
            "-1.0", "0,4", "0.4.0.0.0", "1.99999999999", "٠.٤", "0.4.0-" + "a".repeat(30), "0.4.0-б",
        )
        for (text in others) {
            assertNull(Version.parse(text), "'$text'")
            assertNull(Release.of("v$text"), "'$text'")
        }
        assertNull(Release.of("0.4.0"), "a tag begins with v")
    }

    @Test
    fun `a release knows its version and its page`() {
        val release = assertNotNull(Release.of("v0.4.0"))
        assertEquals("0.4.0", release.version)
        assertEquals("https://github.com/artemiuss/notes-android/releases/tag/v0.4.0", release.page)
        assertTrue(release.isNewerThan("0.3.3"))
        assertFalse(release.isNewerThan("0.4.0"))
        assertFalse(release.isNewerThan("0.10.0"))
        assertFalse(release.isNewerThan("unknown"))
    }
}
