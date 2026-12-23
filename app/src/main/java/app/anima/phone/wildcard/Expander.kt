package app.anima.phone.wildcard

import org.json.JSONArray
import org.json.JSONObject

// 와카아카 SPEC 3~6절. 모든 난수 연산은 부호 없는 64비트이고 넘치면 버린다(ULong이 그렇다).

fun mix64(value: ULong): ULong {
    var z = value
    z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9uL
    z = (z xor (z shr 27)) * 0x94D049BB133111EBuL
    return z xor (z shr 31)
}

fun fnv1a64(bytes: ByteArray): ULong = bytes.fold(0xCBF29CE484222325uL) { h, b -> (h xor (b.toULong() and 0xFFuL)) * 0x100000001B3uL }

/** 하위 seed */
fun derive(seed: ULong, label: String): ULong = mix64(seed xor mix64(fnv1a64(label.toByteArray())))

class SplitMix64(private var state: ULong) {
    fun next(): ULong {
        state += 0x9E3779B97F4A7C15uL
        return mix64(state)
    }

    /** 0 이상 [n] 미만. [n]이 0이면 2^64로 본다 */
    fun bounded(n: ULong): ULong {
        if (n == 0uL) return next()
        val threshold = (0uL - n) % n
        while (true) {
            val x = next()
            if (x >= threshold) return x % n
        }
    }
}

/** 6.4절 가중치 비복원 추출. 뽑힌 순서대로 자리 번호를 돌려준다. */
fun sample(rng: SplitMix64, weights: List<Long>, k: Int, check: () -> Unit = {}): List<Int> {
    val rest = weights.indices.toMutableList()
    var total = weights.sum()
    return List(minOf(k, weights.size)) {
        check()
        var r = rng.bounded(total.toULong()).toLong()
        val at = rest.indexOfFirst { i -> (r < weights[i]).also { hit -> if (!hit) r -= weights[i] } }
        rest.removeAt(at).also { total -= weights[it] }
    }
}

/** 묶음 하나. 만들 때 닿는 문서를 모두 검사하므로(4.1절) 오류가 seed에 따라 나왔다 안 나왔다 하지 않는다. */
class Expander(bundle: Any?, private val maxDepth: Int = 16, private val maxExpansions: Int = 10_000, private val check: () -> Unit = {}) {
    private class Item(val id: String, val weight: Long, val spread: Boolean, val target: String?, val nodes: List<Node>)
    private class Doc(val min: Int, val max: Int, val sep: String, val items: List<Item>)
    private class Entry(val path: List<String>, val item: Item)
    private class Pool(val entries: List<Entry>, val spreads: Int) { val weights = entries.map { it.item.weight } }

    private val root: String
    private val lock: JSONObject
    private val raw: JSONObject
    private val docs = HashMap<String, Doc>()
    private val pools = HashMap<String, Pool>()
    private var budget = 0

    init {
        if (bundle !is JSONObject || integer(bundle.opt("format")) != 1L) throw ExpandError("E_FORMAT")
        root = bundle.opt("root") as? String ?: throw ExpandError("E_FORMAT")
        lock = bundle.opt("lock") as? JSONObject ?: throw ExpandError("E_FORMAT")
        raw = bundle.opt("docs") as? JSONObject ?: throw ExpandError("E_FORMAT")
        if (!raw.has(root)) throw ExpandError("E_UNRESOLVED")
        inspect()
    }

    private fun target(id: String): String = (lock.opt(id) as? String)?.takeIf(raw::has) ?: throw ExpandError("E_UNRESOLVED", id)
    private fun wildcardOf(hash: String) = lock.keys().asSequence().find { lock.opt(it) == hash }

    /** 닿는 문서의 형식, 문법, 참조, 순환, 깊이. 문서가 깊게 이어져도 스택이 넘치지 않게 재귀하지 않는다. */
    private fun inspect() {
        class Visit(val hash: String, val edges: List<String>) { var next = 0; var height = 0 }
        fun visit(hash: String): Visit {
            check()
            val doc = try {
                readDoc(raw.opt(hash))
            } catch (e: ExpandError) {
                throw ExpandError(e.code, wildcardOf(hash))
            }
            docs[hash] = doc
            return Visit(hash, doc.items.flatMap { if (it.target != null) listOf(it.target) else refsIn(it.nodes).map { r -> r.id!! } }.distinct().map(::target))
        }
        val heights = HashMap<String, Int>()
        val path = ArrayDeque(listOf(visit(root)))
        val open = hashSetOf(root)
        while (path.isNotEmpty()) {
            val now = path.last()
            if (now.next == now.edges.size) {
                heights[now.hash] = now.height
                open -= now.hash
                path.removeLast()
                continue
            }
            val to = now.edges[now.next]
            val height = heights[to]
            when {
                height != null -> { now.height = maxOf(now.height, height + 1); now.next++ }
                to in open -> throw ExpandError("E_CYCLE", wildcardOf(to))
                else -> { path += visit(to); open += to }
            }
        }
        if (heights.getValue(root) > maxDepth) throw ExpandError("E_DEPTH")
    }

