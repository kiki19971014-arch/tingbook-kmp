package com.tingbook.shared.codec

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray

/**
 * 复刻 org.json 的 opt* 容错语义，避免严格 data class 反序列化导致的类型漂移。
 * 仅作底层解析器使用，不引入 ContentNegotiation。
 */
object JsonOpt {

    val json: Json = Json { isLenient = true; ignoreUnknownKeys = true }

    /** org.json 解析失败时按 JSONObject() 空对象处理的等价物 */
    val EMPTY_OBJECT: JsonObject = JsonObject(emptyMap())

    fun parseObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject

    fun parseArray(text: String): JsonArray? =
        runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonArray

    /** 必须按 key 存在判定：{"dir":null} 时 has("dir") == true */
    fun has(obj: JsonObject?, key: String): Boolean = obj != null && key in obj

    /** org.json.optString：JsonPrimitive.content 原样返回（数字字面量不丢精度/格式） */
    fun optString(obj: JsonObject?, key: String, default: String = ""): String {
        val element = obj?.get(key) ?: return default
        return when (element) {
            JsonNull -> default
            is JsonPrimitive -> element.content
            else -> element.toString()
        }
    }

    private fun rawNumber(obj: JsonObject?, key: String): String? =
        optString(obj, key).takeIf { it.isNotBlank() }

    fun optInt(obj: JsonObject?, key: String, default: Int = 0): Int {
        val raw = rawNumber(obj, key) ?: return default
        return raw.toIntOrNull()
            ?: raw.toDoubleOrNull()?.toInt()
            ?: default
    }

    fun optLong(obj: JsonObject?, key: String, default: Long = 0L): Long {
        val raw = rawNumber(obj, key) ?: return default
        return raw.toLongOrNull()
            ?: raw.toDoubleOrNull()?.toLong()
            ?: default
    }

    /** org.json.optBoolean 兼容字符串 "true"/"false" */
    fun optBoolean(obj: JsonObject?, key: String, default: Boolean = false): Boolean {
        val element = obj?.get(key) ?: return default
        return when (element) {
            is JsonPrimitive -> when (element.content.lowercase()) {
                "true" -> true
                "false" -> false
                else -> default
            }
            else -> default
        }
    }

    fun optJSONObject(obj: JsonObject?, key: String): JsonObject? = obj?.get(key) as? JsonObject

    fun optJSONArray(obj: JsonObject?, key: String): JsonArray? = obj?.get(key) as? JsonArray

    /** 数值型 id 用 JsonPrimitive(Long)，其余原样字符串；输出紧凑无空格，例：[123,456] */
    fun compactJsonArray(ids: List<String>): String =
        buildJsonArray {
            ids.forEach { id ->
                val asLong = id.toLongOrNull()
                add(if (asLong != null) JsonPrimitive(asLong) else JsonPrimitive(id))
            }
        }.toString()

    /** 从 JsonArray 中安全取 JSONObject */
    fun elementAt(array: JsonArray?, index: Int): JsonObject? =
        array?.getOrNull(index) as? JsonObject

    /** 将任意 JsonElement 转成紧凑文本 */
    fun compactText(element: JsonElement): String = element.toString()
}
