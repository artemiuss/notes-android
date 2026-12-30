package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.Drive
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.RemoteRevision
import io.github.artemiuss.notes.sync.TextHash
import java.time.DateTimeException
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Stands for My Drive itself wherever the ID of a folder is expected. */
public const val MY_DRIVE: String = "root"

/**
 * The folder in Google Drive, through the Drive REST API v3. Calls block the thread.
 *
 * Reads are repeated after temporary failures. A change is repeated only if Drive certainly did not carry it out:
 * after a rejected token, and a creation also after a rate limit. An update, a rename or a move to the trash is not
 * repeated after a rate limit, because the caller has checked the version right before it and the pause would make
 * that check worthless.
 *
 * Exception messages contain no tokens, texts or names.
 *
 * @param client its connections are shared; its settings for timeouts, repeats, redirects and caching are not used
 * @param pause waits for the given number of milliseconds before a request is repeated
 */
public class GoogleDrive(
    client: OkHttpClient,
    tokens: AccessTokens,
    baseUrl: String = "https://www.googleapis.com",
    pause: (Long) -> Unit = Thread::sleep,
) : Drive {
    private val base = baseUrl.toHttpUrl()
    private val requests = Requests(client, tokens, pause)

    override fun get(fileId: String): RemoteFile? = requests.sendOrNull(
        Request(url(FILES, fileId) { addQueryParameter("fields", FILE_FIELDS) }),
        Repeat.TEMPORARY,
        Subject.FILE,
        { it.status == 404 && "notFound" in it.reasons },
    ) { file(json(it)) }

    override fun list(folderId: String): List<RemoteFile> =
        search(isIn(folderId)).onEach {
            // Without its parents, the file would look as if it had been moved out of the folder.
            if (it.parents.isEmpty()) throw unexpected("no parents")
        }

    private fun isIn(folderId: String) =
        "'${folderId.replace("\\", "\\\\").replace("'", "\\'")}' in parents and trashed = false"

    /** All files that match. See https://developers.google.com/workspace/drive/api/guides/search-files */
    internal fun search(query: String): List<RemoteFile> {
        val url = url(FILES) {
            addQueryParameter("q", query)
            addQueryParameter("fields", "nextPageToken,incompleteSearch,files($FILE_FIELDS)")
        }
        return pages(url, Subject.FOLDER) { page ->
            if (page.boolean("incompleteSearch")) throw DriveException("Drive returned an incomplete listing")
            page.array("files").map { file(it.asObject()) }
        }
    }

    override fun newFileId(): String {
        val url = url("$FILES/generateIds") {
            addQueryParameter("count", "1")
            addQueryParameter("fields", "ids")
        }
        return requests.send(Request(url), Repeat.TEMPORARY, Subject.FOLDER) {
            json(it).array("ids").firstOrNull()?.asString() ?: throw unexpected("no ids")
        }
    }

    override fun create(folderId: String, fileId: String, name: String, bytes: ByteArray): RemoteFile? {
        checkSize(bytes)
        val type = typeOf(name)
        val metadata = json {
            put("id", fileId)
            put("name", name)
            put("mimeType", type.toString())
            putJsonArray("parents") { add(folderId) }
        }
        val body = MultipartBody.Builder().setType(MULTIPART)
            .addPart(metadata).addPart(bytes.toRequestBody(type)).build()
        val url = url("$UPLOAD$FILES") {
            addQueryParameter("uploadType", "multipart")
            addQueryParameter("fields", FILE_FIELDS)
        }
        return requests.sendOrNull(
            change("POST", url, body),
            Repeat.RATE_LIMITED,
            Subject.NEW_FILE,
            ::idInUse,
        ) { textFile(json(it)) }
    }

    private fun idInUse(failure: Failure) = failure.status == 409 && "fileIdInUse" in failure.reasons

    override fun update(fileId: String, name: String, bytes: ByteArray): RemoteFile {
        checkSize(bytes)
        val url = url("$UPLOAD$FILES", fileId) {
            addQueryParameter("uploadType", "media")
            addQueryParameter("fields", FILE_FIELDS)
        }
        val request = change("PATCH", url, bytes.toRequestBody(typeOf(name)))
        return requests.send(request, Repeat.NEVER, Subject.FILE) { textFile(json(it)) }
    }

    override fun rename(fileId: String, name: String): RemoteFile = patch(fileId) { put("name", name) }

    override fun setTrashed(fileId: String, trashed: Boolean): RemoteFile = patch(fileId) { put("trashed", trashed) }

    private fun patch(fileId: String, metadata: JsonObjectBuilder.() -> Unit): RemoteFile {
        val url = url(FILES, fileId) { addQueryParameter("fields", FILE_FIELDS) }
        return requests.send(change("PATCH", url, json(metadata)), Repeat.NEVER, Subject.FILE) { file(json(it)) }
    }

    override fun download(fileId: String): ByteArray = media(url(FILES, fileId) { addQueryParameter("alt", "media") })

    override fun revisions(fileId: String): List<RemoteRevision> {
        val url = url(FILES, fileId, "revisions") {
            addQueryParameter("fields", "nextPageToken,revisions(id,md5Checksum)")
        }
        return pages(url, Subject.FILE) { page ->
            page.array("revisions").map { it.asObject() }.map { RemoteRevision(it.string("id"), it.md5()) }
        }
    }

    override fun downloadRevision(fileId: String, revisionId: String): ByteArray =
        media(url(FILES, fileId, "revisions", revisionId) { addQueryParameter("alt", "media") })

    // --- not needed for sync -------------------------------------------------------------------------------------

    /** The subfolders that are not trashed, in no particular order. */
    public fun folders(parentId: String = MY_DRIVE): List<RemoteFile> =
        search("${isIn(parentId)} and mimeType = '$FOLDER'")

    /**
     * Creates an empty folder with an ID from [newFileId]. Like [create], it returns null if the ID is in use, so an
     * attempt with a lost response can be made again with the same ID and never leads to a second folder.
     */
    public fun createFolder(parentId: String, folderId: String, name: String): RemoteFile? {
        val metadata = json {
            put("id", folderId)
            put("name", name)
            put("mimeType", FOLDER)
            putJsonArray("parents") { add(parentId) }
        }
        val url = url(FILES) { addQueryParameter("fields", FILE_FIELDS) }
        return requests.sendOrNull(change("POST", url, metadata), Repeat.RATE_LIMITED, Subject.NEW_FILE, ::idInUse) {
            file(json(it))
        }
    }

    /** The e-mail address of the account that the access token belongs to. */
    public fun accountEmail(): String {
        val url = url("drive/v3/about") { addQueryParameter("fields", "user(emailAddress)") }
        return requests.send(Request(url), Repeat.TEMPORARY, Subject.FOLDER) {
            (json(it)["user"] ?: throw unexpected("no user")).asObject().string("emailAddress")
        }
    }

    // --- requests ------------------------------------------------------------------------------------------------

    private fun url(path: String, vararg segments: String, query: HttpUrl.Builder.() -> Unit): HttpUrl {
        // These would silently lead to another address, for example to the list of all files.
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw DriveException("Not a valid ID", onlyThisFile = true)
        }
        return base.newBuilder().addPathSegments(path).apply { segments.forEach(::addPathSegment) }.apply(query).build()
    }

    private fun change(method: String, url: HttpUrl, body: RequestBody) =
        Request.Builder().url(url).method(method, OneShotBody(body)).build()

    private fun json(build: JsonObjectBuilder.() -> Unit): RequestBody =
        buildJsonObject(build).toString().toByteArray().toRequestBody(JSON)

    /** Collects the items of all pages. There is no result unless every page arrives. */
    private fun <T> pages(first: HttpUrl, subject: Subject, items: (JsonObject) -> List<T>): List<T> {
        val all = ArrayList<T>()
        val seen = HashSet<String>()
        var next: String? = null
        do {
            val url = first.newBuilder().addQueryParameter("pageSize", "1000")
            next?.let { url.addQueryParameter("pageToken", it) }
            val page = requests.send(Request(url.build()), Repeat.TEMPORARY, subject, ::json)
            all += items(page)
            next = page.optionalString("nextPageToken")
            if (next != null && !seen.add(next)) throw unexpected("the same page again")
        } while (next != null)
        return all
    }

    private fun media(url: HttpUrl): ByteArray {
        // Without compression, a response that breaks off is always noticed by its length.
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
        return requests.send(request, Repeat.TEMPORARY, Subject.FILE) {
            if (it.code == PARTIAL_CONTENT) throw unexpected("only a part of the text")
            it.bytes(MAX_TEXT_BYTES) ?: throw tooLarge()
        }
    }

    /** Drive takes the type of a file from its last upload, so an update has to repeat it. */
    private fun typeOf(name: String) = if (name.endsWith(".txt", ignoreCase = true)) TEXT else MARKDOWN

    private fun checkSize(bytes: ByteArray) {
        if (bytes.size > MAX_TEXT_BYTES) throw tooLarge()
    }

    private fun tooLarge() = DriveException("The text is larger than 5 MB", onlyThisFile = true)

    // --- responses -----------------------------------------------------------------------------------------------

    private fun json(response: Response): JsonObject =
        response.bytes(MAX_JSON_BYTES)?.let(::parseJson) ?: throw unexpected("not JSON")

    private fun file(json: JsonObject) = RemoteFile(
        id = json.string("id"),
        name = json.string("name"),
        text = json.md5(),
        revisionId = json.optionalString("headRevisionId"),
        // Absent for the root folder and for files whose folder the user cannot see.
        parents = if (json.isAbsent("parents")) emptySet() else json.array("parents").map { it.asString() }.toSet(),
        trashed = json.boolean("trashed"),
        explicitlyTrashed = json.boolean("explicitlyTrashed"),
        modifiedAt = json.text("modifiedTime")?.let(::millis),
    )

    /** The date is only shown to the user, so an unreadable one must not stop sync. */
    private fun millis(time: String): Long? = try {
        OffsetDateTime.parse(time).toInstant().toEpochMilli()
    } catch (_: DateTimeException) {
        null
    } catch (_: ArithmeticException) {
        null
    }

    /** The answer to an upload. Such a file always has an MD5. */
    private fun textFile(json: JsonObject) = file(json).also { if (it.text == null) throw unexpected("no md5Checksum") }

    private fun JsonObject.md5(): TextHash? =
        optionalString("md5Checksum")?.also { if (!MD5.matches(it)) throw unexpected("wrong md5Checksum") }

    private companion object {
        const val FILES = "drive/v3/files"
        const val UPLOAD = "upload/"
        const val FOLDER = "application/vnd.google-apps.folder"
        const val FILE_FIELDS = "id,name,md5Checksum,headRevisionId,trashed,explicitlyTrashed,parents,modifiedTime"
        const val PARTIAL_CONTENT = 206

        /**
         * The documented limit of the upload types used here, so that every text that was downloaded can be uploaded
         * again. See https://developers.google.com/workspace/drive/api/guides/manage-uploads
         */
        const val MAX_TEXT_BYTES = 5_000_000L

        /** Far more than a page of 1000 files needs. */
        const val MAX_JSON_BYTES = 20_000_000L

        val MD5 = Regex("[0-9a-f]{32}")
        val JSON = "application/json; charset=UTF-8".toMediaType()
        val MULTIPART = "multipart/related".toMediaType()
        val MARKDOWN = "text/markdown".toMediaType()
        val TEXT = "text/plain".toMediaType()
    }
}
