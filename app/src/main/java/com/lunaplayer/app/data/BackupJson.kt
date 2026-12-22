package com.lunaplayer.app.data

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject

internal data class BackupSummary(val id: String, val title: String, val detail: String)

/** Small preference objects have tighter bounds than streamed collections and queues. */
internal fun readBackupObject(input: JsonReader, maxItems: Int = 256, maxNodes: Int = 16_384): JSONObject {
    var remaining = maxNodes
    fun value(depth: Int): Any {
        require(depth <= 12 && --remaining >= 0) { "Settings are too complex." }
        return when (input.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                input.beginObject()
                while (input.hasNext()) {
                    val key = input.nextName()
                    require(key.length <= 256 && !has(key)) { "Invalid or duplicate setting." }
                    put(key, value(depth + 1))
                }
                input.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                input.beginArray()
                while (input.hasNext()) {
                    require(length() < maxItems) { "Too many settings in a list." }
                    put(value(depth + 1))
                }
                input.endArray()
            }
            JsonToken.NUMBER -> input.nextString().let {
                it.toIntOrNull() ?: it.toLongOrNull() ?: it.toDouble().also { n -> require(n.isFinite()) }
            }
            JsonToken.BOOLEAN -> input.nextBoolean()
            JsonToken.STRING -> input.nextString().also { require(it.length <= 16_384) }
            JsonToken.NULL -> { input.nextNull(); JSONObject.NULL }
            else -> error("Incomplete JSON")
        }
    }
    require(input.peek() == JsonToken.BEGIN_OBJECT)
    return value(0) as JSONObject
}

internal fun JsonWriter.writeBackupValue(value: Any) {
    when {
        value === JSONObject.NULL -> nullValue()
        value is JSONObject -> {
            beginObject()
            for (key in value.keys()) name(key).writeBackupValue(value.get(key))
            endObject()
        }
        value is JSONArray -> {
            beginArray()
            for (i in 0 until value.length()) writeBackupValue(value.get(i))
            endArray()
        }
        value is Boolean -> value(value)
        value is Number -> value(value)
        value is String -> value(value)
        else -> error("Unsupported settings value")
    }
}
