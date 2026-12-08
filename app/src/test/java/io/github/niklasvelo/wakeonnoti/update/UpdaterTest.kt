package io.github.niklasvelo.wakeonnoti.update

import io.github.niklasvelo.wakeonnoti.update.InstallWatch.Whose.ABANDONED
import io.github.niklasvelo.wakeonnoti.update.InstallWatch.Whose.CURRENT
import io.github.niklasvelo.wakeonnoti.update.InstallWatch.Whose.OTHER
import io.github.niklasvelo.wakeonnoti.update.Updater.State
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which release counts as newer than the installed one, what the update manifest says, and what
 * the update offers once an install ends.
 */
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
    fun `a manifest of the release server, its file beside it, its extra fields left alone`() {
        // what AutoAI's release server signs and serves (autoai-release-v2, AutoAI task #1741): no url, the file
        // named with its version, next to the manifest of its app and channel
        val server = "https://release.gartronis.de/wakeonnoti/stable/manifest.json"
        val release = Updater.parseManifest(
            """
            {"format": "autoai-release-v2", "app": "wakeonnoti", "channel": "stable", "version": "0.4.2",
             "file": "wakeonnoti-0.4.2.apk", "sha256": "6A3E6BAB92B92CC874DD676167F02F9228D9825498CEB8BCF218A4E83277E757",
             "size": 1300000, "released_at": "2026-12-20T10:00:00Z", "notes": "", "rev": "0123456789abcdef0123456789abcdef01234567",
             "sig": "MEUCIQ", "kid": "a5bda9b1", "signed_at": "2026-12-20T10:00:00Z",
             "cert_sha256": "6a3e6bab92b92cc874dd676167f02f9228d9825498ceb8bcf218a4e83277e757",
             "built_sha256": "00"}
            """,
            server,
        )
        assertEquals("0.4.2", release.version)
        assertEquals(listOf("https://release.gartronis.de/wakeonnoti/stable/wakeonnoti-0.4.2.apk"), release.urls)
        assertEquals("6a3e6bab92b92cc874dd676167f02f9228d9825498ceb8bcf218a4e83277e757", release.sha256)
        assertEquals(1_300_000L, release.size)
    }

    @Test
    fun `the bridge manifest on GitHub sends an old app to the release server's file`() {
        // the one commit of release/version.json that hands installs of 0.4.1 and older over (README, "Releases
        // from the release server"): its url is the release server's file, which they take as any mirror
        val file = "https://release.gartronis.de/wakeonnoti/stable/wakeonnoti-0.4.2.apk"
        val release = read("""{"version": "0.4.2", "file": "WakeOnNoti.apk", "url": "$file", "urls": ["$file"]}""")
        assertEquals(listOf(file), release.urls)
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

    // ------------------------------------------------- an install that ends --

    private fun release(version: String) = Updater.Release(version, listOf(raw), "", 0, "")
    private val next = release("999.0.0")
    private val old = release("0.0.1")

    @Test
    fun `an install that ended without a result offers its release again`() {
        assertEquals(State.Available(next), Updater.afterNoResult(State.Installing(next)))
        assertEquals(State.Available(next), Updater.afterNoResult(State.Installing(next, asked = true)))
    }

    @Test
    fun `unless that release is no longer newer`() {
        assertEquals(State.Idle, Updater.afterNoResult(State.Installing(old)))
    }

    @Test
    fun `a state that is not installing stays as it is`() {
        for (s in listOf(State.Idle, State.Checking, State.UpToDate, State.Available(next), State.Downloading(next, 40), State.Failed("x", next))) {
            assertEquals(s, Updater.afterNoResult(s))
        }
    }

    @Test
    fun `a success changes nothing, Android is replacing the app`() {
        for (whose in InstallWatch.Whose.entries) {
            assertNull(Updater.afterResult(State.Installing(next, asked = true), whose, failure = null))
            assertNull(Updater.afterResult(State.Idle, whose, failure = null))
        }
    }

    @Test
    fun `the attempt's failure is shown with its release, for a retry`() {
        assertEquals(State.Failed("Update cancelled", next), Updater.afterResult(State.Installing(next, asked = true), CURRENT, "Update cancelled"))
        assertEquals(State.Failed("Install failed: x", next), Updater.afterResult(State.Installing(next), CURRENT, "Install failed: x"))
    }

    @Test
    fun `the aborted session the updater abandoned itself changes nothing`() {
        for (s in listOf(State.Idle, State.Available(next), State.Installing(next), State.Downloading(next, 3), State.Failed("x", next))) {
            assertNull(Updater.afterResult(s, ABANDONED, "Update cancelled"))
        }
    }

    @Test
    fun `a failure nobody waited for does not overwrite a check or an install running now`() {
        for (s in listOf(State.Checking, State.Downloading(next, 3), State.Installing(next), State.Installing(next, asked = true))) {
            assertNull(Updater.afterResult(s, OTHER, "Update cancelled"))
        }
    }

    @Test
    fun `a failure that came after the app gave the install up as gone is shown, with the release offered`() {
        assertEquals(State.Failed("Update cancelled", next), Updater.afterResult(State.Available(next), OTHER, "Update cancelled"))
        assertEquals(State.Failed("Install failed: y", next), Updater.afterResult(State.Failed("x", next), OTHER, "Install failed: y"))
    }

    @Test
    fun `an earlier process's failure is shown as before, with nothing to retry`() {
        assertEquals(State.Failed("Update cancelled", null), Updater.afterResult(State.Idle, OTHER, "Update cancelled"))
        assertEquals(State.Failed("Update cancelled", null), Updater.afterResult(State.UpToDate, OTHER, "Update cancelled"))
    }
}
