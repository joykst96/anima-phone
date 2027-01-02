package app.anima.phone.data

import android.content.res.AssetManager
import androidx.annotation.StringRes
import app.anima.phone.R
import app.anima.phone.wildcard.escape
import app.anima.phone.wildcard.escaped
import app.anima.phone.wildcard.lineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 자동완성 후보 하나. [keywords]는 한글 별명, [count]는 Danbooru에서 쓰인 수, [meaning]은 영어 뜻(영어 화면에서만, 없으면 빈 글) */
data class Tag(val name: String, val kind: Kind, val count: Int, val keywords: List<String>, val meaning: String = "") {
    enum class Kind(@param:StringRes val label: Int) {
        GENERAL(R.string.tag_general), ARTIST(R.string.tag_artist), WORK(R.string.tag_work), CHARACTER(R.string.tag_character), META(R.string.tag_meta)
    }

    /** 프롬프트에 넣을 글. Anima는 작가 앞에 @가 있어야 하고, 이름의 괄호는 가중치 문법과 헷갈리지 않게 \를 붙인다. */
    val text get() = (if (kind == Kind.ARTIST) "@" else "") + name.replace("(", "\\(").replace(")", "\\)")
}

/**
 * assets/tags.tsv(uni/tags.py가 만든다, 많이 쓰인 순)에서 찾는다. 검색은 폰 안에서만 한다.
 * 줄마다 객체를 만들면 그림 만들 메모리를 수십 MB 차지하므로, 파일 그대로(약 16MB) 두고 훑는다.
 * [meanings]는 assets/tags.en.txt(uni/tagsen.py가 만든다). 줄이 태그와 차례로 맞는다.
 */
class TagIndex(private val data: ByteArray, private val meanings: ByteArray? = null) {
    val english get() = meanings != null

    /** 뜻마다의 첫 자리. 찾을 때마다 처음부터 세지 않게 한다. */
    private val starts = meanings?.let { m ->
        IntArray(m.count { it == NEWLINE } + 1).also { at ->
            var row = 0
            for (i in m.indices) if (m[i] == NEWLINE) at[++row] = i + 1
        }
    }

    /**
     * 영어는 태그의 앞부분, 한글은 별명으로 찾는다. 똑같은 것, 앞부분이 맞는 것, 들어 있는 것 순이고 그 안에서는 많이 쓰인 순이다.
     * 똑같은 것 중 가장 많이 쓰인 것이 일반 태그면, 똑같은 다른 분류는 들어 있는 것으로 친다. 캐릭터의 별명에 "긴 머리" 같은 외모가 섞여 있다.
     * [kind]를 주면 그 분류만, 맨 앞이 @면 작가만 찾는다.
     */
    fun search(query: String, kind: Tag.Kind? = null, limit: Int = LIMIT, check: () -> Unit = {}): List<Tag> {
        val code = CODES[if (query.trimStart().startsWith("@")) Tag.Kind.ARTIST else kind]
        val q = query.trim().removePrefix("@").replace("\\", "").replace('_', ' ').lowercase().trim()
        val hangul = q.any { it in '가'..'힣' }
        if (q.isEmpty() || hangul && q.length < 2) return emptyList()
        val key = q.toByteArray()
        val same = ArrayList<Tag>()
        var general = false
        val first = ArrayList<Tag>()
        val second = ArrayList<Tag>()
        var from = 0
        var row = 0
        fun ArrayList<Tag>.put(from: Int, end: Int) {
            if (size < limit) add(read(from, end, row - 1))
        }
        while (from < data.size && same.size < limit) {
            if (row++ % 4096 == 0) check()
            val tab = next(TAB, from)
            val end = next(NEWLINE, tab)
            if (code == null || data[tab + 1] == code) {
                if (!hangul) {
                    if (startsWith(key, from, tab)) (if (tab - from == key.size) same else first).put(from, end)
                } else {
                    // 별명은 ", "로 나뉜다. 한 태그에서 가장 잘 맞는 별명을 친다
                    val words = next(TAB, next(TAB, tab + 1) + 1) + 1
                    var at = find(key, words, end)
                    var best = 0
                    while (at >= 0 && best < 3) {
                        val after = at + key.size
                        val head = at == words || data[at - 1] == SPACE && data[at - 2] == COMMA
                        best = maxOf(best, if (!head) 1 else if (after == end || data[after] == COMMA) 3 else 2)
                        at = find(key, after, end)
                    }
                    if (best == 3) {
                        val plain = data[tab + 1] == GENERAL_CODE
                        if (same.isEmpty()) general = plain else if (general && !plain) best = 1
                    }
                    if (best > 0) (if (best == 3) same else if (best == 2) first else second).put(from, end)
                }
            }
            from = end + 1
        }
        return (same + first + second).take(limit)
    }

    private fun next(byte: Byte, from: Int): Int {
        var i = from
        while (i < data.size && data[i] != byte) i++
        return i
    }

    private fun lower(b: Byte) = if (b in 65..90) (b + 32).toByte() else b

    private fun startsWith(key: ByteArray, from: Int, end: Int): Boolean {
        if (end - from < key.size) return false
        for (i in key.indices) if (lower(data[from + i]) != key[i]) return false
        return true
    }

    private fun find(key: ByteArray, from: Int, end: Int): Int = (from..end - key.size).firstOrNull { startsWith(key, it, end) } ?: -1

