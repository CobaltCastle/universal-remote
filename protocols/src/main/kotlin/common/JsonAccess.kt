package io.github.rakiir.universalremote.protocols.common

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Lenient helpers for reading replies from TVs: anything missing or of an
// unexpected type is null, never an exception. Key lookup ignores case because
// some firmware versions change it.

internal fun parseObject(text: String): JsonObject? =
    runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

internal operator fun JsonElement?.div(key: String): JsonElement? =
    (this as? JsonObject)?.entries?.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value

internal val JsonElement?.text: String?
    get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

internal val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray).orEmpty()
