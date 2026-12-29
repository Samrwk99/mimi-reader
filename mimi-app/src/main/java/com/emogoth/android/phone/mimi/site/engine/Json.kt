package com.emogoth.android.phone.mimi.site.engine

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

// Sites disagree about types: a number may arrive as text, a flag as 0, "0" or false, and a missing
// value as null, "" or nothing at all. These read whatever is there and never throw.

internal fun JsonElement?.asTextOrNull(): String? =
        if (this != null && isJsonPrimitive) asString.takeIf { it.isNotEmpty() } else null

internal fun JsonElement?.asObjectOrNull(): JsonObject? = if (this != null && isJsonObject) asJsonObject else null

internal fun JsonElement?.asList(): List<JsonElement> = if (this != null && isJsonArray) asJsonArray.toList() else emptyList()

internal fun JsonObject.text(name: String): String? = get(name).asTextOrNull()

internal fun JsonObject.long(name: String): Long {
    val text = text(name) ?: return 0
    return text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong() ?: 0
}

internal fun JsonObject.int(name: String): Int = long(name).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

/** True for true, 1, "1" and any other number above zero. */
internal fun JsonObject.flag(name: String): Boolean = text(name).let { it == "true" || (it?.toDoubleOrNull() ?: 0.0) > 0 }

internal fun JsonObject.obj(name: String): JsonObject? = get(name).asObjectOrNull()

internal fun JsonObject.list(name: String): List<JsonElement> = get(name).asList()

internal fun JsonObject.objects(name: String): List<JsonObject> = list(name).mapNotNull { it.asObjectOrNull() }

internal fun jsonArrayOf(items: List<JsonElement>): JsonArray = JsonArray().also { array -> items.forEach(array::add) }
