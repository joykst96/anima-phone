package app.anima.phone

import android.graphics.BitmapFactory
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.anima.phone.data.HistoryEntry
import app.anima.phone.data.ResultInfo
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** 이전 결과에서 여러 장을 골라 한꺼번에 저장하거나 지우기 */
class HistorySelectTest : AppTest() {
    /** 결과 네 장을 넣고 이전 결과를 연다. 화면에 보이는 순서(최근 것이 앞)로 돌려준다. */
    private fun openHistory(): List<HistoryEntry> {
        listOf("pc_boy", "pc_catmaid", "pc_knight", "pc_witch").forEachIndexed { i, name ->
            val image = BitmapFactory.decodeFile("src/debug/assets/fake/$name.png")
            runBlocking { app.history.add(image, ResultInfo(name, "", i.toLong(), "p", "빠르게", emptyList(), emptyList(), emptyMap())) }
        }
        tapText("이전 결과")
        waitFor("섬네일") { compose.onAllNodesWithTag("thumb").fetchSemanticsNodes().size == 4 }
        settle(500)
        return app.history.entries.value
    }

    private fun thumb(index: Int) = compose.onAllNodesWithTag("thumb")[index]
    private fun tap(index: Int) { thumb(index).performClick(); settle() }
    private fun hold(index: Int) { thumb(index).performTouchInput { longClick() }; settle() }
    private fun back() { activity.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }; settle() }
    private fun answerDialog(text: String) {
        compose.onNode(hasText(text) and hasAnyAncestor(isDialog())).performClick()
        settle()
    }

    @Test fun `길게 눌러 고르기 시작하고 고른 것만 갤러리에 저장한다`() {
        val entries = openHistory()
        hold(0)
        assertTrue(shows("1장 선택"))
        assertFalse("고르는 중에는 크게 보지 않는다", showsTag("detail"))
        tap(2)
        thumb(0).assertIsSelected()
        thumb(1).assertIsNotSelected()
        thumb(2).assertIsSelected()
        screenshot(activity, "70_history_pick")

        compose.onNodeWithTag("savePicked").performClick()
        waitFor("저장 알림") { shows("2장을 갤러리의 Anima 앨범에 저장했습니다") }
        val saved = gallery.items.values.toList()
        assertEquals(2, saved.size)
        assertArrayEquals("오래된 것부터", app.history.imageFile(entries[2].id).readBytes(), saved[0].file.readBytes())
        assertArrayEquals(app.history.imageFile(entries[0].id).readBytes(), saved[1].file.readBytes())
        assertTrue(saved.all { it.values.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 0 })
        assertEquals("앱 안의 것은 그대로", entries, app.history.entries.value)
        assertFalse("저장하면 고르기가 끝난다", showsTag("savePicked"))
    }

    @Test fun `고른 것만 물어본 뒤에 지운다`() {
        val entries = openHistory()
        tapText("선택")
        compose.onNodeWithTag("deletePicked").assertIsNotEnabled()
        compose.onNodeWithTag("savePicked").assertIsNotEnabled()
        tap(1)
        tap(2)
        tap(3)
        tap(2) // 다시 누르면 빠진다
        compose.onNodeWithTag("deletePicked").assertIsEnabled().performClick()
        settle()
        assertTrue(shows("그림 2장을 삭제할까요?"))
        answerDialog("그대로 두기")
        assertEquals(entries, app.history.entries.value)
        assertTrue("그만두어도 고른 것은 남는다", shows("2장 선택"))

        compose.onNodeWithTag("deletePicked").performClick()
        settle()
        answerDialog("삭제")
        waitFor("삭제 알림") { shows("2장을 삭제했습니다") }
        assertEquals(listOf(entries[0], entries[2]), app.history.entries.value)
        for (e in entries) assertEquals(e in app.history.entries.value, app.history.imageFile(e.id).exists())
        assertTrue(shows("이전 결과"))
    }

    @Test @Config(qualifiers = "ko-w360dp-h640dp-night") fun `모두 골라 지우면 빈 목록이 된다`() {
        openHistory()
        tapText("선택")
        tapText("모두 선택")
        assertTrue(shows("4장 선택"))
        screenshot(activity, "71_history_pick_all_360dp_dark")
        tapText("모두 해제")
        assertTrue(shows("그림 선택"))
        tapText("모두 선택")
        compose.onNodeWithTag("deletePicked").performClick()
        settle()
        answerDialog("삭제")
        waitFor("빈 목록 안내") { shows("만든 그림이 여기에 모입니다") }
        assertFalse(showsTag("deletePicked"))
        assertFalse(shows("선택"))
    }

    @Test fun `뒤로 가기는 고르기만 끝내고 한 번 더 누르면 나간다`() {
        openHistory()
        hold(1)
        back()
        assertFalse(showsTag("savePicked"))
        assertTrue("아직 이전 결과", showsTag("thumb"))
        hold(1)
        compose.onNodeWithContentDescription("선택 끝내기").performClick()
        settle()
        assertFalse(showsTag("savePicked"))
        tap(1)
        waitFor("다시 크게 보기") { showsTag("detail") }
        back()
        back()
        assertTrue("만들기 화면", showsTag("generate"))
    }

    @Test fun `일부를 저장하지 못하면 몇 장인지 알리고 나머지는 저장한다`() {
        val entries = openHistory()
        assertTrue(File(app.history.imageFile(entries[3].id).path).delete())
        tapText("선택")
        tapText("모두 선택")
        compose.onNodeWithTag("savePicked").performClick()
        waitFor("알림") { shows("4장 중 3장만 저장했습니다") }
        assertEquals("반쯤 만든 항목은 남기지 않는다", 3, gallery.items.size)
    }
}
