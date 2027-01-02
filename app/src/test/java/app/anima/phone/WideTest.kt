package app.anima.phone

import android.content.pm.ActivityInfo
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.anima.phone.gen.GenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** DeX처럼 큰 창에서 키보드와 마우스로 쓸 때 */
@OptIn(ExperimentalTestApi::class)
@Config(qualifiers = "ko-w1280dp-h800dp-land-mdpi-keysexposed-qwerty")
class WideTest : AppTest() {
    private fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
    private fun text(tag: String = "prompt") = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun count(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size
    private val state get() = app.controller.state.value

    /** 창이 받는 그대로 누른다. */
    private fun press(code: Int, meta: Int = 0) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            compose.runOnUiThread { activity.dispatchKeyEvent(KeyEvent(0, 0, action, code, 0, meta)) }
        }
        settle()
    }
    private fun ctrlEnter() = press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
    private fun type(text: String) {
        compose.onNodeWithTag("prompt").performClick()
        compose.onNodeWithTag("prompt").performTextInput(text)
        settle(20)
    }
    private fun later() {
        compose.mainClock.advanceTimeBy(1500) // 가려진 높이는 Compose 시계로 1초마다 묻는다
        settle()
    }
    private fun draw(prompt: String) {
        startGenerating(prompt)
        waitFor("완성") { state is GenState.Done }
        waitFor("그림") { showsTag("result") } // 그림은 따로 읽어서 늦게 뜬다
        settle(1000)
    }

    @Test fun `설정과 그림이 나란히 있고 스크롤하지 않아도 다 보인다`() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
        screenshot(activity, "80_wide_empty")
        assertEquals(420.dp, bounds("form").right)
        assertTrue(bounds("stage").left >= 420.dp)
        assertTrue(bounds("generate").run { right <= 420.dp && bottom <= 800.dp })
        draw("1girl, silver hair, school uniform")
        screenshot(activity, "82_wide_result")
        val picture = bounds("result")
        assertTrue("그림이 창 안에 다 들어간다 $picture", picture.top >= 56.dp && picture.bottom <= bounds("strip").top)
        assertTrue("그림이 넉넉히 크다 $picture", picture.bottom - picture.top > 450.dp)
        assertTrue(bounds("strip").bottom <= 800.dp)
    }

    @Test fun `프롬프트를 마우스로 끌어 고르고 지운다`() {
        type("silver hair, school uniform")
        press(KeyEvent.KEYCODE_ESCAPE) // 후보 목록 닫기
        compose.onNodeWithTag("prompt").performMouseInput {
            moveTo(Offset(width - 20f, 40f))
            press()
            for (x in listOf(.8f, .5f, .2f)) moveTo(Offset(width * x, 40f))
            moveTo(Offset(4f, 40f))
            release()
        }
        settle()
        val chosen = compose.onNodeWithTag("prompt").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(text().length, chosen.max - chosen.min)
        press(KeyEvent.KEYCODE_DEL)
        assertEquals("", text())
    }

    @Test fun `작업 표시줄에 가려진 만큼 올리고 걷히면 다시 내린다`() {
        fun bottoms() = listOf("generate", "stage").map { bounds(it).bottom }
        val usual = bottoms()
        var bar = 56
        activity.coveredBelow = { bar }
        later()
        assertEquals(usual.map { it - 56.dp }, bottoms())
        bar = 0
        later()
        assertEquals(usual, bottoms())
    }

    @Test fun `그리는 동안에도 고쳐서 대기열에 더하고 취소한다`() {
        startGenerating("1girl, first")
        waitFor("그리는 중") { state is GenState.Running }
        assertTrue(showsTag("progress"))
        assertEquals("1girl, first", text())
        type(", second")
        ctrlEnter()
        waitFor("대기열") { showsTag("batch") }
        screenshot(activity, "81_wide_running")
        val said = compose.onNode(hasText("대기열에", substring = true) and hasText("넣었습니다", substring = true)).getUnclippedBoundsInRoot()
        assertTrue("알림이 취소 단추를 가리지 않는다", said.left >= 420.dp)
        compose.onNodeWithTag("cancel").performClick()
        waitFor("취소") { state !is GenState.Running }
        assertEquals("1girl, first, second", text())
    }

    @Test fun `지난 그림을 띠에서 골라 크게 보고 새로 그리면 새 그림이 보인다`() {
        draw("1girl, one")
        draw("1girl, two")
        assertEquals(2, count("stripItem"))
        fun large() = compose.onNodeWithTag("result").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        waitFor("새 그림") { showsTag("result") && "two" in large() }
        compose.onAllNodesWithTag("stripItem")[1].performClick()
        settle(1000)
        waitFor("고른 그림") { showsTag("result") && "one" in large() }
        draw("1girl, three")
        waitFor("새로 그린 그림") { showsTag("result") && "three" in large() }
    }

    @Test fun `물리 키보드로 후보를 고른다`() {
        type("long h")
        waitFor("후보") { count("tag") > 0 }
        settle(500)
        // 목록은 따로 뜬 창이라 창의 자리를 잰다
        val popup = (compose.onNodeWithTag("tags").fetchSemanticsNode().root as ViewRootForTest).view.rootView.layoutParams as WindowManager.LayoutParams
        assertEquals("칸 바로 아래에 뜬다", compose.onNodeWithTag("prompt").fetchSemanticsNode().boundsInWindow.bottom, popup.y.toFloat(), 1f)
        assertEquals("칸과 폭이 같다", compose.onNodeWithTag("prompt").fetchSemanticsNode().size.width, popup.width)
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("맨 위의 것이 골라져 있다", "long hair, ", text())
        assertEquals(0, count("tags"))
        compose.onNodeWithTag("prompt").assertIsFocused()

        compose.onNodeWithTag("prompt").performTextInput("cat e")
        waitFor("후보") { count("tag") > 0 }
        settle(500)
        fun on() = compose.onAllNodesWithTag("tag").fetchSemanticsNodes()
            .filter { it.config.getOrElse(SemanticsProperties.Selected) { false } }.map { it.config[SemanticsProperties.Text].first().text.substringBefore("  ") }
        val first = on().single()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val second = on().single()
        assertTrue(first != second)
        repeat(8) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals("아래로 가도 고른 줄이 보인다", 1, on().size)
        repeat(8) { press(KeyEvent.KEYCODE_DPAD_UP) }
        assertEquals(second, on().single())
        press(KeyEvent.KEYCODE_TAB)
        assertEquals("long hair, $second, ", text())

        compose.onNodeWithTag("prompt").performTextInput("smi")
        waitFor("후보") { count("tag") > 0 }
        press(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(0, count("tags"))
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("목록이 없으면 줄을 바꾼다", "long hair, $second, smi\n", text())
    }

    @Test fun `단축키로 그리고 앞 화면으로 돌아간다`() {
        ctrlEnter()
        assertTrue("쓴 것이 없으면 그리지 않는다", state is GenState.Idle)
        type("1girl, smile")
        ctrlEnter()
        waitFor("그리는 중") { state is GenState.Running }
        assertEquals("줄이 바뀌지 않는다", "1girl, smile", text())
        waitFor("완성") { state is GenState.Done }
        compose.onNodeWithTag("openSettings").performClick()
        settle()
        assertTrue(showsTag("wakaakaUser"))
        screenshot(activity, "84_wide_settings")
        press(KeyEvent.KEYCODE_ESCAPE)
        assertTrue(showsTag("prompt"))
        press(KeyEvent.KEYCODE_ESCAPE)
        assertFalse("첫 화면에서는 나가지 않는다", activity.isFinishing)
    }

    @Test fun `한 장 보기를 화살표로 넘기고 휠로 확대한다`() {
        draw("1girl, one")
        draw("1girl, two")
        compose.onNodeWithTag("result").performClick()
        waitFor("큰 그림") { showsTag("detail") }
        screenshot(activity, "83_wide_detail")
        assertTrue(shows("1girl, two"))
        compose.onNodeWithTag("detailKeys").assertIsFocused() // 없으면 기기에서 첫 방향키가 먹히지 않는다
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        settle(500)
        assertTrue(shows("1girl, one") && !shows("1girl, two"))
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue("끝에서는 그대로다", shows("1girl, one"))
        compose.onNodeWithContentDescription("이전 그림").performClick()
        settle(500)
        assertTrue(shows("1girl, two"))

        waitFor("넘긴 그림") { showsTag("detail") }
        val before = compose.onNode(hasTestTag("detail") and placed).fetchSemanticsNode().boundsInRoot
        compose.onNode(hasTestTag("detail") and placed).performMouseInput {
            moveTo(Offset(width * 0.25f, height * 0.25f))
            scroll(-3f)
        }
        settle()
        screenshot(activity, "85_wide_zoom")
        val pixels = compose.onNode(hasTestTag("detail") and placed).fetchSemanticsNode()
        assertTrue("휠로 커진다 $before", pixels.layoutInfo.coordinates.let { it.localToRoot(Offset(100f, 0f)) - it.localToRoot(Offset.Zero) }.x > 150f)
    }

    @Test @Config(qualifiers = "ko-w500dp-h800dp-port-mdpi-keysexposed-qwerty") fun `좁은 창에서는 폰과 같은 배치에 키보드만 듣는다`() {
        assertEquals(0, count("stage"))
        type("long h")
        waitFor("후보") { count("tag") > 0 }
        settle(500)
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("long hair, ", text())
    }

    @Test @Config(qualifiers = "ko-w411dp-h891dp-xhdpi") fun `폰 화면에서는 가려진 높이를 묻지 않는다`() {
        val usual = bounds("generate").bottom
        activity.coveredBelow = { 112 }
        later()
        assertEquals(usual, bounds("generate").bottom)
    }

    @Test @Config(qualifiers = "ko-w411dp-h891dp-xhdpi") fun `폰에서는 세로로 고정하고 후보를 미리 고르지 않는다`() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
        type("long h")
        keyboard(true)
        waitFor("후보") { count("tag") > 0 }
        assertTrue(compose.onAllNodesWithTag("tag").fetchSemanticsNodes().none { SemanticsProperties.Selected in it.config })
        press(KeyEvent.KEYCODE_ENTER)
        assertEquals("화면 키보드의 Enter는 늘 줄을 바꾼다", "long h\n", text())
    }
}
