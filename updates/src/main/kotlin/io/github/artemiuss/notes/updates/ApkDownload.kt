package io.github.artemiuss.notes.updates

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

public enum class Download {
    /** The file has the size and the checksum that GitHub has given for it. */
    DONE,

    /** No connection, the connection was lost, or GitHub has a problem. */
    UNREACHABLE,

    /** GitHub answered with something else than the file. */
    UNREADABLE,

    /** The size or the checksum is wrong. */
    WRONG_FILE,

    /** The file could not be written. */
    NOT_STORED,
}

/** Downloads the APK of a release. The only addresses are those of GitHub, always over TLS. */
public class ApkDownload internal constructor(baseUrl: String, private val isAllowed: (HttpUrl) -> Boolean) {
    public constructor() : this("https://github.com", { it.isHttps && it.port == 443 && it.host in HOSTS })

    private val base = baseUrl.toHttpUrl()

    /** Redirects are followed here and not by OkHttp, so that each address can be checked first. */
    private val client = OkHttpClient.Builder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * Blocks. Unless the result is [Download.DONE], there is no file afterwards.
     *
     * @param onProgress gets the number of bytes so far. An exception from it ends the download and is passed on.
     */
    public fun download(release: Release, file: File, onProgress: (Long) -> Unit): Download {
        val apk = requireNotNull(release.apk)
        var isDone = false
        try {
            val url = base.newBuilder().addPathSegments("$REPOSITORY/releases/download/${release.tag}/${apk.name}").build()
            val result = follow(url) { save(it, apk, file, onProgress) }
            isDone = result == Download.DONE
            return result
        } catch (_: IOException) {
            return Download.UNREACHABLE
        } finally {
            if (!isDone) file.delete()
        }
    }

    private fun follow(first: HttpUrl, save: (Response) -> Download): Download {
        var url = first
        repeat(MAX_REDIRECTS + 1) {
            if (!isAllowed(url)) return Download.UNREADABLE
            // Without compression, the length of the answer is that of the file.
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT)
                .header("Accept", "application/octet-stream").header("Accept-Encoding", "identity").build()
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> return save(response)
                    301, 302, 303, 307, 308 -> url = response.header("Location")?.let(url::resolve) ?: return Download.UNREADABLE
                    408, 429, in 500..599 -> return Download.UNREACHABLE
                    else -> return Download.UNREADABLE
                }
            }
        }
        return Download.UNREADABLE
    }

    private fun save(response: Response, apk: Apk, file: File, onProgress: (Long) -> Unit): Download {
        val length = response.body.contentLength()
        if (length != -1L && length != apk.size) return Download.WRONG_FILE
        val source = response.body.source()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        val out = stored { file.outputStream() } ?: return Download.NOT_STORED
        out.use {
            while (true) {
                val count = source.read(buffer)
                if (count == -1) break
                size += count
                if (size > apk.size) return Download.WRONG_FILE
                digest.update(buffer, 0, count)
                stored { out.write(buffer, 0, count) } ?: return Download.NOT_STORED
                onProgress(size)
            }
        }
        return if (size == apk.size && digest.hex() == apk.sha256) Download.DONE else Download.WRONG_FILE
    }

    /** Tells a full disk from a lost connection. */
    private fun <T : Any> stored(action: () -> T): T? = try {
        action()
    } catch (_: IOException) {
        null
    }

    private companion object {
        const val MAX_REDIRECTS = 3

        /** The second one is where GitHub sends requests for the files of a release, seen on 2026-12-30. */
        val HOSTS = setOf("github.com", "release-assets.githubusercontent.com")
    }
}

/** Copies [this] to [out] and returns the SHA-256 of what was copied. */
public fun File.copyWithSha256(out: OutputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            digest.update(buffer, 0, count)
            out.write(buffer, 0, count)
        }
    }
    return digest.hex()
}

private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }
