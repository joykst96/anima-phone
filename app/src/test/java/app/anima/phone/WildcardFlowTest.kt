package app.anima.phone

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.anima.phone.FakeWakaaka.Companion.EYES
import app.anima.phone.FakeWakaaka.Companion.GIRL
import app.anima.phone.data.HistoryStore
import app.anima.phone.gen.GenState
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 와일드카드를 화면에서 쓰기 */
class WildcardFlowTest : AppTest() {
    private var server: FakeWakaaka? = null

    /** 앱이 와일드카드를 처음 쓰기 전에 불러야 한다. */
    private fun serve() = FakeWakaaka.sample().also {
        server = it
        TestApplication.wakaaka = it.url
    }

    init {
        serve() // 앱은 @Before보다 먼저 뜬다
    }

    @After fun close() {
        server?.close()
        TestApplication.wakaaka = TestApplication.NOWHERE
    }

    private fun prompt() = compose.onNodeWithTag("prompt").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun write(text: String, tag: String = "prompt") {
        compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
        settle()
    }
    private fun press() {
        compose.onNodeWithTag("generate").assertIsEnabled().performClick()
        settle(20)
    }
    private fun finish() {
        waitFor("완성") { app.controller.state.value is GenState.Done }
        waitFor("결과 그림") { showsTag("result") }
    }
    private val last get() = app.history.entries.value.first().info
    private fun openResult() {
        compose.onNodeWithTag("result").performScrollTo().performClick()
        settle()
        waitFor("한 장 보기") { showsTag("detail") }
    }
    private fun openSettings() {
        compose.onNodeWithTag("openSettings").performClick()
        settle()
    }
    private fun back() {
        compose.onNodeWithContentDescription("뒤로").performClick()
        settle()
    }

    @Test fun `선택지는 인터넷 없이 펼치고 적은 글도 남긴다`() {
        write("# 메모\n1girl,{smile|frown} , \\{x\\}")
        write("{bad|worst} quality", "negative")
        press()
        val job = (app.controller.state.value as GenState.Running).job
        assertTrue(job.request.prompt, job.request.prompt in listOf("1girl, smile, {x}", "1girl, frown, {x}"))
        assertTrue(job.request.negativePrompt in listOf("bad quality", "worst quality"))
        finish()
        assertEquals(0, server!!.requests.size)
        assertEquals(job.request.prompt, last.prompt)
        assertEquals("# 메모\n1girl,{smile|frown} , \\{x\\}", last.source!!.prompt)
        val again = HistoryStore(File(app.filesDir, "history")).also { runBlocking { it.load() } }
        assertEquals("파일에도 남는다", last, again.entries.value.first().info)

        openResult()
        assertTrue(shows("원래 프롬프트") && shows("{bad|worst} quality"))
        compose.onNodeWithTag("original").performScrollTo()
        settle()
        screenshot(activity, "70_wildcard_detail")
        tapText("이 설정으로 만들기")
        assertEquals(job.request.prompt.replace("{x}", "\\{x\\}"), prompt())
        assertTrue(app.drafts.load().run { seedFixed && seedText == job.request.seed.toString() })
        press()
        assertEquals("같은 그림이 나온다", job.request, (app.controller.state.value as GenState.Running).job.request)
        finish()

        openResult()
        assertEquals("펼치기 전 글이 이스케이프뿐이어도 남는다", job.request.prompt.replace("{x}", "\\{x\\}"), last.source!!.prompt)
        compose.onNodeWithTag("original").performScrollTo().performClick()
        settle()
        assertFalse(app.drafts.load().seedFixed)
    }

    @Test fun `문법이 없는 글은 쉼표만 정리해 넘긴다`() {
        val text = "1girl ,,  (long hair:1.2), a|b, 5$,"
        write(text)
        press()
        assertEquals("남은 쉼표만 정리한다", "1girl ,  (long hair:1.2), a|b, 5$", (app.controller.state.value as GenState.Running).job.request.prompt)
        finish()
        assertNull(last.source)
        val file = File(app.filesDir, "history").listFiles { f -> f.extension == "json" }!!.single()
        assertFalse(JSONObject(file.readText()).has("source"))
        openResult()
        assertFalse(showsTag("original"))
    }

