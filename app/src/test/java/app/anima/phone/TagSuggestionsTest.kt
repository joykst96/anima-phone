package app.anima.phone

import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.Lifecycle
import app.anima.phone.gen.GenState
import app.anima.phone.ui.countText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** 프롬프트 태그 자동완성 */
@OptIn(ExperimentalTestApi::class)
class TagSuggestionsTest : AppTest() {
    private fun field(tag: String = "prompt") = compose.onNodeWithTag(tag)
    private fun text(tag: String = "prompt") = field(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun caret(tag: String = "prompt") = field(tag).fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
    private fun write(tag: String = "prompt") {
        field(tag).performScrollTo().performClick()
        keyboard(true)
    }
    private fun type(text: String, tag: String = "prompt") {
        field(tag).performTextInput(text)
        settle(20)
    }
    private fun put(caret: Int) {
        field().performTextInputSelection(TextRange(caret))
        settle(20)
    }
    private fun waitTag(name: String) = waitFor("후보 $name") { rows(name) > 0 }
    private fun rows(name: String) = compose.onAllNodes(hasTestTag("tag") and hasText(name, substring = true)).fetchSemanticsNodes().size
    private fun pick(name: String) {
        compose.onAllNodes(hasTestTag("tag") and hasText(name, substring = true)).onFirst().performClick()
        settle(20)
    }
    /** 찾을 시간을 넉넉히 줘도 목록이 없다. */
    private fun assertNone(why: String) {
        settle(600)
        assertFalse(why, showsTag("tags"))
    }
    /** 자료 10MB를 들고 있는지 */
    private val loaded get() = app.tags.javaClass.getDeclaredField("index").apply { isAccessible = true }.get(app.tags) != null

    @Test fun `치던 낱말의 후보를 누르면 바뀌고 이어서 쓴다`() {
        write()
        type("school uniform, long h")
        waitTag("긴 머리")
        val row = compose.onAllNodesWithTag("tag").onFirst().fetchSemanticsNode()
        assertEquals("long hair  긴 머리, 장발 | 일반 6.4M", row.config[SemanticsProperties.Text].joinToString(" | ") { it.text })
        val density = activity.resources.displayMetrics.density
        assertTrue("손가락으로 누를 높이", row.size.height >= 44 * density)
        val list = compose.onNodeWithTag("tags").fetchSemanticsNode().boundsInRoot
        assertTrue("쓰는 칸을 가리지 않는다", field().fetchSemanticsNode().boundsInRoot.bottom <= list.top)
        assertTrue("생성 단추와 키보드를 가리지 않는다", list.bottom <= compose.onNodeWithTag("generate").fetchSemanticsNode().boundsInRoot.top)
        settle(500)
        screenshot(activity, "60_tags")
        val count = app.tags.let { runBlocking { it.search("long h") } }.size
        compose.onNodeWithTag("tags").performScrollToIndex(count - 1)
        compose.onNodeWithTag("tags").performScrollToIndex(0)

        pick("긴 머리")
        assertEquals("school uniform, long hair, ", text())
        assertEquals(TextRange(text().length), caret())
        assertEquals(text(), app.drafts.load().prompt)
        field().assertIsFocused()
        assertNone("고르면 닫힌다")
        type("cat")
        assertEquals("school uniform, long hair, cat", text())
        waitTag("cat ears")
    }

    @Test fun `가운데 낱말을 고르면 뒤 낱말의 후보가 뜨지 않는다`() {
        write()
        type("lon, smi")
        put(3)
        waitTag("long hair")
        pick("long hair")
        assertEquals("long hair, smi", text())
        assertEquals(TextRange(11), caret())
        assertNone("커서가 smi 앞에 있어도 고른 직후에는 띄우지 않는다")
        put(14)
        waitTag("smile")
    }

    @Test fun `다 쓴 태그와 낱말 밖에서는 띄우지 않는다`() {
        write()
        type("long hair")
        waitTag("long hair") // 더 긴 태그를 찾는 중일 수 있다
        type(", ")
        assertNone("쉼표 뒤")
        put(4)
        assertNone("다 쓴 태그에 커서만 두었을 때")
        put(11)
        type("고")
        assertNone("한글 한 글자")
        type("양ㅇ") // 조합하다 만 글자는 빼고 찾는다
        waitTag("고양이")
        type("zzzz")
        waitFor("없는 말") { !showsTag("tags") }
    }

    @Test fun `잠깐 멈춘 뒤에 찾고 그 사이 더 치면 앞의 것은 버린다`() {
        write()
        lateinit var keep: InputConnection
        ime { keep = it }
        for (c in "long") {
            activity.runOnUiThread { keep.commitText("$c", 1) }
            settle(20) // 기다리는 동안 시험 도구가 시계를 더 보내, 글자 사이는 0.1초쯤이 된다
            assertFalse("쉬지 않고 치는 동안에는 자료도 읽지 않는다", loaded || showsTag("tags"))
        }
        waitTag("long hair")
        field().performTextClearance()
        settle(20)
        assertFalse("지우면 바로 닫힌다", showsTag("tags"))
    }

    @Test fun `칸을 옮기거나 키보드를 내리면 닫힌다`() {
        write()
        type("long h")
        waitTag("long hair")
        field("negative").performScrollTo().performClick()
        settle(20)
        assertFalse("프롬프트의 후보", showsTag("tags"))
        type("단발", "negative")
        waitTag("short hair")
        pick("short hair")
        assertEquals("short hair, " to "long h", text("negative") to text())
        assertEquals("short hair, ", app.drafts.load().negativePrompt)
        field("negative").assertIsFocused()
        type("cat", "negative")
        waitTag("cat")
        keyboard(false)
        assertNone("키보드가 없을 때")
    }

    /** 화면 키보드와 같은 길로 글을 넣는다. */
    private fun ime(work: (InputConnection) -> Unit) {
        val view = (activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0)
        activity.runOnUiThread { work(view.onCreateInputConnection(EditorInfo())!!) }
    }

    @Test fun `한글을 조합하는 동안 글자와 커서가 그대로다`() {
        write()
        type("cat, ")
        lateinit var keep: InputConnection
        ime { keep = it }
        // 화면이 다시 그려질 틈을 주지 않고 잇달아 친다
        activity.runOnUiThread { for (s in listOf("ㄱ", "고", "공", "고야", "고양", "고양ㅇ", "고양이")) keep.setComposingText(s, 1) }
        assertEquals("cat, 고양이", text())
        settle(20)
        assertEquals("늦게 온 글로 되돌아가지 않는다", "cat, 고양이", text())
        for (s in listOf("고양", "고야", "고양", "고양ㅇ", "고양이")) {
            activity.runOnUiThread { keep.setComposingText(s, 1) }
            settle(20)
            assertEquals("cat, $s" to TextRange(5 + s.length), text() to caret())
            assertEquals("cat, $s", app.drafts.load().prompt)
        }
        waitTag("고양이")
        settle(500)
        screenshot(activity, "61_tags_hangul")
        val name = app.tags.let { runBlocking { it.search("고양이") } }.first().text
        compose.onAllNodesWithTag("tag").onFirst().performClick()
        settle(20)
        assertEquals("조합하던 글이 남지 않는다", "cat, $name, ", text())
        ime {
            it.setComposingText("미", 1)
            it.setComposingText("미소", 1)
        }
        settle(20)
        assertEquals("cat, $name, 미소", text())
        waitTag("smile")
    }

    @Test fun `밖에서 바뀐 글을 칸이 따라간다`() {
        generateToEnd()
        val first = text()
        write()
        field().performTextClearance()
        type("long h")
        waitTag("long hair")
        keyboard(false)
        waitFor("결과 그림") { showsTag("result") }
        compose.onNodeWithTag("result").performScrollTo().performClick()
        settle()
        waitFor("한 장 보기") { showsTag("detail") }
        tapText("이 설정으로 만들기")
        assertEquals(first, text())
        write()
        assertNone("예전 후보가 남지 않는다")
        put(first.length)
        type(", long h")
        waitTag("long hair")
        pick("long hair")
        assertEquals("$first, long hair, ", text())
    }

    @Test fun `생성을 시작하거나 앱을 벗어나면 자료를 놓는다`() {
        write()
        type("long h")
        waitTag("long hair")
        assertTrue(loaded)
        compose.onNodeWithTag("generate").performClick()
        waitFor("놓음") { !loaded }
        assertTrue(app.controller.state.value is GenState.Running)
        settle(1000)
        assertFalse("그리는 동안 다시 읽지 않는다", loaded || showsTag("tags"))
        waitFor("완성") { app.controller.state.value is GenState.Done }

        write()
        type(", smi")
        waitTag("smile")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        waitFor("놓음") { !loaded }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        type("l")
        waitTag("smile")
        // 찾기 직전에 벗어나도 뒤늦게 읽어 들이지 않는다
        type("e")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        settle(1000)
        assertFalse(loaded)
    }

    @Test @Config(qualifiers = "ko-w360dp-h780dp", fontScale = 1.5f) fun `좁고 글자가 큰 폰에서도 쓰던 줄이 보인다`() {
        write()
        type("school uniform, cherry blossoms, outdoors, blue sky, cloud, scenery, tree, flower, building, street, long h")
        waitTag("long hair")
        settle(500)
        screenshot(activity, "62_tags_large_font")
        val list = compose.onNodeWithTag("tags").fetchSemanticsNode().boundsInRoot
        assertTrue(field().fetchSemanticsNode().boundsInRoot.let { it.bottom <= list.top && it.height > 0 })
    }

    @Test fun `쓰인 수를 짧게 적는다`() {
        assertEquals(listOf("870", "1.0k", "12.3k", "999.9k", "1.0M", "6.4M"), listOf(870, 1000, 12_345, 999_949, 999_950, 6_373_564).map(::countText))
    }
}
