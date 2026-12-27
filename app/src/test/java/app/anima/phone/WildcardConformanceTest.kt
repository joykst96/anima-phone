package app.anima.phone

import app.anima.phone.wildcard.Bundle
import app.anima.phone.wildcard.Choice
import app.anima.phone.wildcard.ExpandError
import app.anima.phone.wildcard.Expander
import app.anima.phone.wildcard.Literal
import app.anima.phone.wildcard.Node
import app.anima.phone.wildcard.Ref
import app.anima.phone.wildcard.SplitMix64
import app.anima.phone.wildcard.Template
import app.anima.phone.wildcard.base62
import app.anima.phone.wildcard.canonicalize
import app.anima.phone.wildcard.cleanup
import app.anima.phone.wildcard.contentHash
import app.anima.phone.wildcard.derive
import app.anima.phone.wildcard.escape
import app.anima.phone.wildcard.fnv1a64
import app.anima.phone.wildcard.mix64
import app.anima.phone.wildcard.parse
import app.anima.phone.wildcard.sample
import app.anima.phone.wildcard.stripCommentLines
import app.anima.phone.wildcard.tidy
import java.io.File
import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 와카아카의 웹과 ComfyUI 노드가 통과하는 것과 같은 세트. 자료의 출처는 test/resources/wildcard/SOURCE.md */
@RunWith(RobolectricTestRunner::class) // 기기에서 쓰는 org.json 그대로 돌린다
class WildcardConformanceTest {
    private val dir = File("src/test/resources/wildcard")
    private fun load(name: String) = JSONObject(File(dir, name).readText())
    private fun JSONObject.each(key: String, run: (JSONObject) -> Unit): Int = getJSONArray(key).run {
        for (i in 0 until length()) run(getJSONObject(i))
        length()
    }
    private fun JSONArray.strings() = List(length()) { getString(it) }
    private fun hex(v: ULong) = v.toString(16).padStart(16, '0')
    /** 2^64는 0으로 적는다 */
    private fun n(s: String) = BigInteger(s).toLong().toULong()

    private fun tree(nodes: List<Node>): JSONArray = JSONArray(nodes.map {
        when (it) {
            is Literal -> it.text
            is Ref -> if (it.id != null) JSONObject().put("ref", "w").put("id", it.id) else JSONObject().put("ref", "name").put("name", it.name)
            is Choice -> JSONObject().put("choice", JSONArray(it.alts.map(::tree))).apply { if (it.weighted) put("w", JSONArray(it.weights)) }
        }
    })

    @Test fun `문법`() {
        val count = load("syntax.json").each("cases") { c ->
            val text = c.getString("text")
            val got = try {
                val nodes = parse(text, names = c.optString("mode") == "edit")
                if (text.startsWith("#")) JSONObject().put("comment", true) else JSONObject().put("ast", tree(nodes))
            } catch (e: ExpandError) {
                JSONObject().put("error", e.code)
            }
            val want = c.getJSONObject("expect")
            if (want.has("ok")) assertTrue(c.getString("name"), got.has("ast")) else assertEquals(c.getString("name"), canonicalize(want), canonicalize(got))
        }
        assertEquals(107, count)
    }

    @Test fun `난수와 뽑기`() {
        val p = load("primitives.json")
        var count = 0
        count += p.each("fnv1a64") { assertEquals(it.getString("out"), hex(fnv1a64(it.getString("in").toByteArray()))) }
        count += p.each("mix64") { assertEquals(it.getString("out"), hex(mix64(it.getString("in").toULong(16)))) }
        count += p.each("splitmix64") { c -> SplitMix64(n(c.getString("seed"))).let { r -> assertEquals(c.getJSONArray("out").strings(), List(8) { hex(r.next()) }) } }
        count += p.each("derive") { assertEquals(it.getString("out"), hex(derive(n(it.getString("seed")), it.getString("label")))) }
        count += p.each("H") { assertEquals(it.getString("out"), hex(it.getJSONArray("labels").strings().fold(n(it.getString("seed")), ::derive))) }
        count += p.each("bounded") { c ->
            val rng = SplitMix64(n(c.getString("seed")))
            assertEquals(c.getJSONArray("out").strings(), c.getJSONArray("n").strings().map { rng.bounded(n(it)).toString() })
        }
        count += p.each("sample") { c ->
            val weights = c.getJSONArray("weights").run { List(length()) { getLong(it) } }
            assertEquals(c.getJSONArray("out").run { List(length()) { getInt(it) } }, sample(SplitMix64(n(c.getString("seed"))), weights, c.getInt("k")))
        }
        count += p.each("cleanup") { assertEquals(it.getString("out"), cleanup(it.getString("in"))) }
        assertEquals(56, count)
    }

