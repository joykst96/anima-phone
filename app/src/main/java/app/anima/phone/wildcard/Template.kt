package app.anima.phone.wildcard

import org.json.JSONArray
import org.json.JSONObject

/** 사용자가 적은 프롬프트. 줄 주석을 지우고 `${이름}`까지 읽어 둔 것 */
class Template(text: String) {
    private val source = stripCommentLines(text)
    private val nodes = parse(source, names = true)
    val refs = refsIn(nodes)

    /** 펼칠 것이 없는 글은 다듬지도 않고 적은 그대로 쓴다. 와일드카드가 없던 때와 같은 그림이 나와야 한다. */
    private val plain = nodes.all { it is Literal }

    /** 이름을 [ids]로 바꿔 펼친다. [bundles]의 뒤에 있는 것이 이긴다. */
    fun expand(seed: Long, ids: Map<String, String> = emptyMap(), bundles: List<Bundle> = emptyList(), check: () -> Unit = {}): String {
        if (plain) return nodes.joinToString("") { (it as Literal).text }.trim()
        val stored = StringBuilder(source)
        refs.sortedByDescending { it.start }.forEach { stored.replace(it.start, it.end, "\${w:${it.id ?: ids.getValue(it.name!!)}}") }
        val lock = JSONObject()
        val docs = JSONObject()
        for (b in bundles) {
            b.lock.forEach { (id, hash) -> lock.put(id, hash) }
            b.docs.forEach { (hash, doc) -> docs.put(hash, doc) }
        }
        // 항목 id "t"는 난수 경로에 들어간다. 바꾸면 ComfyUI 노드와 결과가 달라진다
        docs.put(ROOT, JSONObject().put("schema", 1).put("items", JSONArray().put(JSONObject().put("id", "t").put("text", stored.toString()))))
        val bundle = JSONObject().put("format", 1).put("root", ROOT).put("lock", lock).put("docs", docs)
        return tidy(Expander(bundle, maxDepth = 17, check = check).expand(seed.toULong())).trim() // 이 글이 깊이를 1 더한다
    }

    companion object {
        private const val ROOT = "root" // 해시는 늘 12자라 겹치지 않는다

        /** 잘못 적은 곳이 있으면 고칠 수 있게 알려 줄 글, 없으면 null */
        fun problem(text: String): String? = try {
            Template(text)
            null
        } catch (e: ExpandError) {
            explain(e)
        }

        fun explain(e: ExpandError) = when (e.code) {
            "E_UNCLOSED_CHOICE" -> "닫히지 않은 {가 있습니다. 글자로 쓰려면 \\{로 적으세요"
            "E_UNMATCHED_CLOSE" -> "짝이 없는 }가 있습니다. 글자로 쓰려면 \\}로 적으세요"
            "E_UNCLOSED_REF" -> "닫히지 않은 \${가 있습니다"
            "E_REF_EMPTY" -> "이름이 빈 \${}가 있습니다"
            "E_REF_INVALID", "E_REF_RESERVED" -> "\${} 안에 쓸 수 없는 글자가 있습니다"
            "E_NESTING" -> "{가 너무 깊게 겹쳤습니다"
            "E_CHOICE_WEIGHT" -> "{3*a|b}의 숫자는 0~1000000의 정수여야 하고 모두 0이면 안 됩니다"
            "E_DEPTH", "E_BUDGET" -> "와일드카드가 너무 커서 펼칠 수 없습니다"
            else -> "와일드카드에 문제가 있어 펼칠 수 없습니다 (${e.message})"
        }
    }
}
