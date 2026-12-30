package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.textHash
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okio.Buffer

/** A small Drive for the rehearsal of the real check: files with revisions, two items on a page, and OAuth. */
class FakeDrive : Dispatcher() {
    class File(val id: String, var name: String, var parent: String?, val type: String) {
        val revisions = ArrayList<Pair<String, ByteArray>>()
        var trashed = false
    }

    private class Refused(val status: Int, val reason: String) : Exception()

    val files = LinkedHashMap<String, File>()
    val validTokens = HashSet<String>()

    /** The method and the file or folder of every change. */
    val changes = ArrayList<Pair<String, String>>()
    private var count = 0

    /** Like the real Drive, it answers with this ID, also to requests that call it `root`. */
    val myDrive = add("My Drive", null, "application/vnd.google-apps.folder", id = "my-drive")

    @Synchronized
    fun add(name: String, parent: String?, type: String, bytes: ByteArray? = null, id: String = next("file")): File =
        File(id, name, parent, type).also { file ->
            files[id] = file
            bytes?.let { file.revisions += next("rev") to it }
        }

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse = try {
        MockResponse.Builder().body(Buffer().write(respond(request))).build()
    } catch (e: Refused) {
        MockResponse.Builder().code(e.status).body("""{"error":{"errors":[{"reason":"${e.reason}"}]}}""").build()
    }

    private fun next(kind: String) = "$kind-${++count}"

    private fun respond(request: RecordedRequest): ByteArray {
        val path = request.url.encodedPath
        if (path == "/token") return token(request.body!!.utf8())
        if (request.headers["Authorization"]?.removePrefix("Bearer ") !in validTokens) throw Refused(401, "authError")
        if (path == "/drive/v3/files/generateIds") return """{"ids":["${next("new")}"]}""".toByteArray()

        val upload = path.startsWith("/upload")
        val segments = path.substringAfter("/drive/v3/files").split("/").drop(1)
        if (segments.isEmpty()) return (if (request.method == "GET") list(request) else create(request, upload)).bytes()
        val file = files[realId(segments[0])] ?: throw Refused(404, "notFound")
        val media = request.url.queryParameter("alt") == "media"
        return when {
            request.method == "PATCH" -> {
                request.url.queryParameter("addParents")?.let { file.parent = it }
                change(file, request.body!!.toByteArray(), upload).bytes()
            }
            segments.size == 3 && media -> file.revisions.first { it.first == segments[2] }.second
            segments.size == 2 -> page("revisions", request, file.revisions.map { (id, bytes) ->
                buildJsonObject { put("id", id); put("md5Checksum", textHash(bytes)) }
            }).bytes()
            media -> file.revisions.last().second
            else -> json(file).bytes()
        }
    }

    private fun token(form: String): ByteArray {
        check("refresh_token=the-refresh-token" in form && "client_secret=the-client-secret" in form)
        val token = next("fresh-token").also { validTokens += it }
        return """{"access_token":"$token","expires_in":3600}""".toByteArray()
    }

    private fun list(request: RecordedRequest): JsonObject {
        val query = request.url.queryParameter("q")!!.replace("'root' in", "'${myDrive.id}' in")
        val found = files.values.filter {
            val matches = "'${it.parent}' in parents" in query ||
                "name = '${it.name}' and mimeType = '${it.type}'" in query
            matches && !isTrashed(it) && ("mimeType = " !in query || "mimeType = '${it.type}'" in query)
        }
        return page("files", request, found.map(::json))
    }

    private fun page(key: String, request: RecordedRequest, items: List<JsonObject>): JsonObject = buildJsonObject {
        val start = request.url.queryParameter("pageToken")?.toInt() ?: 0
        putJsonArray(key) { items.drop(start).take(2).forEach { add(it) } }
        put("incompleteSearch", false)
        if (start + 2 < items.size) put("nextPageToken", "${start + 2}")
    }

    private fun create(request: RecordedRequest, upload: Boolean): JsonObject {
        val body = request.body!!.utf8()
        val metadata = parseJson((if (upload) body.split("\r\n")[3] else body).toByteArray())!!
        val id = metadata.text("id") ?: next("folder")
        if (id in files) throw Refused(409, "fileIdInUse")
        val parent = realId(metadata.array("parents").single().asString())
        val media = if (upload) body.split("\r\n\r\n", limit = 3)[2].substringBeforeLast("\r\n--") else null
        changes += "POST" to parent
        return json(add(metadata.string("name"), parent, metadata.string("mimeType"), media?.toByteArray(), id))
    }

    private fun change(file: File, body: ByteArray, upload: Boolean): JsonObject {
        changes += "PATCH" to file.id
        if (upload) file.revisions += next("rev") to body
        else parseJson(body)!!.forEach { (key, value) ->
            when (key) {
                "name" -> file.name = value.asString()
                "trashed" -> file.trashed = value == JsonPrimitive(true)
                else -> error(key)
            }
        }
        return json(file)
    }

    private fun realId(id: String) = if (id == "root") myDrive.id else id

    private fun isTrashed(file: File): Boolean = file.trashed || files[file.parent]?.let(::isTrashed) == true

    private fun json(file: File) = buildJsonObject {
        put("id", file.id)
        put("name", file.name)
        put("mimeType", file.type)
        put("trashed", isTrashed(file))
        put("explicitlyTrashed", file.trashed)
        file.parent?.let { putJsonArray("parents") { add(it) } }
        file.revisions.lastOrNull()?.let { (id, bytes) ->
            put("headRevisionId", id)
            put("md5Checksum", textHash(bytes))
        }
    }

    private fun JsonObject.bytes() = toString().toByteArray()
}