    private fun run(c: JSONObject, seed: String): String = try {
        if (BigInteger(seed).let { it.signum() < 0 || it.bitLength() > 64 }) throw ExpandError("E_SEED") // 앱에서는 ULong이라 생길 수 없다
        val limits = c.optJSONObject("limits") ?: JSONObject()
        Expander(c.opt("bundle"), limits.optInt("maxDepth", 16), limits.optInt("maxExpansions", 10_000)).expand(n(seed))
    } catch (e: ExpandError) {
        "error ${e.code}"
    }

    @Test fun `전개`() {
        var runs = 0
        val files = File(dir, "expand").listFiles()!!.sorted()
        for (f in files) {
            val c = JSONObject(f.readText())
            runs += c.each("runs") { r ->
                assertEquals("${f.name} ${r.getString("seed")}", if (r.has("error")) "error ${r.getString("error")}" else r.getString("text"), run(c, r.getString("seed")))
            }
        }
        assertTrue("$runs", files.size >= 40 && runs >= 272)
    }

    @Test fun `해시`() {
        val h = load("hash.json")
        fun value(c: JSONObject) = JSONTokener(c.getString("input")).nextValue()
        var count = h.each("base62") { assertEquals(it.getString("out"), base62(it.getString("in").chunked(2).map { x -> x.toInt(16).toByte() }.toByteArray())) }
        count += h.each("jcs") { assertEquals(it.getString("name"), it.getString("out"), canonicalize(value(it))) }
        count += h.each("hash") {
            assertEquals(it.getString("name"), it.getString("jcs"), canonicalize(value(it)))
            assertEquals(it.getString("name"), it.getString("out"), contentHash(value(it)))
        }
        assertEquals(19, count)
    }

    private val bundles by lazy {
        val all = load("bundles.json")
        all.keys().asSequence().associateWith { Bundle.read(all.getString(it), it) }
    }

    @Test fun `여러 줄 칸은 ComfyUI 노드와 같다`() {
        val all = load("text.json")
        val names = all.getJSONObject("names").run { keys().asSequence().associateWith { getString(it) } }
        all.each("strip") { assertEquals(it.getString("out"), stripCommentLines(it.getString("in"))) }
        val count = all.each("cases") { c ->
            val t = Template(c.getString("text"))
            val used = t.refs.map { it.id ?: names.getValue(it.name!!) }.distinct()
            val got = t.expand(c.getLong("seed"), names, used.map { bundles.getValue(it) })
            assertEquals(c.getString("text"), c.getString("out").trim(), got)
        }
        assertTrue("$count", count > 150)
    }

    @Test fun `손댄 묶음은 받지 않는다`() {
        val (id, text) = load("bundles.json").let { all -> all.keys().next().let { it to all.getString(it) } }
        Bundle.read(text, id)
        assertThrows(JSONException::class.java) { Bundle.read(text, "AAAAAAAAAAAA") }
        assertThrows(JSONException::class.java) { Bundle.read(text.replaceFirst("\"text\":\"", "\"text\":\"x"), id) }
        assertThrows(JSONException::class.java) { Bundle.read("[]", id) }
    }

    @Test fun `문법이 없는 글은 적은 그대로다`() {
        for (s in listOf("", "a ,b,,  c,", "1girl, (long hair:1.2), sensei \\(blue archive\\)\n\n $5, a|b, c # d")) {
            assertEquals(s.trim(), Template(s).expand(1))
        }
        assertEquals("{a} $\\", Template("\\{a\\} \\$\\").expand(1))
        assertNull(Template.problem("{a|{b|c}} \${이름}"))
        assertTrue(Template.problem("{a|b")!!.shown.contains("닫히지 않은"))
    }

    @Test fun `escape한 글은 어느 자리에서든 글자 그대로 나온다`() {
        val pieces = listOf("\\", "{", "}", "$", "|", "#", "a", ",", "\n", " ", "(", "😀")
        val random = java.util.Random(7)
        repeat(20_000) {
            val s = List(random.nextInt(9)) { pieces[random.nextInt(pieces.size)] }.joinToString("")
            assertEquals(s, s.trim(), Template(escape(s)).expand(1))
        }
        for (s in listOf("a|b", "\\|", "{\\", "\\(a\\)", "a\\")) {
            assertEquals(tidy(s), Template("{" + escape(s, inChoice = true, lineStart = false) + "|" + escape(s, inChoice = true, lineStart = false) + "}").expand(1))
        }
    }
}