    /** spread를 펼치고 key 순으로 세운 후보. seed와 무관하다. */
    private fun pool(hash: String): Pool = pools.getOrPut(hash) {
        val entries = mutableListOf<Entry>()
        var spreads = 0
        val todo = ArrayDeque(listOf(hash to emptyList<String>()))
        while (todo.isNotEmpty()) {
            check()
            val (from, prefix) = todo.removeFirst()
            for (item in docs.getValue(from).items) {
                if (item.spread) {
                    if (++spreads > maxExpansions) throw ExpandError("E_BUDGET")
                    todo += target(item.target!!) to prefix + item.id
                } else if (item.weight > 0) entries += Entry(prefix + item.id, item)
            }
            // 명세에는 없는 상한. 폰의 메모리를 다 쓰기 전에 멈춘다(문서 하나는 5000개까지다)
            if (entries.size > MAX_ENTRIES) throw ExpandError("E_BUDGET")
        }
        Pool(entries.sortedWith { a, b -> comparePaths(a.path, b.path) }, spreads)
    }

    private fun comparePaths(a: List<String>, b: List<String>): Int {
        for (i in 0 until minOf(a.size, b.size)) a[i].compareTo(b[i]).let { if (it != 0) return it }
        return a.size - b.size
    }

    fun expand(seed: ULong): String {
        budget = maxExpansions
        return cleanup(doc(root, seed))
    }

    private fun spend(n: Int) {
        check()
        budget -= n
        if (budget < 0) throw ExpandError("E_BUDGET")
    }

    private fun doc(hash: String, context: ULong): String {
        spend(1)
        val doc = docs.getValue(hash)
        val pool = pool(hash)
        spend(pool.spreads)
        val rng = SplitMix64(derive(context, "select"))
        val k = doc.min + rng.bounded((doc.max - doc.min + 1).toULong()).toInt()
        return sample(rng, pool.weights, k, check).map { i ->
            val (path, item) = pool.entries[i].let { it.path to it.item }
            val here = path.fold(context) { c, id -> derive(c, "item:$id") }
            if (item.target != null) doc(target(item.target), derive(here, "pos:0")) else render(item.nodes, here)
        }.filter { it.isNotEmpty() }.joinToString(doc.sep)
    }

    private fun render(nodes: List<Node>, context: ULong): String = buildString {
        val open = ArrayDeque(listOf(nodes.iterator()))
        while (open.isNotEmpty()) {
            if (!open.last().hasNext()) {
                open.removeLast()
                continue
            }
            when (val node = open.last().next()) {
                is Literal -> append(node.text)
                is Ref -> append(doc(target(node.id!!), derive(context, "pos:${node.number}")))
                is Choice -> open += node.alts[sample(SplitMix64(derive(context, "pos:${node.number}")), node.weights, 1).single()].iterator()
            }
        }
    }

    private companion object {
        const val MAX_ITEMS = 5000L
        const val MAX_ENTRIES = 1_000_000
        val ITEM_ID = Regex("[0-9A-Za-z]{1,16}")

        fun bad(): Nothing = throw ExpandError("E_DOC")
        fun int(v: Any?, range: LongRange): Long = integer(v)?.takeIf { it in range } ?: bad()

        /** 3.1절 */
        fun readDoc(raw: Any?): Doc {
            if (raw !is JSONObject) bad()
            int(raw.opt("schema"), 1L..1L)
            val select = if (raw.has("select")) raw.opt("select") as? JSONObject ?: bad() else JSONObject()
            val count = if (select.has("count")) select.opt("count") as? JSONArray ?: bad() else JSONArray(listOf(1, 1))
            if (count.length() != 2) bad()
            val (min, max) = List(2) { int(count.opt(it), 0..MAX_ITEMS).toInt() }
            if (min > max) bad()
            val sep = if (select.has("sep")) select.opt("sep") as? String ?: bad() else ", "
            val items = raw.opt("items") as? JSONArray ?: bad()
            if (items.length() > MAX_ITEMS) bad()
            val seen = HashSet<String>()
            return Doc(min, max, sep, List(items.length()) { readItem(items.opt(it), seen) }.filterNotNull())
        }

        /** 주석 항목은 형식만 보고 없는 것으로 친다(null). */
        fun readItem(o: Any?, seen: HashSet<String>): Item? {
            if (o !is JSONObject) bad()
            val id = o.opt("id") as? String ?: bad()
            if (!ITEM_ID.matches(id) || !seen.add(id) || o.has("text") == o.has("ref")) bad()
            val spread = if (o.has("spread")) o.opt("spread") as? Boolean ?: bad() else false
            if (o.has("spread") && o.has("text") || spread && o.has("w")) bad()
            val weight = if (o.has("w")) int(o.opt("w"), 0..MAX_WEIGHT) else 1
            if (o.has("ref")) {
                val ref = o.opt("ref") as? JSONObject ?: bad()
                val target = ref.opt("wildcard") as? String ?: bad()
                if (ref.length() != 1 || !ID12.matches(target)) bad()
                return Item(id, weight, spread, target, emptyList())
            }
            val text = o.opt("text") as? String ?: bad()
            return if (text.startsWith("#")) null else Item(id, weight, false, null, parse(text))
        }
    }
}

/** 정수(3.0처럼 소수부가 0인 수 포함)가 아니면 null */
internal fun integer(v: Any?): Long? = when (v) {
    is Int -> v.toLong()
    is Long -> v
    is Double -> v.toLong().takeIf { it.toDouble() == v }
    else -> null
}
