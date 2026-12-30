package io.github.artemiuss.notes.updates

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** The file of a release that Android can install. */
public class Apk internal constructor(
    public val name: String,
    public val size: Long,
    /** In lower-case hex. */
    public val sha256: String,
)

/** A release of the app on GitHub. */
public class Release private constructor(
    /** The name of the release in the repository, for example `v0.4.0`. */
    public val tag: String,
    internal val number: Version,
    /** Null if there is none, or none that can be checked. Then only the page is left. */
    public val apk: Apk?,
) {
    public val version: String get() = tag.removePrefix("v")

    /** Made from the checked tag and not taken from an answer, so that it cannot lead anywhere else. */
    public val page: String get() = "https://github.com/$REPOSITORY/releases/tag/$tag"

    /** False also if [installed] is not a version. */
    public fun isNewerThan(installed: String): Boolean = Version.parse(installed)?.let { number > it } == true

    override fun equals(other: Any?): Boolean = other is Release && other.tag == tag

    override fun hashCode(): Int = tag.hashCode()

    override fun toString(): String = tag

    public companion object {
        /** Null if the tag is not `v` and a version. */
        public fun of(tag: String): Release? = of(tag, null)

        /** [size] and [sha256] are of the APK. Null as well if they make no sense. */
        public fun of(tag: String, size: Long, sha256: String): Release? =
            if (size in 1..MAX_APK_BYTES && SHA256.matches(sha256)) of(tag, Apk(apkName(tag), size, sha256)) else null

        /** Every release has its APK under this name. */
        internal fun apkName(tag: String) = "notes-${tag.removePrefix("v")}.apk"

        private fun of(tag: String, apk: Apk?): Release? =
            if (tag.startsWith("v")) Version.parse(tag.drop(1))?.let { Release(tag, it, apk) } else null

        private val SHA256 = Regex("[0-9a-f]{64}")

        /** Version 0.3.3 has less than 6 MB. */
        private const val MAX_APK_BYTES = 50_000_000L
    }
}

/** The result of a look at the releases. */
public sealed interface Check {
    public data class Newer(val release: Release) : Check

    /** There is no newer one, or only a pre-release. */
    public data object UpToDate : Check

    /** No connection, or GitHub has a problem. */
    public data object Unreachable : Check

    /** GitHub allows 60 requests an hour from one address, which many phones can share. */
    public data object Limited : Check

    /** GitHub answered with something else than a release of this app. */
    public data object Unreadable : Check
}

/**
 * Asks the GitHub API for the latest release. Has a client of its own, so nothing that another part of the app adds to its
 * requests can get into this one. The request is the same for all users.
 */
public class GitHubReleases internal constructor(baseUrl: String) {
    public constructor() : this("https://api.github.com")

    internal val url = baseUrl.toHttpUrl().newBuilder().addPathSegments("repos/$REPOSITORY/releases/latest").build()

    /** Follows nobody to another address and does not repeat a request: the user can ask again. */
    private val client = OkHttpClient.Builder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Blocks. [installed] is compared here and not sent. */
    public fun check(installed: String): Check {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT).header("Accept", "application/vnd.github+json").build()
        return try {
            client.newCall(request).execute().use { read(it, installed) }
        } catch (_: IOException) {
            Check.Unreachable
        }
    }

    private fun read(response: Response, installed: String): Check = when {
        response.code == 200 -> compare(response, installed)
        response.code == 429 || response.code == 403 && isLimited(response) -> Check.Limited
        response.code == 408 || response.code >= 500 -> Check.Unreachable
        else -> Check.Unreadable
    }

    /** See https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api */
    private fun isLimited(response: Response) =
        response.header("x-ratelimit-remaining") == "0" || response.header("Retry-After") != null

    private fun compare(response: Response, installed: String): Check {
        val source = response.body.source()
        if (source.request(MAX_BYTES + 1)) return Check.Unreadable
        val json = try {
            Json.parseToJsonElement(source.readUtf8()) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        if (json == null) return Check.Unreadable
        val tag = text(json["tag_name"])
        val release = tag?.let { withApk(it, json) ?: Release.of(it) } ?: return Check.Unreadable
        if (Version.parse(installed) == null) return Check.Unreadable
        // The API leaves these out by itself. The suffix is for one that was not marked as a pre-release.
        val unfinished = release.number.isPreRelease || listOf("draft", "prerelease").any { isTrue(json[it]) }
        return if (!unfinished && release.isNewerThan(installed)) Check.Newer(release) else Check.UpToDate
    }

    private fun withApk(tag: String, json: JsonObject): Release? {
        val apk = (json["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .singleOrNull { text(it["name"]) == Release.apkName(tag) && text(it["state"]) == "uploaded" } ?: return null
        val size = (apk["size"] as? JsonPrimitive)?.longOrNull ?: return null
        val digest = text(apk["digest"])?.takeIf { it.startsWith("sha256:") } ?: return null
        return Release.of(tag, size, digest.removePrefix("sha256:"))
    }

    private fun text(value: Any?) = (value as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun isTrue(value: Any?) = (value as? JsonPrimitive)?.booleanOrNull == true

    private companion object {
        /** Far more than the description of a release needs. */
        const val MAX_BYTES = 2_000_000L
    }
}

/** GitHub refuses requests without one. It is the same for all versions of the app. */
internal const val USER_AGENT = "notes-android"

internal const val REPOSITORY = "artemiuss/notes-android"
