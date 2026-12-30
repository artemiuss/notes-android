package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.DriveException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Returns null if this is not a JSON object. The parser's exception is dropped because it quotes the input. */
internal fun parseJson(bytes: ByteArray): JsonObject? = try {
    Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
} catch (_: SerializationException) {
    null
} catch (_: CharacterCodingException) {
    null
}

internal fun unexpected(what: String) = DriveException("Unexpected answer from Drive: $what")

/** The string under [key], or null if there is none or it is something else. */
internal fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Null only if the field is absent. A value of another type is an error. */
internal fun JsonObject.optionalString(key: String): String? =
    if (isAbsent(key)) null else text(key)?.ifEmpty { null } ?: throw unexpected("wrong $key")

internal fun JsonObject.string(key: String): String = optionalString(key) ?: throw unexpected("no $key")

internal fun JsonObject.boolean(key: String): Boolean =
    (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: throw unexpected("no $key")

internal fun JsonObject.array(key: String): List<JsonElement> =
    get(key) as? JsonArray ?: throw unexpected("no $key")

internal fun JsonObject.isAbsent(key: String): Boolean = get(key).let { it == null || it is JsonNull }

internal fun JsonElement.asObject(): JsonObject = this as? JsonObject ?: throw unexpected("not an object")

internal fun JsonElement.asString(): String =
    (this as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content
        ?: throw unexpected("not a string")
