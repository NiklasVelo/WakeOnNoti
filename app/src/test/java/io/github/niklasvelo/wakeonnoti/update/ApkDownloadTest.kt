package io.github.niklasvelo.wakeonnoti.update

import io.github.niklasvelo.wakeonnoti.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

/** What a download has to be before it is installed: from https, with the manifest's sha256. */
class ApkDownloadTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val apk = "abc".toByteArray()
    private val tampered = "abd".toByteArray()

    /** The sha256 of "abc", the standard's own example. */
    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    private val first = "https://example.com/one/WakeOnNoti.apk"
    private val second = "https://example.org/two/WakeOnNoti.apk"
    private val plain = "http://example.com/one/WakeOnNoti.apk"

    /** What each address answers; any other one is a 404. */
    private val served = mutableMapOf<String, ByteArray>()

    /** Addresses that break off after the first byte, with this. */
    private val broken = mutableMapOf<String, IOException>()
    private val loaded = mutableListOf<String>()
    private val failed = mutableListOf<String>()

    private val load: Load = { url, dest, onChunk ->
        loaded += url
        broken[url]?.let {
            dest.writeBytes(apk.copyOf(1))
            throw it
        }
        val bytes = served[url] ?: throw IOException("HTTP 404 for $url")
        dest.writeBytes(bytes)
        onChunk(bytes, bytes.size, bytes.size.toLong(), bytes.size.toLong())
    }

    private val dir by lazy { File(temp.root, "update") }

    private fun release(vararg urls: String, sha256: String = sha) = Updater.Release("9.0.0", urls.toList(), sha256, apk.size.toLong(), "")

    private fun fetch(release: Updater.Release) = ApkDownload.fetch(release, dir, load, onFailure = { url, _ -> failed += url })

    /** Why [release] is not installed; no file may be left of the attempt. */
    private fun refused(release: Updater.Release): String {
        val e = assertThrows(IOException::class.java) { fetch(release) }
        assertEquals("files left behind", emptyList<String>(), files())
        return e.message.orEmpty()
    }

    private fun files() = dir.list().orEmpty().sorted()

    // -------------------------------------------------------------- accepted --

    @Test
    fun `an https download with the manifest's sha256 is accepted`() {
        served[first] = apk

        val file = fetch(release(first))

        assertEquals(File(dir, "WakeOnNoti-9.0.0.apk"), file)
        assertEquals("abc", file.readText())
        assertEquals(listOf("WakeOnNoti-9.0.0.apk"), files())
        assertEquals(listOf(first), loaded)
        assertEquals(emptyList<String>(), failed)
    }

    @Test
    fun `the sha256 may be written in capital letters`() {
        served[first] = apk
        val release = Updater.parseManifest("""{"version": "9.0.0", "url": "$first", "sha256": "${sha.uppercase()}"}""", first)

        assertEquals("abc", fetch(release).readText())
    }

    @Test
    fun `progress is told, short of done until the checksum is checked`() {
        served[first] = apk
        val percents = mutableListOf<Int>()

        ApkDownload.fetch(release(first), dir, load, onPercent = { percents += it })

        assertEquals(listOf(0, 99), percents)
    }

    // ----------------------------------------------------------------- https --

    @Test
    fun `an http address is refused and not even loaded`() {
        served[plain] = apk

        assertTrue(refused(release(plain)).contains("https"))
        assertEquals(emptyList<String>(), loaded)
        assertEquals(listOf(plain), failed)
    }

    @Test
    fun `nor is anything else that is not https`() {
        for (url in listOf("HTTP://example.com/a.apk", "ftp://example.com/a.apk", "file:///sdcard/a.apk", "jar:$first!/a", "//example.com/a.apk", "example.com/a.apk", "")) {
            served[url] = apk
            assertFalse(url, ApkDownload.isHttps(url))
            assertTrue(url, refused(release(url)).contains("https"))
        }
        assertTrue(refused(release()).contains("https"))
        assertEquals(emptyList<String>(), loaded)
    }

    @Test
    fun `an http mirror is passed over for an https one`() {
        served[plain] = apk
        served[first] = apk

        fetch(release(plain, first))

        assertEquals(listOf(first), loaded)
        assertEquals(listOf(plain), failed)
    }

    @Test
    fun `a manifest naming an http file is refused`() {
        val release = Updater.parseManifest("""{"version": "9.0.0", "file": "$plain", "sha256": "$sha"}""", first)
        served[plain] = apk

        assertTrue(refused(release).contains("https"))
        assertEquals(emptyList<String>(), loaded)
    }

    @Test
    fun `the update channel itself is https`() {
        assertTrue(ApkDownload.isHttps(BuildConfig.UPDATE_MANIFEST_URL))
    }

    // ---------------------------------------------------------------- sha256 --

    @Test
    fun `a manifest without a sha256 is refused before anything is loaded`() {
        served[first] = apk
        for (field in listOf("", """, "sha256": """"", """, "sha256": null""")) {
            val release = Updater.parseManifest("""{"version": "9.0.0", "url": "$first"$field}""", first)

            assertTrue(field, refused(release).contains("no sha256"))
        }
        assertEquals(emptyList<String>(), loaded)
    }

    @Test
    fun `what is no sha256 counts as none`() {
        served[first] = apk
        for (bad in listOf(" ", "abc", sha.dropLast(1), sha + "0", "sha256:$sha", "g" + sha.drop(1))) {
            assertTrue(bad, refused(release(first, sha256 = bad)).contains("no sha256"))
        }
        assertEquals(emptyList<String>(), loaded)
    }

    @Test
    fun `a download with another sha256 is refused and deleted`() {
        served[first] = tampered

        val why = refused(release(first))

        assertTrue(why, why.contains("does not match") && why.contains("sha256"))
        assertEquals(listOf(first), loaded)
        assertEquals(listOf(first), failed)
    }

    @Test
    fun `after a wrong file the next mirror is tried, and only its file stays`() {
        served[first] = tampered
        served[second] = apk

        assertEquals("abc", fetch(release(first, second)).readText())
        assertEquals(listOf("WakeOnNoti-9.0.0.apk"), files())
        assertEquals(listOf(first, second), loaded)
    }

    @Test
    fun `a wrong file is what the user reads, also when the other mirror cannot be reached`() {
        served[first] = tampered
        broken[second] = UnknownHostException("example.org")

        assertTrue(refused(release(first, second)).contains("does not match"))
    }

    // --------------------------------------------------------- other failures --

    @Test
    fun `a download that breaks off leaves no file`() {
        broken[first] = IOException("connection reset")

        assertEquals("connection reset", refused(release(first)))
    }

    @Test
    fun `a server that cannot be reached is said in words`() {
        broken[first] = UnknownHostException("example.com")

        assertTrue(refused(release(first)).startsWith("cannot reach the download server"))
    }

    @Test
    fun `what an earlier attempt left is gone, also when the new one is refused`() {
        dir.mkdirs()
        File(dir, "WakeOnNoti-8.0.0.apk").writeText("old")

        refused(release(first, sha256 = ""))
    }
}
