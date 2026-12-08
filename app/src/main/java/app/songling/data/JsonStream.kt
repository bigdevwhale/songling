package app.songling.data

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads JSON a piece at a time (#78): a history of a few hundred thousand listens is tens of megabytes, too much to
 * hold whole as one string and one tree. Each small object still comes out as a JSONObject, so the code that picks
 * fields stays the same.
 */
internal object JsonStream {
    fun value(r: JsonReader): Any = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> obj(r)
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a -> r.beginArray(); while (r.hasNext()) a.put(value(r)); r.endArray() }
        JsonToken.STRING -> r.nextString()
        JsonToken.NUMBER -> r.nextString().let { s -> s.toLongOrNull() ?: s.toDoubleOrNull() ?: s }
        JsonToken.BOOLEAN -> r.nextBoolean()
        else -> { r.skipValue(); JSONObject.NULL }
    }

    fun obj(r: JsonReader): JSONObject {
        val o = JSONObject()
        r.beginObject()
        while (r.hasNext()) o.put(r.nextName(), value(r))
        r.endObject()
        return o
    }

    /** Each object of the array at the reader, one by one; anything else in it is skipped. */
    inline fun each(r: JsonReader, f: (JSONObject) -> Unit) {
        r.beginArray()
        while (r.hasNext()) if (r.peek() == JsonToken.BEGIN_OBJECT) f(obj(r)) else r.skipValue()
        r.endArray()
    }
}
