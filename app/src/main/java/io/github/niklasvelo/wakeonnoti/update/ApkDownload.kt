package io.github.niklasvelo.wakeonnoti.update

import java.io.File
import java.io.IOException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest

/** The shape of [io.github.niklasvelo.wakeonnoti.actions.Http.download]. */
internal typealias Load = (url: String, dest: File, onChunk: (ByteArray, Int, Long, Long) -> Unit) -> Unit

/**
 * Gets a release's APK, and hands on only one that came from an https address and has exactly the
 * sha256 the manifest names. A manifest without a checksum or without an https address gets
 * nothing, and no file stays behind that was not handed on. No Android in it, so the unit tests
 * reach it.
 *
 * A redirect from https to http is not followed by Android's HttpURLConnection (AOSP's
 * `HttpHandler`: `setFollowSslRedirects(false)`), so the download fails there.
 */
internal object ApkDownload {
    private val SHA256 = Regex("[0-9a-f]{64}")

    private class Mismatch : IOException(
        "the download does not match the release's sha256 checksum – it was deleted and not installed, try again in a few minutes",
    )

    fun isHttps(url: String): Boolean = runCatching { URL(url).protocol.equals("https", ignoreCase = true) }.getOrDefault(false)

    /**
     * Blocking. The APK of [release] in [dir], which is emptied first. Its https mirrors are tried
     * in order; an address that is not https is never loaded. Throws, with a message for the user,
     * if none gives the release's file. [onFailure]: each address that did not, and why.
     */
    fun fetch(
        release: Updater.Release,
        dir: File,
        load: Load,
        onPercent: (Int) -> Unit = {},
        onFailure: (url: String, e: Exception) -> Unit = { _, _ -> },
    ): File {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }  // what an earlier attempt left
        if (!SHA256.matches(release.sha256)) {
            throw IOException("the update information has no sha256 checksum, so a download cannot be checked – nothing was installed")
        }
        val (urls, others) = release.urls.partition(::isHttps)
        others.forEach { onFailure(it, IOException("not an https address, not loaded")) }
        if (urls.isEmpty()) throw IOException("the update has no https download address – nothing was installed")
        var mismatch: Mismatch? = null
        var last: Exception? = null
        for (url in urls) {
            try {
                return fetchFrom(url, release, dir, load, onPercent)
            } catch (e: Exception) {
                onFailure(url, e)
                if (e is Mismatch) mismatch = e
                last = e
            }
        }
        // a wrong file says more than another mirror that could not be reached
        throw mismatch ?: if (last is UnknownHostException) {
            IOException("cannot reach the download server – check the internet connection and try again")
        } else {
            checkNotNull(last)
        }
    }

    private fun fetchFrom(url: String, release: Updater.Release, dir: File, load: Load, onPercent: (Int) -> Unit): File {
        val part = File(dir, "WakeOnNoti-${release.version}.apk.part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            onPercent(0)
            load(url, part) { buf, n, done, total ->
                digest.update(buf, 0, n)
                val size = if (total > 0) total else release.size
                if (size > 0) onPercent((done * 100 / size).toInt().coerceIn(0, 99))
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) throw Mismatch()
            val apk = File(dir, "WakeOnNoti-${release.version}.apk")
            if (!part.renameTo(apk)) throw IOException("could not store the download")
            return apk
        } finally {
            part.delete()  // nothing is left to delete once it was renamed
        }
    }
}
