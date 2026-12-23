package app.anima.phone.wildcard

// 와카아카(https://github.com/joykst96/wakaaka) docs/SPEC.md 2절의 문법. 코드(E_…)와 규칙 번호는 그 문서의 것이다.
// 같은 글과 시드면 웹, ComfyUI 노드, 이 앱이 글자까지 같은 결과를 내야 한다. 고칠 때는 WildcardConformanceTest를 먼저 돌린다.

/** 전개할 수 없는 이유. [at]은 문법 오류의 자리(모르면 -1) */
class ExpandError(val code: String, val wildcard: String? = null, val at: Int = -1) : Exception(code + (wildcard?.let { " ($it)" } ?: ""))

sealed interface Node
class Literal(val text: String) : Node

/** [id]와 [name] 중 하나만 있다. [start]~[end]는 원문의 자리 */
class Ref(val id: String?, val name: String?, val number: Int, val start: Int, val end: Int) : Node

class Choice(val number: Int) : Node {
    val alts = mutableListOf(mutableListOf<Node>())
    val weights = mutableListOf(1L)
    var weighted = false
}

private const val MAX_NESTING = 64
const val MAX_WEIGHT = 1_000_000L
val ID12 = Regex("[0-9A-Za-z]{12}")

/** 명세의 "공백" 네 글자. trim()이 지우는 글자와 다르다 */
fun blank(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r'

/** 텍스트 → 노드 목록. 참조와 선택지에는 만나는 순서로 번호를 매긴다(난수 경로에 쓴다). [names]면 `${이름}`도 받는다. 주석이면 빈 목록 */
fun parse(text: String, names: Boolean = false): List<Node> {
    if (text.startsWith("#")) return emptyList()
    val root = mutableListOf<Node>()
    var now = root
    val open = ArrayDeque<Triple<Choice, MutableList<Node>, Int>>()
    val letters = StringBuilder()
    var count = 0
    var i = 0
    if (text.startsWith("\\#")) {
        letters.append('#')
        i = 2
    }
    fun flush() {
        if (letters.isNotEmpty()) now += Literal(letters.toString())
        letters.clear()
    }
    var altStart = false
    while (i < text.length) {
        if (altStart) { // 규칙 0: 보기 맨 앞의 "3*"
            altStart = false
            val star = weightEnd(text, i)
            if (star > 0) {
                val digits = text.substring(i, star - 1)
                val value = digits.trimStart('0').ifEmpty { "0" }.takeIf { it.length <= 7 }?.toLongOrNull()
                if (value == null || value > MAX_WEIGHT) throw ExpandError("E_CHOICE_WEIGHT", at = i)
                open.last().first.run { weights[weights.lastIndex] = value; weighted = true }
                i = star
                continue
            }
        }
        val c = text[i]
        val next = text.getOrNull(i + 1)
        when {
            c == '\\' && next != null && (next in "{}$\\" || next == '|' && open.isNotEmpty()) -> {
                letters.append(next)
                i += 2
            }
            c == '$' && next == '{' -> {
                val close = text.indexOf('}', i + 2)
                if (close < 0) throw ExpandError("E_UNCLOSED_REF", at = i)
                flush()
                now += readRef(text.substring(i + 2, close), names, count++, i, close + 1)
                i = close + 1
            }
            c == '{' -> {
                if (open.size >= MAX_NESTING) throw ExpandError("E_NESTING", at = i)
                flush()
                val choice = Choice(count++)
                now += choice
                open.addLast(Triple(choice, now, i))
                now = choice.alts[0]
                altStart = true
                i++
            }
            c == '|' && open.isNotEmpty() -> {
                flush()
                open.last().first.run { alts += mutableListOf<Node>(); weights += 1L; now = alts.last() }
                altStart = true
                i++
            }
            c == '}' -> {
                val (choice, outer, from) = open.removeLastOrNull() ?: throw ExpandError("E_UNMATCHED_CLOSE", at = i)
                flush()
                now = outer
                if (choice.weights.all { it == 0L }) throw ExpandError("E_CHOICE_WEIGHT", at = from)
                i++
            }
            else -> {
                letters.append(c)
                i++
            }
        }
    }
    open.lastOrNull()?.let { throw ExpandError("E_UNCLOSED_CHOICE", at = it.third) }
    flush()
    return root
}

/** [from]에서 보기 가중치 "숫자*"가 시작하면 그 다음 자리, 아니면 -1 */
private fun weightEnd(text: String, from: Int): Int {
    var i = from
    while (i < text.length && (text[i] in '0'..'9' || text[i] == '.')) i++
    return if (i > from && text.getOrNull(i) == '*') i + 1 else -1
}

/** 2.3절의 순서대로 */
private fun readRef(body: String, names: Boolean, number: Int, start: Int, end: Int): Ref {
    fun fail(code: String): Nothing = throw ExpandError(code, at = start)
    return when {
        body.all(::blank) -> fail("E_REF_EMPTY")
        '=' in body -> fail("E_REF_RESERVED")
        body.any { it in "{$\\|" } -> fail("E_REF_INVALID")
        body.startsWith("h:") -> fail("E_REF_RESERVED")
        body.startsWith("w:") && ID12.matches(body.substring(2)) -> Ref(body.substring(2), null, number, start, end)
        ':' in body -> fail("E_REF_INVALID")
        !names -> fail("E_REF_NAME")
        else -> Ref(null, body.trim(::blank), number, start, end)
    }
}

/** 뽑히지 않을 보기 안의 것까지, 원문 순서로 */
fun refsIn(nodes: List<Node>): List<Ref> = nodes.flatMap {
    when (it) {
        is Literal -> emptyList()
        is Ref -> listOf(it)
        is Choice -> it.alts.flatMap(::refsIn)
    }
}

/** 4.4절: 빈 조각과 앞뒤 공백을 지운다. */
fun cleanup(s: String) = s.split(",").filterNot { it.all(::blank) }.joinToString(",").trim(::blank)

// 여기부터는 여러 줄 칸의 규칙이다(ComfyUI 노드 Wakaaka Text와 같다).

/** 첫 글자가 #인 줄을 지운다. 남은 줄 맨 앞의 \#은 글자 #이다(첫 줄의 것은 [parse]가 바꾼다). */
fun stripCommentLines(text: String): String {
    val kept = mutableListOf<String>()
    for (line in text.split("\n")) {
        if (!line.startsWith("#")) kept += if (kept.isNotEmpty() && line.startsWith("\\#")) line.drop(1) else line
    }
    return kept.joinToString("\n")
}

private val SPACES = Regex("[ \t]+")
private val COMMA_WITHOUT_SPACE = Regex(""",(?![ ,]|\z)""")

/** 펼친 결과의 띄어쓰기를 줄마다 다듬는다: `a ,b  c` → `a, b c` */
fun tidy(s: String) = s.split("\n").joinToString("\n") { line ->
    line.trimStart(' ', '\t').trimEnd(' ', '\t', '\r').replace(SPACES, " ").replace(" ,", ",").replace(COMMA_WITHOUT_SPACE, ", ")
}

/** [text]가 글자 그대로 나오게 적는다. [inChoice]는 선택지 안에 넣을 때, [lineStart]는 줄 맨 앞에 넣을 때 */
fun escape(text: String, inChoice: Boolean = false, lineStart: Boolean = true): String = text.split("\n").withIndex().joinToString("\n") { (n, line) ->
    buildString {
        if ((n > 0 || lineStart) && (line.startsWith("#") || line.startsWith("\\#"))) append('\\')
        line.forEachIndexed { i, c ->
            val next = line.getOrNull(i + 1)
            // 맨 끝의 \는 뒤에 무엇이 이어질지 모르므로 겹친다
            val special = c == '{' || c == '}' || c == '|' && inChoice || c == '\\' && (next == null || next in "{}$\\" || next == '|' && inChoice)
            if (special) append('\\')
            append(c)
        }
    }
}
