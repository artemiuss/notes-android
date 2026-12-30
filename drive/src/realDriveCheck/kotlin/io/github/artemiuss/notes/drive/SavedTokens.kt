package io.github.artemiuss.notes.drive

import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.readBytes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The sign-in of experiment E2, made by `python3 experiments/e2.py login`. The files are only read: a fresh access
 * token stays in memory, and the refresh token in the file remains valid.
 */
internal class SavedTokens(
    config: Path,
    private val http: OkHttpClient,
    private val tokenUrl: String = "https://oauth2.googleapis.com/token",
) : AccessTokens {
    private val client = read(config / "e2-client.json")["installed"] as? JsonObject
        ?: error("e2-client.json is not a Desktop app OAuth client")
    private val saved = read(config / "e2-token.json")
    private var access = saved.string("access_token")
    private var expiresAt = (saved["expires_at"] as? JsonPrimitive)?.doubleOrNull ?: 0.0   // in seconds

    val scopes: Set<String> = saved.text("scope").orEmpty().split(" ").toSet()

    @Synchronized
    override fun current(): String? = if (now() < expiresAt) access else refresh()

    @Synchronized
    override fun renew(rejected: String): String? = if (access != rejected) access else refresh()

    private fun refresh(): String? {
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", saved.string("refresh_token"))
            .add("client_id", client.string("client_id"))
            .add("client_secret", client.text("client_secret").orEmpty())
            .build()
        http.newCall(Request.Builder().url(tokenUrl).post(form).build()).execute().use { response ->
            val answer = parseJson(response.bytes(100_000) ?: ByteArray(0))
            if (!response.isSuccessful) {
                if (answer?.text("error") == "invalid_grant") return null
                throw IOException("The token request was refused: ${response.code}")
            }
            access = answer?.text("access_token") ?: throw IOException("The token response has no token")
            expiresAt = now() + ((answer["expires_in"] as? JsonPrimitive)?.doubleOrNull ?: 3600.0) - 60
        }
        return access
    }

    private fun now() = System.currentTimeMillis() / 1000.0

    private fun read(file: Path) = parseJson(file.readBytes()) ?: error("${file.fileName} is not valid JSON")
}
