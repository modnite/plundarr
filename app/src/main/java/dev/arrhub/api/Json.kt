package dev.arrhub.api

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull

// Small helpers for reading the *arr JSON loosely. The servers add fields often,
// so reading by key is more forgiving than strict data classes.

internal fun JsonElement?.objOrNull(): JsonObject? = this as? JsonObject
internal fun JsonElement.arr(): JsonArray = (this as? JsonArray) ?: JsonArray(emptyList())
fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonElement.objects(): List<JsonObject> = arr().mapNotNull { it as? JsonObject }

/** Picks the poster image, preferring the public remoteUrl. */
internal fun JsonObject.posterUrl(): String? {
    val images = this["images"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return null
    val poster = images.mapNotNull { it as? JsonObject }.firstOrNull { it.str("coverType") == "poster" }
        ?: return null
    return poster.str("remoteUrl") ?: poster.str("url")?.takeIf { it.startsWith("http") }
}

internal fun JsonObject.with(vararg pairs: Pair<String, JsonElement>): JsonObject =
    JsonObject(this + pairs.toMap())

internal fun Any?.json(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is String -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is List<*> -> JsonArray(this.map { it.json() })
    is Map<*, *> -> JsonObject(this.entries.associate { (k, v) -> k.toString() to v.json() })
    else -> JsonPrimitive(toString())
}
