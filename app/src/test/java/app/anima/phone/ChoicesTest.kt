package app.anima.phone

import android.graphics.BitmapFactory
import android.util.Size
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.anima.phone.backend.FakeScenario
import app.anima.phone.gen.Connection
import app.anima.phone.gen.GenState
import app.anima.phone.gen.ImportState
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** 크기와 비율, 모델 판 고르기 */
class ChoicesTest : AppTest() {
    private val job get() = (app.controller.state.value as GenState.Running).job.request
    private val importing get() = app.importer.state.value as? ImportState.Running

    private fun tapIn(tag: String, text: String) {
        compose.onNode(hasText(text, substring = true) and hasAnyAncestor(hasTestTag(tag))).performScrollTo().performClick()
        settle()
    }
    private fun model(label: String) = tapIn("models", label)
    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        settle()
    }
    private fun ratio(name: String) = tap("ratio:$name")
    private fun group(name: String) {
        compose.onNode(hasText(name, substring = true)).performScrollTo().performClick()
        settle()
    }

    /** 알림 글은 화면 아래쪽 단추를 잠깐 가린다. 그 시간은 Compose의 시계로만 간다. */
    private fun messageGone(text: String) {
        waitFor("알림") { shows(text) }
        compose.mainClock.advanceTimeBy(12_000)
        settle()
        assertFalse(shows(text))
    }

    private fun boundsRatio(tag: String) = compose.onAllNodesWithTag(tag).onFirst().fetchSemanticsNode().size.let { it.width.toFloat() / it.height }
    private fun openLatest() {
        waitFor("결과 그림") { showsTag("result") }
        compose.onNodeWithTag("result").performScrollTo().performClick()
        settle()
        waitFor("한 장 보기") { showsTag("detail") }
    }

    @Test fun `묶음을 바꿔도 비율을 지키고 고른 크기로 그린다`() {
        compose.onNodeWithTag("ratio:1:1").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("size").assertTextContains("1024 × 1024")
        ratio("9:16")
        compose.onNodeWithTag("size").assertTextContains("768 × 1344")
        settle(500)
        screenshot(activity, "50_size")
        group("512급")
        compose.onNodeWithTag("size").assertTextContains("384 × 672")
        compose.onNodeWithTag("ratio:9:16").assertIsSelected()
        assertEquals(Size(384, 672), app.drafts.load().size)
        assertTrue("묶음마다의 시간", shows("1024급 (약 36초)") && shows("512급 (약 21초)"))
        startGenerating()
        assertTrue(shows("384 × 672"))
        assertEquals(Size(384, 672), job.size)
        waitFor("완성") { app.controller.state.value is GenState.Done }
        val entry = app.history.entries.value.first()
        assertEquals(384 to 672, entry.width to entry.height)
        assertEquals(384, BitmapFactory.decodeFile(app.history.imageFile(entry.id).path).width)
    }

    /** 그림 자리가 그림과 같은 비율이고, 한 화면보다 길지 않다. */
    private fun draws(name: String, size: Size, shot: String) {
        ratio(name)
        startGenerating()
        val want = size.width.toFloat() / size.height
        assertEquals("진행", want, boundsRatio("progress"), 0.02f)
        screenshot(activity, "${shot}_progress")
        waitFor("미리보기") { showsTag("preview") }
        assertEquals("미리보기", want, boundsRatio("preview"), 0.02f)
        waitFor("뒤쪽 스텝") { shows("그리는 중 7/8") }
        screenshot(activity, "${shot}_preview")
        waitFor("완성") { app.controller.state.value is GenState.Done }
        waitFor("결과") { showsTag("result") }
        assertEquals("결과", want, boundsRatio("result"), 0.02f)
        settle(500)
        screenshot(activity, "${shot}_result")
        val node = compose.onNodeWithTag("result").fetchSemanticsNode()
        assertEquals("스크롤에 가리지 않고 다 보인다", node.size.height.toFloat(), node.boundsInRoot.height, 2f)
        openLatest()
        settle(500)
        screenshot(activity, "${shot}_detail")
    }

    @Test fun `세로로 긴 그림이 잘리거나 찌그러지지 않는다`() = draws("9:16", Size(768, 1344), "51_tall")
    @Test fun `가로로 긴 그림이 잘리거나 찌그러지지 않는다`() = draws("16:9", Size(1344, 768), "52_wide")
    @Test @Config(qualifiers = "ko-w360dp-h780dp", fontScale = 1.5f) fun `좁고 글자가 큰 폰의 긴 그림`() = draws("9:16", Size(768, 1344), "53_tall_large_font")

    @Test fun `다른 판을 받고, 기본 판을 지워도 그린다`() {
        compose.onNodeWithTag("prompt").performScrollTo().performTextInput("a")
        model("터보 1.1 (없음)")
        assertTrue(shows("터보 1.1 모델이 아직 없습니다") && shows("다른 모델을 고르면 바로"))
        assertFalse("첫 판의 파일 이름을 대지 않는다", shows("빠진 파일"))
        compose.onNodeWithTag("generate").assertIsNotEnabled()
        assertTrue(shows("터보 1.1 모델을 받거나 다른 모델을 고르세요"))
        compose.onNodeWithTag("downloadChosen").performScrollTo().assertTextContains("모델 받기 (3.1GB)")
        settle(500)
        screenshot(activity, "54_model_section")
        tap("downloadChosen")
        assertTrue(shows("터보 1.1 모델 받는 중") && shows("터보 1.1 (받는 중)"))
        assertFalse(showsTag("deleteModel"))
        waitFor("다 받음") { showsTag("imported") }
        tapText("확인")
        compose.onNodeWithTag("generate").assertIsEnabled()

        model("터보 0.2")
        tap("deleteModel")
        assertTrue(shows("터보 0.2 모델을 지울까요?") && shows("저장 공간 3.1GB가 비워집니다"))
        tapText("그대로 두기")
        assertTrue(runBlocking { fake.capabilities().models.first().ready })
        tap("deleteModel")
        tapText("지우기")
        waitFor("지움") { shows("터보 0.2 (없음)") }
        waitFor("남은 판으로") { !showsTag("problem") }
        generateToEnd()
        val info = app.history.entries.value.first().info
        assertEquals("turbo-v1.1" to "터보 1.1", info.modelId to info.modelLabel)
        openLatest()
        assertTrue(shows("터보 1.1"))
    }

    @Test fun `처음 화면에서 어느 판을 받을지 고른다`() {
        choose(FakeScenario.MODEL_MISSING)
        waitFor("받기 단추") { showsTag("downloadModels") }
        model("터보 1.2b")
        compose.onNodeWithTag("downloadModels").performScrollTo().assertTextContains("모델 받기 (5.", substring = true)
        assertFalse("고르는 곳은 하나다", showsTag("downloadChosen") || compose.onAllNodesWithTag("models").fetchSemanticsNodes().size != 1)
        settle(500)
        screenshot(activity, "55_first_pick")
        tap("downloadModels")
        assertEquals("turbo-v1.2b", importing!!.modelId)
        waitFor("다 받음") { showsTag("imported") }
        startGenerating()
        assertEquals("turbo-v1.2b", job.modelId)
    }

    @Test fun `이어 받기는 판마다 따로 안다`() {
        model("터보 1.1")
        tap("downloadChosen")
        settle(20_000)
        app.importer.cancel()
        messageGone("모델 받기를 멈췄습니다")
        assertTrue(shows("이어 받기 (남은 2."))
        model("터보 1.2 (")
        compose.onNodeWithTag("downloadChosen").assertTextContains("모델 받기 (3.1GB)")
        assertFalse(shows("이어 받기") || showsTag("deleteModel"))
        tap("downloadChosen")
        settle(10_000)
        app.importer.cancel()
        messageGone("모델 받기를 멈췄습니다")
        val left = app.importer.unfinished.value
        assertEquals(setOf("turbo-v1.1", "turbo-v1.2"), left.keys)
        assertTrue(left.getValue("turbo-v1.1") < left.getValue("turbo-v1.2"))
        assertEquals(2, File(app.filesDir, "downloading").readLines().size)

        model("터보 1.1")
        waitFor("이어 받기") { shows("이어 받기 (남은 2.") }
        tap("deleteModel")
        assertTrue(shows("받던 터보 1.1 모델을 지울까요?"))
        tapText("지우기")
        waitFor("지움") { app.importer.unfinished.value.keys == setOf("turbo-v1.2") }
        model("터보 1.1")
        assertTrue(shows("모델 받기 (3.1GB)"))
    }

    @Test fun `받는 동안 다른 판을 골라 두었으면 실패를 따로 알린다`() {
        model("터보 1.1")
        tap("downloadChosen")
        settle(5000)
        model("터보 0.2")
        connect(app, Connection.MOBILE)
        waitFor("알림") { shows("모델을 다 받지 못했습니다. 와이파이가 끊겨") }
        assertFalse("쓸 수 있는 판의 자리는 가리지 않는다", showsTag("problem"))
    }

    private fun reuse() {
        openLatest()
        tapText("이 설정으로 만들기")
    }

    @Test fun `다시 쓰기는 크기와 판도 불러오고 없는 판이면 받게 한다`() {
        ratio("3:2")
        generateToEnd()
        val meta = File(app.filesDir, "history").listFiles { f -> f.extension == "json" }!!.single()
        fun rewrite(change: JSONObject.() -> Unit) {
            meta.writeText(JSONObject(meta.readText()).apply(change).toString())
            // 목록은 처음 켤 때만 읽으므로 있던 것을 비우고 다시 읽는다
            val png = app.history.imageFile(meta.nameWithoutExtension)
            val kept = listOf(meta, png, app.history.thumbFile(meta.nameWithoutExtension)).associateWith { it.readBytes() }
            runBlocking { app.history.delete(meta.nameWithoutExtension) }
            kept.forEach { (f, bytes) -> f.writeBytes(bytes) }
            runBlocking { app.history.load() }
            settle()
        }
        ratio("1:1")
        reuse()
        assertEquals(Size(1216, 832), app.drafts.load().size)
        assertEquals("turbo-v0.2", app.drafts.load().modelId)

        rewrite { put("modelId", "turbo-v9").put("modelLabel", "터보 9") }
        reuse()
        waitFor("알림") { shows("모델: 이제 쓸 수 없어 지금 설정을 그대로 둡니다") }
        assertEquals("turbo-v0.2", app.drafts.load().modelId)

        rewrite { put("modelId", "turbo-v1.2").put("modelLabel", "터보 1.2") }
        reuse()
        messageGone("터보 1.2 모델은 받아야 그릴 수 있습니다")
        compose.onNodeWithTag("generate").assertIsNotEnabled()
        assertTrue(showsTag("downloadModels"))
        model("터보 0.2")
        compose.onNodeWithTag("generate").assertIsEnabled()
        assertNull(importing)
    }
}
