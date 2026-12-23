package app.anima.phone.wildcard

import java.math.BigInteger
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** RFC 8785 (SPEC 7.1절). 문서의 수는 모두 정수라 정수가 아니면 거부한다. */
fun canonicalize(v: Any?): String = buildString { write(v) }

private fun StringBuilder.write(v: Any?) {
    when (v) {
        is String -> quote(v)
        is Boolean -> append(v)
        JSONObject.NULL -> append("null")
        is JSONArray -> {
            append('[')
            for (i in 0 until v.length()) { if (i > 0) append(','); write(v.opt(i)) }
            append(']')
        }
        is JSONObject -> {
            append('{')
            v.keys().asSequence().sorted().forEachIndexed { i, k -> if (i > 0) append(','); quote(k); append(':'); write(v.opt(k)) } // String은 UTF-16 순으로 비교된다
            append('}')
        }
        else -> append(integer(v) ?: throw JSONException("정수가 아닌 수: $v"))
    }
}

private fun StringBuilder.quote(s: String) {
    append('"')
    for (c in s) when (c) {
        '"' -> append("\\\"")
        '\\' -> append("\\\\")
        '\b' -> append("\\b")
        '\t' -> append("\\t")
        '\n' -> append("\\n")
        '\u000C' -> append("\\f")
        '\r' -> append("\\r")
        else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
    }
    append('"')
}

private const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

fun base62(digest: ByteArray): String {
    var n = BigInteger(1, digest)
    val base = BigInteger.valueOf(62)
    return buildString {
        while (n.signum() > 0) n.divideAndRemainder(base).let { (q, r) -> n = q; append(DIGITS[r.toInt()]) }
    }.reversed().padStart(43, '0')
}

fun contentHash(doc: Any?): String = base62(MessageDigest.getInstance("SHA-256").digest(canonicalize(doc).toByteArray())).take(12)

/** 와일드카드 하나와 그것이 부르는 것들. 문서마다 해시를 다시 계산해 확인한 것만 만든다. */
class Bundle private constructor(val lock: Map<String, String>, val docs: Map<String, Any>) {
    companion object {
        /** [id]의 묶음이 아니거나 내용이 해시와 다르면 [JSONException] */
        fun read(json: String, id: String): Bundle {
            val o = JSONObject(json)
            if (integer(o.opt("format")) != 1L) throw JSONException("모르는 묶음 형식")
            val docs = o.getJSONObject("docs").run { keys().asSequence().associateWith { get(it) } }
            val lock = o.getJSONObject("lock").run { keys().asSequence().associateWith { get(it) as? String ?: throw JSONException("lock이 틀림") } }
            if (lock.any { (k, h) -> !ID12.matches(k) || h !in docs } || lock[id] == null || lock[id] != o.opt("root")) throw JSONException("다른 와일드카드의 묶음")
            docs.forEach { (h, doc) -> if (contentHash(doc) != h) throw JSONException("내용이 해시와 다름: $h") }
            return Bundle(lock, docs)
        }
    }
}
