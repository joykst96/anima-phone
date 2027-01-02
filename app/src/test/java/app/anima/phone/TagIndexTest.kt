package app.anima.phone

import app.anima.phone.data.Tag
import app.anima.phone.data.TagIndex
import app.anima.phone.data.TagSlot
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagIndexTest {
    private val real by lazy { TagIndex(File("src/main/assets/tags.tsv").readBytes()) }
    private val english by lazy { TagIndex(File("src/main/assets/tags.tsv").readBytes(), File("src/main/assets/tags.en.txt").readBytes()) }
    private fun names(q: String, limit: Int = 30) = real.search(q, limit = limit).map { it.name }

    @Test fun `영어는 앞부분으로 찾고 밑줄과 대문자를 가리지 않는다`() {
        assertEquals("long hair", names("long h").first())
        assertEquals(names("long h"), names("Long_H"))
        assertTrue(names("school u").first() == "school uniform")
        assertEquals("cat", names("cat").first())
    }

    @Test fun `영어 뜻은 태그와 줄이 맞고 찾는 것은 그대로다`() {
        fun meaning(q: String) = english.search(q).first().run { name to meaning }
        assertEquals("1girl" to "One female character appears.", meaning("1girl"))
        assertEquals("long hair", meaning("긴 머리").first)
        assertTrue(meaning("긴 머리").second.startsWith("Hair long enough"))
        assertTrue(meaning("roronoa zoro").second.contains("One Piece"))
        assertEquals("이름을 되풀이할 뿐인 뜻은 없다", "blue hair" to "", meaning("blue hair"))
        for (q in listOf("long h", "고양이", "@wl", "cat", "zzz")) assertEquals(q, real.search(q), english.search(q).map { it.copy(meaning = "") })
        val lines = { name: String -> File("src/main/assets/$name").readBytes().count { it == 10.toByte() } }
        assertEquals("줄 수", lines("tags.tsv"), lines("tags.en.txt"))
        val last = File("src/main/assets/tags.tsv").readLines().last { it.isNotEmpty() }.substringBefore('\t')
        assertEquals(File("src/main/assets/tags.en.txt").readLines().last(), english.search(last).first { it.name == last }.meaning)
        assertEquals("뜻이 없으면 빈 글", "", real.search("1girl").first().meaning)
    }

    @Test fun `한글은 별명으로 찾고 앞부분이 맞는 것이 먼저다`() {
        assertTrue("long hair" in names("긴 머리", 3))
        assertEquals("cat", names("고양이").first())
        assertEquals("school uniform", names("교복").first())
        assertEquals("long hair", names("긴 머리").first())
        assertTrue("short hair" in names("단발", 5))
        assertEquals("cat ears", names("고양이")[5]) // 별명이 똑같은 일반 태그 5개 다음, 앞부분이 맞는 것 중 가장 많이 쓰인 것
        assertTrue(names("긴").isEmpty())
    }

    @Test fun `외모를 별명으로 가진 캐릭터가 일반 태그를 밀어내지 않는다`() {
        for ((query, name) in listOf("긴 머리" to "long hair", "단발" to "short hair", "금발" to "blonde hair", "고양이" to "cat", "안경" to "glasses")) {
            val found = real.search(query)
            assertEquals(name, found.first().name)
            val same = found.takeWhile { query in it.keywords }
            assertTrue(query, same.all { it.kind == Tag.Kind.GENERAL })
        }
        // 가장 많이 쓰인 것이 일반 태그가 아니면 그대로다
        assertEquals("genshin impact", names("원신").first())
        assertTrue("hatsune miku" in names("하츠네", 3))
        // 내린 것도 찾을 수는 있다
        assertTrue(real.search("고양이", limit = 1000).any { it.kind == Tag.Kind.CHARACTER && "고양이" in it.keywords })
    }

    @Test fun `분류를 주면 그 분류만 같은 순서로 찾는다`() {
        val all = real.search("하츠", limit = 100_000)
        for (kind in Tag.Kind.entries) assertEquals(all.filter { it.kind == kind }, real.search("하츠", kind, 100_000))
        assertEquals("hatsune miku", real.search("hatsune", Tag.Kind.CHARACTER).first().name)
        assertEquals(real.search("@ab"), real.search("@ab", Tag.Kind.GENERAL)) // @가 먼저다
        assertTrue(real.search("긴 머리", Tag.Kind.WORK).all { it.kind == Tag.Kind.WORK })
    }

    @Test fun `많이 쓰인 순이고 끝까지 읽는다`() {
        val n = real.search("long h", limit = 200).map { it.count }
        assertEquals(n.sortedDescending(), n)
        val last = File("src/main/assets/tags.tsv").readLines().last { it.isNotEmpty() }.substringBefore('\t')
        assertTrue(last in real.search(last, limit = 1000).map { it.name })
    }

    @Test fun `작가에는 @가 붙고 괄호에는 역슬래시가 붙는다`() {
        val artists = real.search("@ab")
        assertTrue(artists.isNotEmpty() && artists.all { it.kind == Tag.Kind.ARTIST && it.text.startsWith("@") })
        assertEquals("sensei \\(blue archive\\)", real.search("sensei (blue").first().text)
        assertEquals(real.search("sensei (blue"), real.search("sensei \\(blue"))
    }

    @Test fun `없는 글자와 빈 글`() {
        assertTrue(names("").isEmpty() && names("  ").isEmpty() && names("@").isEmpty() && names("zzzzqqq").isEmpty())
    }

    private fun slot(marked: String): String? = TagSlot.at(marked.replace("|", ""), marked.indexOf('|'))?.query

    @Test fun `커서가 있는 낱말만 본다`() {
        assertEquals("long h", slot("1girl, long h|, smile"))
        assertEquals("1girl", slot("1gi|rl, smile"))
        assertEquals("smi", slot("1girl\nsmi|"))
        assertEquals("long hair", slot("((long ha|ir:1.2))"))
        assertEquals("sensei \\(blue archive\\)", slot("sensei \\(blue archive\\)|"))
        assertEquals("long", slot("long |"))
        assertNull(slot("(long hair:1.|2)"))
        assertNull(slot("1girl, |"))
        assertNull(slot("|"))
    }

    private fun put(marked: String, tag: Tag): String {
        val text = marked.replace("|", "")
        val (out, caret) = TagSlot.put(text, TagSlot.at(text, marked.indexOf('|'))!!, tag)
        return out.substring(0, caret) + "|" + out.substring(caret)
    }

    @Test fun `고른 태그로 바꾸고 쉼표를 한 번만 붙인다`() {
        val hair = Tag("long hair", Tag.Kind.GENERAL, 1, emptyList())
        assertEquals("1girl, long hair, |", put("1girl, long h|", hair))
        assertEquals("long hair, |smile", put("lon|, smile", hair))
        assertEquals("long hair, |\nsmile", put("lon|\nsmile", hair))
        assertEquals("(long hair|:1.2), smile", put("(lon|:1.2), smile", hair))
        assertEquals("(long hair|)", put("(lon|)", hair))
        assertEquals("safe, @abc, |", put("safe, @ab|", Tag("abc", Tag.Kind.ARTIST, 1, emptyList())))
    }

    // 선택지에 |가 들어가므로 여기서는 커서를 ^로 적는다
    private fun choice(marked: String) = TagSlot.at(marked.replace("^", ""), marked.indexOf('^'))
    private fun pick(marked: String, tag: Tag): String {
        val (out, caret) = TagSlot.put(marked.replace("^", ""), choice(marked)!!, tag)
        return out.substring(0, caret) + "^" + out.substring(caret)
    }

    @Test fun `와일드카드 문법에서는 보기마다 찾고 글자가 문법이 되지 않게 넣는다`() {
        assertEquals("long h", choice("{short hair|3*long h^|a}, b")?.query)
        assertEquals("long h", choice("{(long h^")?.query)
        assertEquals("sty", choice("\${hair} sty^")?.query)
        assertEquals("a|b", choice("a|b^")?.query)
        assertEquals("\\{x", choice("a, \\{x^")?.query)
        assertNull(choice("a\n# long h^"))
        val hair = Tag("long hair", Tag.Kind.GENERAL, 1, emptyList())
        assertEquals("{a|2*long hair^|b}, c", pick("{a|2*lo^|b}, c", hair))
        assertEquals("{long hair^", pick("{lo^", hair))
        val face = Tag(":|", Tag.Kind.GENERAL, 1, emptyList())
        assertEquals(":|, ^", pick("x^", face))
        assertEquals("{:\\|^}", pick("{x^}", face))
        assertEquals("a, \\}:(, ^".replace("(", "\\("), pick("a, x^", Tag("}:(", Tag.Kind.GENERAL, 1, emptyList())))
    }
}
