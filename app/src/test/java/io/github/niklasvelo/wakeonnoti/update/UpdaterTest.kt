package io.github.niklasvelo.wakeonnoti.update

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which release counts as newer than the installed one, and what the update manifest says. */
class UpdaterTest {
    private fun newer(candidate: String, current: String) = Updater.isNewer(candidate, current)

    // -------------------------------------------------------------- versions --

    @Test
    fun `a higher version is newer, compared number by number`() {
        for ((candidate, current) in listOf(
            "0.4.2" to "0.4.1", "0.5.0" to "0.4.9", "1.0.0" to "0.99.99",
            "0.4.10" to "0.4.9", "0.10.0" to "0.9.0", "10.0.0" to "9.9.9",
        )) {
            assertTrue("$candidate > $current", newer(candidate, current))
            assertFalse("$current < $candidate", newer(current, candidate))
        }
    }

    @Test
    fun `the same version is not newer`() {
        assertFalse(newer("0.4.1", "0.4.1"))
        assertFalse(newer("0.04.01", "0.4.1"))
    }

    @Test
    fun `a missing part counts as zero`() {
        assertFalse(newer("1.0", "1.0.0"))
        assertFalse(newer("1.0.0", "1"))
        assertTrue(newer("1.0.1", "1.0"))
        assertTrue(newer("0.4.1.1", "0.4.1"))
        assertFalse(newer("0.4", "0.4.1"))
    }

    @Test
    fun `a leading v and spaces around do not matter`() {
        assertTrue(newer(" v0.4.2\n", "0.4.1"))
        assertTrue(newer("0.4.2", "v0.4.1"))
        assertFalse(newer("v0.4.1", "0.4.1"))
    }

    @Test
    fun `what does not read as numbers is never offered`() {
        for (bad in listOf("", " ", "latest", "9.0.0-beta", "9.0.x", "9..0", "9.0.", "V9.0.0", "9 .0.0", "99999999999.0.0")) {
            assertFalse("<$bad>", newer(bad, "0.4.1"))
            assertFalse("<$bad> installed", newer("9.0.0", bad))
        }
    }

    @Test
    fun `without a second version it compares with the installed one, its debug suffix cut off`() {
        assertTrue(Updater.currentVersion, Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(Updater.currentVersion))
        assertFalse(Updater.isNewer(Updater.currentVersion))
        assertTrue(Updater.isNewer("999.0.0"))
        assertFalse(Updater.isNewer("0.0.0"))
    }

    // -------------------------------------------------------------- manifest --

    private val channel = "https://raw.githubusercontent.com/NiklasVelo/WakeOnNoti/main/release/version.json"
    private val raw = "https://raw.githubusercontent.com/NiklasVelo/WakeOnNoti/0123abc/release/WakeOnNoti.apk"
    private val asset = "https://github.com/NiklasVelo/WakeOnNoti/releases/download/v0.4.2/WakeOnNoti-0.4.2.apk"

    private fun read(manifest: String) = Updater.parseManifest(manifest, channel)

    @Test
    fun `a manifest as publish_ps1 writes it`() {
        val release = read(
            """
            {
                "version":  "0.4.2",
                "file":  "WakeOnNoti.apk",
                "url":  "$raw",
                "urls":  [
                             "$raw",
                             "$asset"
                         ],
                "sha256":  "5728FBA5b5a8dca1c81aa1c8576bd90791c43195762ab380e78ebf71f2309db1",
                "size":  1267507,
                "notes":  "Fixes the \"cooldown\" field\r\nand more",
                "released_at":  "2026-12-01T20:59:01Z"
            }
            """,
        )

        assertEquals("0.4.2", release.version)
        // the mirrors in their order, "url" not a second time
        assertEquals(listOf(raw, asset), release.urls)
        assertEquals("5728fba5b5a8dca1c81aa1c8576bd90791c43195762ab380e78ebf71f2309db1", release.sha256)
        assertEquals(1_267_507L, release.size)
        assertEquals("Fixes the \"cooldown\" field\r\nand more", release.notes)
    }

    @Test
    fun `with only url that is the one address`() {
        assertEquals(listOf(raw), read("""{"version": "0.4.2", "file": "WakeOnNoti.apk", "url": "$raw"}""").urls)
    }

    @Test
    fun `an url that is none of the mirrors comes after them, empty ones are dropped`() {
        val release = read("""{"version": "0.4.2", "urls": ["", "$raw", "$raw"], "url": "$asset"}""")
        assertEquals(listOf(raw, asset), release.urls)
    }

    @Test
    fun `without any address the file lies next to the manifest`() {
        val beside = "https://raw.githubusercontent.com/NiklasVelo/WakeOnNoti/main/release/WakeOnNoti.apk"
        assertEquals(listOf(beside), read("""{"version": "0.4.2", "file": "WakeOnNoti.apk"}""").urls)
        assertEquals(listOf(beside), read("""{"version": "0.4.2", "file": "WakeOnNoti.apk", "url": "", "urls": []}""").urls)
    }

    @Test
    fun `what a manifest leaves out is empty`() {
        val release = read("""{"version": "0.4.2", "url": "$raw"}""")
        assertEquals("", release.sha256)
        assertEquals(0L, release.size)
        assertEquals("", release.notes)
    }

    @Test
    fun `what is no manifest is an error, not a release`() {
        for (body in listOf("", "<!DOCTYPE html><title>404</title>", "[]", "{\"url\": \"$raw\"}")) {
            assertThrows(body, JSONException::class.java) { read(body) }
        }
    }
}
