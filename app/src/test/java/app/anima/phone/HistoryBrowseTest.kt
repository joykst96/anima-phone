package app.anima.phone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import app.anima.phone.data.HistoryEntry
import app.anima.phone.data.ResultInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 이전 결과를 오가며 보기: 목록 위치 유지, 옆으로 넘겨 보기 */
class HistoryBrowseTest : AppTest() {
    private val names = listOf("pc_boy", "pc_catmaid", "pc_knight", "pc_witch")

    private fun add(number: Int): HistoryEntry {
        val image = BitmapFactory.decodeFile("src/debug/assets/fake/${names[number % names.size]}.png")
        val small = Bitmap.createScaledBitmap(image, 256, if (number % 3 == 0) 384 else 256, true)
        val info = ResultInfo("그림 $number.", "", number.toLong(), "p", "빠르게", emptyList(), emptyList(), emptyMap())
        return runBlocking { app.history.add(small, info) }.also { Thread.sleep(2) } // 만든 때가 겹치지 않게
    }

    /** 그림 [count]장을 넣고 이전 결과를 연다. 맨 앞이 가장 큰 번호다. */
    private fun openHistory(count: Int) {
        repeat(count) { add(it) }
        tapText("이전 결과")
        waitFor("섬네일") { showsTag("thumb") }
    }

    private fun back() { activity.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }; settle() }
    /** 지금 보이는 화면 */
    private fun look(): Bitmap {
        val view = activity.window.decorView
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }
    private fun scrollTo(index: Int) { compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index); settle() }
    private fun top(number: Int) = compose.onNodeWithText("그림 $number.").fetchSemanticsNode().positionInRoot.y
    private fun open(number: Int) {
        compose.onNodeWithText("그림 $number.").performClick()
        settle()
        waitForPicture(number)
    }
    private fun waitForPicture(number: Int) = waitFor("$number 번 크게 보기") { showsTag("detail") && shows("그림 $number.") }
    /** 그림 위를 화면 좌표로 민다. 확대한 그림은 화면보다 커서, 그림 기준으로 밀면 손가락이 화면 밖에서 시작한다. */
    private fun swipe(next: Boolean) {
        compose.onRoot().performTouchInput {
            val left = Offset(width * 0.15f, height * 0.3f)
            val right = Offset(width * 0.85f, height * 0.3f)
            if (next) swipe(right, left) else swipe(left, right)
        }
        settle(1000)
    }

    @Test fun `크게 보고 돌아와도 목록 위치가 그대로다`() {
        openHistory(20)
        scrollTo(10) // 20장이니 9번 그림
        val before = top(9)
        open(9)
        back()
        waitFor("목록") { showsTag("thumb") }
        assertEquals(before, top(9))

        back()
        tapText("이전 결과")
        assertTrue("만들기에서 새로 열면 최근 것부터", shows("그림 19."))
    }

    @Test fun `옆으로 밀면 이웃한 그림으로 넘어가고 돌아오면 그 그림이 보인다`() {
        openHistory(20)
        open(19)
        swipe(next = false)
        waitForPicture(19) // 맨 앞에서는 더 갈 데가 없다
        for (number in 18 downTo 8) {
            swipe(next = true)
            waitForPicture(number)
        }
        swipe(next = false)
        waitForPicture(9)
        assertTrue("설정도 그 그림의 것", shows("시드") && shows("256 × 384"))
        screenshot(activity, "72_history_swiped")
        back()
        waitFor("목록") { showsTag("thumb") }
        compose.onNodeWithText("그림 9.").assertIsDisplayed()
    }

    @Test fun `넘긴 뒤의 삭제와 다시 쓰기는 보이는 그림에 한다`() {
        openHistory(4)
        open(3)
        swipe(next = true)
        waitForPicture(2)
        compose.onNodeWithText("삭제").performClick()
        settle()
        compose.onNode(hasText("삭제") and hasAnyAncestor(isDialog())).performClick()
        waitFor("삭제") { app.history.entries.value.size == 3 }
        assertEquals(listOf(3L, 1L, 0L), app.history.entries.value.map { it.info.seed })

        waitFor("목록") { showsTag("thumb") }
        open(3)
        swipe(next = true)
        waitForPicture(1)
        tapText("이 설정으로 만들기")
        assertEquals("그림 1.", app.drafts.load().prompt)
    }

    @Test fun `보는 동안 새 결과가 들어와도 보던 그림에 머문다`() {
        openHistory(4)
        open(2)
        add(4)
        settle(1000)
        waitForPicture(2)
        assertFalse(shows("그림 3."))
        swipe(next = false)
        waitForPicture(3)
        swipe(next = false)
        waitForPicture(4)
    }

    @Test fun `확대하는 동안에는 넘어가지 않고 두 번 두드리면 다시 넘길 수 있다`() {
        openHistory(4)
        open(2)
        val picture = compose.onNode(hasTestTag("detail") and placed)
        val original = look()
        // 한 손가락만 옆으로 움직여 벌린다. 옆으로 미는 것과 가장 헷갈리는 모양이다.
        picture.performTouchInput {
            pinch(center + Offset(-20f, 0f), center + Offset(-300f, 0f), center + Offset(20f, 0f), center + Offset(20f, 0f))
        }
        settle(1000)
        waitForPicture(2)
        val zoomed = look()
        assertFalse("확대된다", zoomed.sameAs(original))
        screenshot(activity, "73_history_zoomed")
        swipe(next = true)
        waitForPicture(2)
        assertFalse("넘기는 대신 확대한 그림이 움직인다", look().sameAs(zoomed))
        screenshot(activity, "74_history_zoomed_panned")
        compose.onRoot().performTouchInput { doubleClick(Offset(width * 0.5f, height * 0.3f)) }
        settle(1000)
        assertTrue("원래 크기로", look().sameAs(original))
        swipe(next = true)
        waitForPicture(1)
    }

    @Test fun `넘기다가 두 손가락을 대도 그림 사이에서 멈추지 않는다`() {
        openHistory(4)
        open(2)
        compose.onRoot().performTouchInput {
            down(0, Offset(width * 0.6f, height * 0.3f))
            repeat(5) { moveBy(0, Offset(-width * 0.05f, 0f)) }
            down(1, Offset(width * 0.7f, height * 0.3f))
            repeat(5) { moveBy(1, Offset(width * 0.03f, 0f)) }
            up(1)
            up(0)
        }
        settle(1000)
        waitForPicture(2)
        assertEquals(0f, compose.onNode(hasTestTag("detail") and placed).fetchSemanticsNode().positionInRoot.x)
    }

    @Test fun `화면을 다시 만들어도 넘겨 간 그림에 있다`() {
        openHistory(4)
        open(3)
        swipe(next = true)
        waitForPicture(2)
        compose.activityRule.scenario.recreate()
        settle()
        waitForPicture(2)
        back()
        waitFor("목록") { showsTag("thumb") }
    }
}