    @Test fun `잘못 적으면 생성하기 전에 알린다`() {
        write("1girl, {a|b")
        compose.onNodeWithTag("generate").assertIsNotEnabled()
        assertTrue(shows("프롬프트: 닫히지 않은 {가 있습니다"))
        write("# 메모뿐")
        assertTrue(shows("프롬프트를 입력하세요"))
        write("{|}")
        press()
        assertTrue(shows("프롬프트가 없습니다") && app.controller.state.value is GenState.Idle)
        write("cat")
        assertFalse("고치면 사라진다", shows("프롬프트가 없습니다"))
    }

    @Test fun `설정에서 아이디를 넣고 이름을 골라 만든다`() {
        openSettings()
        waitFor("아이디 안내") { shows("아이디를 넣으면") } // 그 전에는 확인하는 중이라고 나온다
        assertTrue(shows("# 메모"))
        compose.onNodeWithTag("wakaakaUser").performTextInput("ghost")
        compose.mainClock.advanceTimeBy(1000)
        waitFor("없는 유저") { shows("그런 유저가 없습니다") }
        compose.onNodeWithTag("wakaakaUser").performTextReplacement("mine")
        compose.mainClock.advanceTimeBy(1000)
        waitFor("목록") { shows("와일드카드 3개를 쓸 수 있습니다") }
        settle(500)
        screenshot(activity, "71_settings")
        assertEquals("mine", app.settings.wakaakaUser)
        back()

        compose.onNodeWithTag("prompt").performScrollTo().performClick()
        keyboard(true)
        compose.onNodeWithTag("prompt").performTextInput("{solo|\${")
        waitFor("이름 목록") { showsTag("tag") }
        settle(500)
        screenshot(activity, "72_wildcard_names")
        compose.onNodeWithTag("prompt").performTextInput("눈")
        waitFor("찾은 이름") { !shows("Hair color") && shows("눈 > 색") }
        compose.onNode(hasTestTag("tag") and hasText("눈 > 색", substring = true)).performClick()
        settle()
        assertEquals("{solo|\${눈 > 색}", prompt())
        assertEquals(mapOf("눈 > 색" to EYES), app.drafts.load().wildcards)
        keyboard(false)

        write("\${hair}, \${눈 > 색}")
        press()
        waitFor("시작") { app.controller.state.value is GenState.Running }
        finish()
        assertTrue(last.prompt, Regex("1girl, \\w+ hair, \\w+ eyes, \\w+ eyes").matches(last.prompt))
        assertEquals(mapOf("hair" to GIRL, "눈 > 색" to EYES), last.source!!.wildcards)

        server!!.close()
        press()
        waitFor("받아 둔 것으로 시작") { app.controller.state.value is GenState.Running }
        finish()
        assertEquals(2, app.history.entries.value.size)
    }

    @Test fun `아이디가 없으면 이유를 알리고 설정으로 간다`() {
        write("\${hair}")
        press()
        waitFor("이유") { shows("설정에서 와카아카 유저 아이디를 넣어야") }
        compose.onNodeWithTag("generate").assertIsEnabled()
        screenshot(activity, "73_wildcard_error")
        compose.onNodeWithTag("prompt").performScrollTo().performClick()
        keyboard(true)
        compose.onNodeWithTag("prompt").performTextInput(", \${")
        assertFalse(shows("설정에서 와카아카 유저 아이디를 넣어야"))
        waitFor("안내") { showsTag("wildcardNotice") }
        compose.onNodeWithTag("wildcardNotice").performClick()
        keyboard(false)
        waitFor("설정") { showsTag("wakaakaUser") }
        back()
        assertEquals("\${hair}, \${", prompt())
    }

    @Test fun `받는 중에 취소하거나 고치면 시작하지 않는다`() {
        val hold = CountDownLatch(1)
        server!!.hold = hold
        write("\${w:$GIRL}")
        press()
        compose.onNodeWithTag("cancelFilling").assertTextContains("취소")
        assertTrue(shows("와일드카드를 받는 중"))
        screenshot(activity, "74_wildcard_loading")
        compose.onNodeWithTag("cancelFilling").performClick()
        settle()
        press()
        write("\${w:$GIRL}, a")
        assertFalse(showsTag("cancelFilling"))
        hold.countDown()
        settle(1500)
        assertTrue(app.controller.state.value is GenState.Idle)
        press()
        waitFor("시작") { app.controller.state.value is GenState.Running }
    }
}
