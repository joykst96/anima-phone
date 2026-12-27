package app.anima.phone.data

import android.content.res.AssetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 고지할 것 하나. 해당 없는 글은 "" */
data class Credit(
    val name: String,
    val by: String,
    val license: String,
    /** 우리가 바꾼 점 */
    val change: String,
    /** 무엇을 빌렸는지(감사 항목) */
    val text: String,
    val url: String,
    /** 전문 파일들 */
    val files: List<String>,
)

data class Licenses(
    val summary: String,
    val credit: String,
    val noticeTitle: String,
    /** 접지 않고 보여야 하는 고지 전문(CircleStone 라이선스 3조 b) */
    val notice: String,
    val models: List<Credit>,
    val software: List<Credit>,
    val thanks: List<Credit>,
    /** 파일 이름 → 화면 제목 */
    val titles: Map<String, String>,
)

/** assets/licenses의 고지 자료. legal/build.py가 만든 것이라 여기서는 읽기만 한다. */
class LicenseStore(private val assets: AssetManager) {
    /** [language] = R.string.language. 전문은 어느 언어에서나 원문 그대로다. */
    suspend fun load(language: String): Licenses = withContext(Dispatchers.IO) {
        val o = JSONObject(read(if (language == "ko") "index.json" else "index.$language.json"))
        val titles = o.getJSONObject("titles")
        val notice = o.getString("notice")
        Licenses(
            o.getString("summary"), o.getString("credit"), titles.getString(notice), unwrap(read(notice).trimEnd().lines()),
            credits(o.getJSONArray("models")), credits(o.getJSONArray("software")), credits(o.getJSONArray("thanks")),
            titles.keys().asSequence().associateWith(titles::getString),
        )
    }

    /** 긴 글도 보이는 만큼만 그릴 수 있게 빈 줄에서 나눈다. */
    suspend fun paragraphs(file: String): List<String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val block = mutableListOf<String>()
        fun flush() {
            if (block.isNotEmpty()) out += unwrap(block)
            block.clear()
        }
        for (line in read(file).lineSequence()) {
            if (line.isBlank() || block.size == MAX_LINES) flush()
            if (line.isNotBlank()) block += line
        }
        flush()
        out
    }

    /**
     * 원문은 80~110자에서 줄을 끊어 두어 폰에서는 낱말 하나짜리 줄이 자꾸 생긴다. 분명히 이어지는 줄만 붙인다.
     * 낱말은 바꾸지 않고, 대문자로 시작하는 줄(저작권 표시 목록 등)은 따로 둔다.
     */
    private fun unwrap(lines: List<String>) = buildString {
        lines.forEachIndexed { i, line ->
            val goesOn = i > 0 && lines[i - 1].length >= WRAPPED && line.trimStart().firstOrNull()?.isLowerCase() == true
            if (i > 0) append(if (goesOn) ' ' else '\n')
            append(if (goesOn) line.trimStart() else line)
        }
    }

    private fun read(file: String) = assets.open("licenses/$file").bufferedReader().use { it.readText() }

    private fun credits(a: JSONArray) = List(a.length()) { i ->
        val o = a.getJSONObject(i)
        val files = o.optJSONArray("files") ?: JSONArray()
        Credit(
            o.getString("name"), o.getString("by"), o.optString("license"), o.optString("change"), o.optString("text"),
            o.getString("url"), List(files.length(), files::getString),
        )
    }

    private companion object {
        const val MAX_LINES = 40
        const val WRAPPED = 60
    }
}
