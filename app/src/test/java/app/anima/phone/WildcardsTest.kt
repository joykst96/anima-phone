package app.anima.phone

import app.anima.phone.FakeWakaaka.Companion.EYES
import app.anima.phone.FakeWakaaka.Companion.GIRL
import app.anima.phone.FakeWakaaka.Companion.HAIR
import app.anima.phone.wildcard.Bundle
import app.anima.phone.wildcard.Filled
import app.anima.phone.wildcard.RefSlot
import app.anima.phone.wildcard.Template
import app.anima.phone.wildcard.WildcardException
import app.anima.phone.wildcard.WildcardList
import app.anima.phone.wildcard.WildcardName
import app.anima.phone.wildcard.Wildcards
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 와일드카드 받기, 남겨 둔 것으로 펼치기, 이름 찾기 */
@RunWith(RobolectricTestRunner::class)
class WildcardsTest {
    private val server = FakeWakaaka.sample()
    private val dir: File = Files.createTempDirectory("wildcards").toFile()
    private var user = "mine"
    private fun wildcards() = Wildcards(CoroutineScope(SupervisorJob() + Dispatchers.Default), dir, server.url) { user }
    private val all = wildcards()

    @After fun tearDown() {
        server.close()
        dir.deleteRecursively()
    }

    private fun fill(text: String, seed: Long = 1, known: Map<String, String> = emptyMap(), from: Wildcards = all, negative: String = ""): Filled =
        runBlocking { from.fill(text, negative, listOf(seed), known).single() }
    private fun error(text: String, known: Map<String, String> = emptyMap(), from: Wildcards = all) =
        assertThrows(WildcardException::class.java) { fill(text, known = known, from = from) }.text.shown

    @Test fun `받아서 펼치고 서버가 없으면 남겨 둔 것을 쓴다`() {
        val text = "\${HAIR}, \${눈 > 색}, {a|b}"
        val online = (0L..9).map { fill(text, it, negative = "\${w:$HAIR}") }
        assertTrue(online.map { it.prompt }.toSet().size > 3)
        assertTrue(online[0].prompt, Regex("1girl, (red|blue|silver|platinum) hair, (green|red) eyes, (green|red) eyes, [ab]").matches(online[0].prompt))
        assertEquals(mapOf("HAIR" to GIRL, "눈 > 색" to EYES), online[0].ids)
        val want = Template("\${w:$HAIR}").expand(3, bundles = listOf(Bundle.read(server.bundle(HAIR), HAIR)))
        assertEquals(want, online[3].negativePrompt)
        assertEquals("프롬프트나 폰 이름은 보내지 않는다", setOf("anima-phone"), server.requests.map { it.second }.toSet())
        assertEquals(setOf("/api/users/mine/wildcards", "/api/w/$GIRL/bundle", "/api/w/$EYES/bundle", "/api/w/$HAIR/bundle"), server.requests.map { it.first }.toSet())
        server.close()
        val later = wildcards() // 앱을 다시 켠 것과 같다
        for ((seed, was) in online.withIndex()) assertEquals(was.prompt, fill(text, seed.toLong(), from = later).prompt)
        assertTrue(error("\${w:ZZZZZZZZZZZZ}", from = later).contains("전에 받은 것도 없습니다"))
    }

    @Test fun `늘 최신을 받고, 엉뚱한 답이면 남겨 둔 것을 쓴다`() {
        fill("\${w:$HAIR}")
        server.docs[HAIR] = listOf("black hair")
        assertEquals("black hair", fill("\${w:$HAIR}").prompt)
        val path = "/api/w/$HAIR/bundle"
        for (bad in listOf(200 to "<html>로그인</html>", 502 to "", 200 to server.bundle(EYES), 200 to server.bundle(HAIR).replace("black", "white"), 429 to "")) {
            server.instead[path] = bad
            assertEquals("$bad", "black hair", fill("\${w:$HAIR}").prompt)
        }
        server.instead[path] = 404 to "{}"
        assertTrue(error("\${머리}", mapOf("머리" to HAIR)).startsWith("\${머리}: 와카아카에서 지웠거나"))
    }