    private fun read(from: Int, end: Int, row: Int): Tag {
        val (name, kind, count, keywords) = String(data, from, end - from, Charsets.UTF_8).split('\t')
        return Tag(name, KINDS[kind] ?: Tag.Kind.GENERAL, count.toInt(), keywords.split(", ").filter { it.isNotEmpty() }, meaning(row))
    }

    private fun meaning(row: Int) =
        if (starts == null || row + 1 >= starts.size) "" else String(meanings!!, starts[row], starts[row + 1] - 1 - starts[row], Charsets.UTF_8)

    private companion object {
        const val LIMIT = 30
        const val TAB = '\t'.code.toByte()
        const val NEWLINE = '\n'.code.toByte()
        const val SPACE = ' '.code.toByte()
        const val COMMA = ','.code.toByte()
        const val GENERAL_CODE = '0'.code.toByte()
        val KINDS = mapOf("0" to Tag.Kind.GENERAL, "1" to Tag.Kind.ARTIST, "3" to Tag.Kind.WORK, "4" to Tag.Kind.CHARACTER, "5" to Tag.Kind.META)
        val CODES = KINDS.entries.associate { (code, kind) -> kind to code[0].code.toByte() }
    }
}

/** 처음 찾을 때 읽어 두고, 글을 다 쓰면 [release]로 놓는다. 뜻은 [english]일 때만 읽는다(약 14MB). */
class TagStore(private val assets: AssetManager, private val english: () -> Boolean) {
    private val lock = Mutex()
    private var index: TagIndex? = null

    /** 자료를 읽지 못하면 후보가 없는 것으로 한다. 글쓰기를 막지 않는다. */
    suspend fun search(query: String, kind: Tag.Kind? = null): List<Tag> = withContext(Dispatchers.Default) {
        try {
            val found = lock.withLock {
                val english = english()
                index?.takeIf { it.english == english } ?: TagIndex(read("tags.tsv"), if (english) read("tags.en.txt") else null).also { index = it }
            }
            found.search(query, kind) { ensureActive() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun read(name: String) = assets.open(name).use { it.readBytes() }

    suspend fun release() = lock.withLock { index = null }
}

/**
 * 프롬프트 [text]의 [caret] 자리에서 쓰고 있는 낱말. 쉼표와 줄바꿈으로 나누고, 가중치 문법 "(태그:1.2)"의 괄호와 숫자는 뺀다.
 * 선택지 "{3*가|나}" 안([inChoice])에서는 보기마다 나눈다.
 */
data class TagSlot(val start: Int, val end: Int, val query: String, val inChoice: Boolean = false) {
    companion object {
        private val HEAD = Regex("""^(?:\s|(?<!\\)\()*""")
        private val TAIL = Regex("""(?::[+-]?\d*\.?\d*)?(?:\s|(?<!\\)\))*$""")

        private val CHOICE_WEIGHT = Regex("""^[0-9.]+\*""")

        /** 커서가 낱말 밖(가중치 숫자, 메모 줄 등)에 있거나 쓴 것이 없으면 null */
        fun at(text: String, caret: Int): TagSlot? {
            if (text.startsWith("#", lineStart(text, caret))) return null
            val inChoice = (0 until caret).fold(0) { depth, i ->
                when { text[i] != '{' && text[i] != '}' || escaped(text, i) -> depth; text[i] == '{' -> depth + 1; else -> maxOf(0, depth - 1) }
            } > 0
            fun edge(i: Int) = text[i] == ',' || text[i] == '\n' || (text[i] == '{' || text[i] == '}' || inChoice && text[i] == '|') && !escaped(text, i)
            val from = (caret - 1 downTo 0).firstOrNull(::edge)?.plus(1) ?: 0
            val to = (caret until text.length).firstOrNull(::edge) ?: text.length
            val part = text.substring(from, to)
            val weight = if (inChoice && text[from - 1] != ',') CHOICE_WEIGHT.find(part)?.value?.length ?: 0 else 0
            val head = weight + HEAD.find(part.substring(weight))!!.value.length
            val word = part.substring(head)
            val tail = TAIL.find(word)!!.value.length
            val start = from + head
            val end = start + word.length - tail
            // "long " 처럼 뒤에 띄어쓰기만 더 쳤을 때는 아직 쓰는 중이다
            if (start == end || caret < start || caret > end && text.substring(end, caret).isNotBlank()) return null
            return TagSlot(start, end, text.substring(start, end), inChoice)
        }

        /** [slot]을 [tag]로 바꾼 글과 새 커서 자리. 뒤에 쉼표가 없으면 ", "를 붙이되, 가중치 괄호와 선택지 안에서는 붙이지 않는다. */
        fun put(text: String, slot: TagSlot, tag: Tag): Pair<String, Int> {
            val word = escape(tag.text, slot.inChoice, slot.start == lineStart(text, slot.start))
            if (slot.inChoice) return (text.substring(0, slot.start) + word).let { it + text.substring(slot.end) to it.length }
            val rest = text.substring(slot.end).trimStart(' ')
            val open = rest.startsWith(")") || rest.startsWith(":")
            val after = if (rest.startsWith(",") || open) rest else ", $rest"
            // 작가 이름을 @까지 친 경우 @도 낱말에 들어 있으므로 겹치지 않는다
            val head = text.substring(0, slot.start) + word
            val caret = head.length + if (open) 0 else minOf(2, after.length)
            return head + after to caret
        }
    }
}
