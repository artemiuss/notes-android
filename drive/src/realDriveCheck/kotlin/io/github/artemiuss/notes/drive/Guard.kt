package io.github.artemiuss.notes.drive

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

internal const val FOLDER_TYPE = "application/vnd.google-apps.folder"

/**
 * Lets through only changes inside [folder] and its [subfolders], whatever the code under test does. Two more changes
 * are allowed: creating that folder in [root], once, and moving it to the trash.
 *
 * @param reader looks up where a file is, through a client without this guard
 */
internal class Guard(private val reader: GoogleDrive, private val folderName: String) : Interceptor {
    var root: String? = null
    var folder: String? = null

    /** Folders that the check created in [folder]. */
    val subfolders = HashSet<String>()

    /** The number of changes that were sent. */
    var changes = 0
        private set

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method != "GET") {
            check(isAllowed(request)) { "The guard refused a change outside the test folder" }
            changes++
        }
        return chain.proceed(request)
    }

    private fun isAllowed(request: Request): Boolean {
        val inside = subfolders + setOfNotNull(folder)
        for (parameter in request.url.queryParameterNames) when (parameter) {
            "uploadType", "fields" -> Unit
            "addParents", "removeParents" ->
                if (!inside.containsAll(request.url.queryParameterValues(parameter))) return false
            else -> return false
        }
        val path = request.url.encodedPath
        val fileId = path.substringAfterLast('/')
        return when {
            request.method == "POST" && path == "/upload/drive/v3/files" ->
                metadata(request, multipart = true)?.parents()?.singleOrNull() in inside
            request.method == "POST" && path == "/drive/v3/files" -> {
                val metadata = metadata(request)
                val parent = metadata?.parents()?.singleOrNull()
                metadata?.text("mimeType") == FOLDER_TYPE && parent != null &&
                    if (folder == null) parent == root && metadata.text("name") == folderName else parent == folder
            }
            request.method == "PATCH" && path == "/drive/v3/files/$folder" ->
                metadata(request) == JsonObject(mapOf("trashed" to JsonPrimitive(true)))
            request.method == "PATCH" && path in setOf("/drive/v3/files/$fileId", "/upload/drive/v3/files/$fileId") ->
                reader.get(fileId)?.parents?.singleOrNull() in inside
            else -> false
        }
    }

    private fun metadata(request: Request, multipart: Boolean = false): JsonObject? {
        val body = Buffer().also { request.body?.writeTo(it) }
        if (!multipart) return parseJson(body.readByteArray())
        // The first part: its headers, an empty line, and the JSON in one line.
        return parseJson(body.readUtf8().substringAfter("\r\n\r\n").substringBefore("\r\n").toByteArray())
    }

    private fun JsonObject.parents() = array("parents").map { it.asString() }
}
