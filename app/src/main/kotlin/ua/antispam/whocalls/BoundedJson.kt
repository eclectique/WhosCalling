package ua.antispam.whocalls

import org.json.JSONException
import org.json.JSONObject

/** Android's recursive JSON parser needs a depth limit as well as an input-size limit. */
internal object BoundedJson {
    fun objectOrNull(text: String, maxBytes: Int): JSONObject? {
        if (text.length > maxBytes || text.toByteArray(Charsets.UTF_8).size > maxBytes) return null
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var lineComment = false
        var blockComment = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val next = text.getOrNull(i + 1)
            when {
                lineComment -> if (c == '\n' || c == '\r') lineComment = false
                blockComment -> if (c == '*' && next == '/') { blockComment = false; i++ }
                quote != null -> when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == quote -> quote = null
                }
                c == '"' || c == '\'' -> quote = c
                c == '#' -> lineComment = true
                c == '/' && next == '/' -> { lineComment = true; i++ }
                c == '/' && next == '*' -> { blockComment = true; i++ }
                c == '{' || c == '[' -> if (++depth > 32) return null
                c == '}' || c == ']' -> if (--depth < 0) return null
            }
            i++
        }
        if (depth != 0 || quote != null || blockComment) return null
        return try { JSONObject(text) } catch (_: JSONException) { null }
    }
}