    @Test fun `이름은 골라 둔 것에서 먼저 찾는다`() {
        assertEquals(mapOf("Hair" to EYES), fill("\${Hair}", known = mapOf("hair" to EYES)).ids)
        assertEquals("다 알면 목록을 받지 않는다", 0, server.asked("/users/"))
        assertTrue(error("\${hair} \${nope} {a|\${없음}}").startsWith("\${nope}, \${없음}: 와카아카 유저 mine의"))
        user = ""
        assertTrue(error("\${hair}").contains("설정에서"))
        user = "a b"
        assertTrue(error("\${hair}").contains("그런 유저가 없습니다"))
        user = "ghost"
        assertTrue(error("\${hair}").contains("그런 유저가 없습니다"))
    }

    @Test fun `목록은 잠깐 다시 받지 않고, 서버가 없으면 전에 받은 것을 보여 준다`() = runBlocking {
        assertEquals(3, all.list().items.size)
        assertEquals(listOf("hair", "Hair color"), all.list().search(" HAIR ").map { it.name })
        assertEquals(3, all.list().search("").size)
        assertEquals(1, server.asked("/users/"))
        all.list(fresh = true)
        assertEquals(2, server.asked("/users/"))
        server.close()
        val off = wildcards().list()
        assertEquals(WildcardList.State.OFFLINE to 3, off.state to off.items.size)
    }

    @Test fun `받는 사이에 고쳐져 버전이 엇갈리면 한 번 다시 받는다`() {
        val old = server.bundle(GIRL)
        server.docs[HAIR] = listOf("black hair")
        server.instead["/api/w/$GIRL/bundle"] = 200 to old
        assertTrue(error("\${w:$GIRL} \${w:$HAIR}").contains("버전이 서로 맞지 않습니다"))
        assertEquals(2, server.asked(GIRL))
    }

    @Test fun `답을 기다리는 중에도 취소는 바로 된다`() = runBlocking {
        server.hold = CountDownLatch(1)
        val job = launch(Dispatchers.Default) { all.fill("\${w:$HAIR}", "", listOf(1), emptyMap()) }
        while (server.asked(HAIR) == 0) delay(10)
        withTimeout(2_000) { job.cancelAndJoin() }
    }

    @Test fun `문제가 있는 와일드카드`() {
        server.docs[HAIR] = listOf("{broken")
        assertTrue(error("\${w:$HAIR}").contains("닫히지 않은 {"))
        server.docs[HAIR] = listOf("\${w:$HAIR}")
        assertTrue(error("\${w:$HAIR}").contains("E_CYCLE"))
    }

    private fun slot(marked: String) = RefSlot.at(marked.replace("^", ""), marked.indexOf('^'))
    private fun put(marked: String, name: WildcardName = WildcardName(HAIR, "머리 > 색")): String {
        val (out, caret) = RefSlot.put(marked.replace("^", ""), slot(marked)!!, name)
        return out.substring(0, caret) + "^" + out.substring(caret)
    }

    @Test fun `쓰고 있는 이름을 찾아 바꾼다`() {
        assertEquals("머", slot("a, \${머^")?.query)
        assertEquals("", slot("{a|\${^")?.query)
        for (s in listOf("\${a}^", "$^{", "\\\${a^", "# \${a^", "a^")) assertNull(s, slot(s))
        assertEquals("b", slot("# x\n\\\\\${b^")?.query)
        assertEquals("a, \${머리 > 색}^", put("a, \${머^"))
        assertEquals("\${머리 > 색}^, b", put("\${머^리}, b"))
        assertEquals("{\${머리 > 색}^, smile}", put("{\${머^, smile}"))
        assertEquals("\${w:$HAIR}^", put("\${^", WildcardName(HAIR, "a:b")))
    }
}
