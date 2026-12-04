// Adapted from https://github.com/keiyoushi/extensions-source (5582de79d8)
// Copyright extensions-source contributors, Apache-2.0
package exh.policy

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * SY-specific file
 * Reads the complete detail payload, not the extension's optional displayed-tag list.
 */
internal object MangaDotContentMetadata {
    fun parse(payload: String): JsonObject {
        val decoded = decode(payload).jsonObject
        val route = decoded["pages/MangaDetailPage"]?.jsonObject ?: decoded
        val data = route["data"]?.jsonObject ?: route
        val manga = data.getValue("mangaData").jsonObject.getValue("manga").jsonObject
        val genres = manga["genres"] as? JsonArray ?: error("MangaDot genre metadata is missing")
        val categories = manga["tags"] as? JsonArray ?: error("MangaDot tag metadata is missing")
        val tags = categories.flatMap { category ->
            (category.jsonObject["tags"] as? JsonArray ?: error("MangaDot tags are incomplete"))
                .map { it.jsonObject }
        }
        val names = genres.map { it.jsonPrimitive.content } +
            tags.map { it.getValue("name").jsonPrimitive.content }
        val adult = categories.any { it.jsonObject["is_adult"]?.jsonPrimitive?.booleanOrNull == true } ||
            tags.any { it["is_adult"]?.jsonPrimitive?.booleanOrNull == true }
        return buildJsonObject {
            put("rating", manga["content_rating"]?.jsonPrimitive?.contentOrNull ?: "unknown")
            put("adult", adult)
            put("tags", JsonArray(names.map(::JsonPrimitive)))
            put("provider", "mangadot")
        }
    }

    private fun decode(payload: String): JsonElement {
        require(payload.length <= 8 * 1024 * 1024) { "MangaDot metadata is too large" }
        val lines = payload.lineSequence().filter { it.isNotBlank() }.iterator()
        val flat = (Json.parseToJsonElement(lines.next()) as JsonArray).toMutableList()
        val promises = mutableMapOf<Int, Int>()
        lines.forEach { line ->
            val (head, body) = line.split(':', limit = 2)
            val value = Json.parseToJsonElement(body)
            val index = if (value is JsonArray) {
                val start = flat.size
                flat.addAll(value)
                start
            } else {
                value.jsonPrimitive.int
            }
            if (head.startsWith("P")) promises[head.drop(1).toInt()] = index
        }
        require(flat.size <= 100_000) { "MangaDot metadata has too many entries" }
        val cache = mutableMapOf<Int, JsonElement>()
        val visiting = mutableSetOf<Int>()
        fun resolve(index: Int, depth: Int): JsonElement {
            if (index < 0) return JsonNull
            cache[index]?.let { return it }
            require(depth <= 128 && visiting.add(index)) { "Invalid MangaDot metadata reference" }
            val result = when (val element = flat[index]) {
                JsonNull -> JsonNull
                is JsonPrimitive -> element
                is JsonArray -> when (element.firstOrNull()) {
                    JsonPrimitive("P") -> promises[element[1].jsonPrimitive.int]?.let { resolve(it, depth + 1) } ?: JsonNull
                    JsonPrimitive("Z") -> resolve(element[1].jsonPrimitive.int, depth + 1)
                    else -> JsonArray(element.map { resolve(it.jsonPrimitive.int, depth + 1) })
                }
                is JsonObject -> JsonObject(
                    element.entries.associate { (key, value) ->
                        flat[key.removePrefix("_").toInt()].jsonPrimitive.content to resolve(value.jsonPrimitive.int, depth + 1)
                    },
                )
            }
            visiting.remove(index)
            cache[index] = result
            return result
        }
        return resolve(0, 0)
    }
}
