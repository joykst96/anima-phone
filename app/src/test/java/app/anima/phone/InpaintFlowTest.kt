package app.anima.phone

import android.graphics.BitmapFactory
import android.provider.MediaStore
import android.util.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.Stage
import app.anima.phone.data.DraftStore
import app.anima.phone.gen.GenState
import app.anima.phone.ui.CapsState
import app.anima.phone.ui.InpaintTool
import app.anima.phone.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
abstract class PaintTest : AppTest() {
    protected val vm get() = ViewModelProvider(activity)[MainViewModel::class.java]
    protected val draft get() = vm.draft.value
    protected val request: GenRequest get() = (app.controller.state.value as GenState.Running).job.request

    protected fun tap(tag: String) {
        compose.onNodeWithTag(tag).run {
            if (compose.onAllNodes(hasTestTag(tag) and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) performScrollTo()
            performClick()
        }
        settle()
    }
    protected fun pickTool(name: String) {
        compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("tools"))).performClick()
        settle()
    }
    protected fun swipe(from: Offset, to: Offset) {
        compose.onNodeWithTag("paint").performTouchInput {
            down(Offset(width * from.x, height * from.y))
            for (i in 1..8) moveTo(Offset(width * (from.x + (to.x - from.x) * i / 8), height * (from.y + (to.y - from.y) * i / 8)))
            up()
        }
        settle()
    }
    protected fun waitEditor() = waitFor("칠하는 화면") { showsTag("paint") }
    protected fun finish() = waitFor("완성") { app.controller.state.value is GenState.Done }
}

/** 폰에서 구도 제어와 인페인트를 쓸 때 */
@Config(qualifiers = "ko-w360dp-h780dp-xhdpi")
class InpaintFlowTest : PaintTest() {
    @Test fun `만든 그림의 일부를 칠해 그곳만 다시 그린다`() {
        choose(FakeScenario.OLD_GRAPHS)
        generateToEnd()
        val first = (app.controller.state.value as GenState.Done).entry
        compose.onNodeWithTag("speed").performScrollTo().performClick() // SPEED를 꺼 두어도 인페인트를 하는 동안에는 켜진다
        settle()
        compose.onNodeWithTag("speed").assertIsOff()
        tap("inpaint")
        waitEditor()
        screenshot(activity, "90_inpaint_open")
        swipe(Offset(0.4f, 0.4f), Offset(0.6f, 0.5f))
        assertTrue(draft.inpaint!!.hasRegion)
        assertEquals(1f, draft.inpaint!!.strength)
        screenshot(activity, "91_inpaint_region")
        pickTool("펜")
        screenshot(activity, "92_inpaint_pen")
        pickTool("지우개")
        tap("undo")
        assertFalse(draft.inpaint!!.painted)
        tap("redo")
        assertTrue(draft.inpaint!!.painted)
        tap("inpaintDone")
        waitFor("만들기 화면") { showsTag("inpaintCard") }
        assertNotNull("칠한 것이 파일로 남는다", draft.inpaint!!.region)
        screenshot(activity, "93_inpaint_card")
        assertEquals(draft.copy(), DraftStore(app).load())
        compose.onNodeWithTag("speed").performScrollTo().assertIsOn().assertIsNotEnabled()
        screenshot(activity, "103_speed_locked")

        vm.fixSeed(first.info.seed + 1) // 시험용 그림은 시드로 고른다. 우연히 같은 그림이 나오지 않게 한다
        startGenerating("1girl, red ribbon")
        waitFor("시작") { app.controller.state.value is GenState.Running }
        val sent = request.inpaint!!
        assertEquals(Triple(16, 1f, false), Triple(sent.grow, sent.denoise, sent.sketch))
        assertNotNull(sent.region)
        assertNull(sent.pen)
        assertEquals("구도 제어와 인페인트를 넣을 수 있는 속도만", "sp8", request.planId)
        finish()
        val made = (app.controller.state.value as GenState.Done).entry
        fun pixels(id: String) = BitmapFactory.decodeFile(app.history.imageFile(id).path)
        val a = pixels(first.id)
        val b = pixels(made.id)
        assertEquals("칠하지 않은 곳은 그대로", a.getPixel(10, 10), b.getPixel(10, 10))
        var changed = 0
        for (x in 300..724 step 8) if (a.getPixel(x, 512) != b.getPixel(x, 512)) changed++
        assertTrue("칠한 곳은 바뀐다 $changed", changed > 5)
        assertTrue(app.history.beforeFile(made.id).exists())
        waitFor("결과") { showsTag("holdBefore") }
        compose.onNodeWithTag("holdBefore").performScrollTo().performTouchInput { down(center) }
        waitFor("고치기 전") { showsTag("before") }
        compose.onNodeWithTag("holdBefore").performTouchInput { up() }
        settle()
        assertFalse(showsTag("before"))
        screenshot(activity, "94_inpaint_result")

        compose.onNodeWithTag("result").performScrollTo().performClick()
        settle(1000)
        assertTrue(shows("디노이즈 1.0"))
        screenshot(activity, "95_inpaint_detail")
        tapText("이 설정으로 다시 만들기".takeIf { shows(it) } ?: R.string.reuse.let { activity.getString(it) })
        assertNull("다른 설정을 불러오면 인페인트를 끝낸다", draft.inpaint)
        compose.onNodeWithTag("speed").performScrollTo().assertIsEnabled()
    }

    @Test fun `두 손가락은 확대하고 그리던 획을 남기지 않는다`() {
        generateToEnd()
        tap("inpaint")
        waitEditor()
        compose.onNodeWithTag("paint").performTouchInput {
            down(0, center)
            moveTo(0, center + Offset(5f, 0f))
            down(1, center + Offset(100f, 0f))
            for (i in 1..5) moveTo(1, center + Offset(100f + 40 * i, 0f))
            up(1)
            moveTo(0, center + Offset(50f, 50f)) // 한 손가락이 남아도 칠하지 않는다
            up(0)
        }
        settle()
        assertFalse(draft.inpaint!!.painted)
        assertTrue("확대하면 되돌리는 단추가 나온다", showsTag("fit"))
        compose.onNodeWithTag("fit").performClick()
        settle()
        assertFalse(showsTag("fit"))
        assertFalse("단추를 눌러도 그 아래가 칠해지지 않는다", draft.inpaint!!.painted)
    }

    @Test fun `자동 선택으로 누른 물건이 마스크가 된다`() {
        generateToEnd()
        tap("inpaint")
        waitEditor()
        pickTool("자동 선택")
        waitFor("받기") { showsTag("objectDownload") }
        assertTrue(shows("받기 (166MB)"))
        screenshot(activity, "104_object_missing")
        fun press(x: Float, y: Float) { compose.onNodeWithTag("paint").performTouchInput { down(Offset(width * x, height * y)); up() }; settle() }
        press(0.5f, 0.5f)
        assertFalse("받기 전에는 아무 일도 없다", draft.inpaint!!.painted)
        compose.onNodeWithTag("objectDownload").performClick()
        waitFor("받는 중") { shows("자동 선택 모델 받는 중") }
        waitFor("읽는 중") { shows("그림 읽는 중") }
        press(0.5f, 0.5f)
        assertTrue(shows("다 읽으면"))
        screenshot(activity, "105_object_reading")
        waitFor("물건") { draft.inpaint!!.hasRegion }
        waitFor("후보") { shows("후보 2/3") }
        screenshot(activity, "106_object_found")
        press(0.5f, 0.5f)
        assertTrue(shows("후보 3/3"))
        // 끌면 그림을 옮길 뿐 고르지 않는다
        val edits = vm.editor.value!!.edits
        swipe(Offset(0.5f, 0.5f), Offset(0.6f, 0.6f))
        assertEquals(edits, vm.editor.value!!.edits)
        assertTrue(showsTag("fit"))
        // 다른 도구로 바꾸면 늦게 찾은 것은 칠하지 않는다
        compose.onNodeWithTag("fit").performClick()
        press(0.2f, 0.4f)
        pickTool("마스크")
        settle(2000)
        assertEquals(edits, vm.editor.value!!.edits)
        tap("inpaintDone")
        waitFor("카드") { showsTag("inpaintCard") }
        startGenerating()
        waitFor("시작") { app.controller.state.value is GenState.Running }
        assertNotNull(request.inpaint!!.region)
    }

    @Test fun `칠하지 않으면 생성할 수 없고 칠한 것을 버릴 때는 묻는다`() {
        compose.onNodeWithTag("prompt").performScrollTo().performTextReplacement("1girl")
        tap("sketch")
        waitEditor()
        assertFalse("스케치에는 마스크가 없어 자동 선택도 없다", shows("자동 선택"))
        compose.onNodeWithTag("inpaintDone").performClick()
        waitFor("카드") { showsTag("inpaintCard") }
        compose.onNodeWithTag("generate").assertIsNotEnabled()
        assertTrue(shows("빈 캔버스에 그리세요"))
        tap("openEditor")
        waitEditor()
        screenshot(activity, "96_sketch")
        swipe(Offset(0.2f, 0.5f), Offset(0.8f, 0.5f))
        assertEquals(0.8f, draft.inpaint!!.strength)
        activity.onBackPressedDispatcher.onBackPressed()
        waitFor("카드") { showsTag("inpaintCard") }
        compose.onNodeWithTag("generate").assertIsEnabled()
        // 다시 열면 그린 것이 그대로 있다
        tap("openEditor")
        waitEditor()
        assertTrue(vm.editor.value!!.hasPen)
        compose.onNodeWithTag("inpaintDone").performClick()
        waitFor("카드") { showsTag("inpaintCard") }
        tap("leaveInpaint")
        assertTrue(shows("칠한 것을 버릴까요"))
        tapText("그대로 두기")
        assertNotNull(draft.inpaint)
        tap("leaveInpaint")
        tapText("버리기")
        assertNull(draft.inpaint)
        // 윈도에서는 읽은 그림의 파일이 메모리 정리 전까지 잠겨 있어 못 지운다. 다음번에 지워지는지 본다
        waitFor("파일 정리") {
            System.gc()
            vm.clearControl()
            settle(100)
            File(app.filesDir, "refs").listFiles().orEmpty().isEmpty()
        }
    }

    @Test fun `LLLite를 받는 1024급 그래프가 있는 모델에서는 SPEED를 끄고도 인페인트와 구도 제어를 쓴다`() {
        generateToEnd()
        vm.setSparse(true)
        tap("inpaint")
        waitEditor()
        swipe(Offset(0.4f, 0.4f), Offset(0.6f, 0.5f))
        tap("inpaintDone")
        waitFor("만들기 화면") { showsTag("inpaintCard") }
        compose.onNodeWithTag("speed").performScrollTo().assertIsOn()
        compose.onNodeWithTag("sparse").performScrollTo().assertIsOn().assertIsEnabled()
        tap("speed")
        compose.onNodeWithTag("speed").assertIsOff()
        compose.onNodeWithTag("sparse").performScrollTo().assertIsOff().assertIsNotEnabled()
        screenshot(activity, "122_speed_off_guided")
        startGenerating("1girl, red ribbon")
        waitFor("시작") { app.controller.state.value is GenState.Running }
        assertEquals("full8" to false, request.planId to request.sparse)
        assertNotNull(request.inpaint)
        finish()
        vm.inpaint(MainViewModel.InpaintStart.Leave)
        vm.answerDiscard(true)
        settle()
        compose.onNodeWithTag("sparse").performScrollTo().assertIsOn().assertIsEnabled()
    }

    @Test fun `다른 그림은 비율이 가까운 크기로 잘라 고친다`() {
        tap("pickInpaint")
        answerPicker(MediaStore.ACTION_PICK_IMAGES, refImage)
        waitEditor()
        val size = BitmapFactory.decodeFile("src/debug/assets/fake/pc_boy.png").run { Size(width, height) }
        assertTrue("$size → ${draft.size}", draft.size in vm.caps.value.let { (it as CapsState.Ready).caps.sizes })
        assertEquals(draft.size, draft.inpaint!!.size)
    }

    @Test fun `구도 제어 그림을 넣고 종류와 강도를 골라 그린다`() {
        compose.onNodeWithTag("pickControl").performScrollTo()
        screenshot(activity, "97_control_empty")
        tap("pickControl")
        answerPicker(MediaStore.ACTION_PICK_IMAGES, refImage)
        waitFor("불러오면 크기 조절") { showsTag("resizeFrame") }
        assertFalse("비율이 같으면 여백이 생길 수 없다", showsTag("resizeKind"))
        compose.onNodeWithTag("resizeUse").performClick()
        waitFor("미리 보기") { showsTag("controlMap") }
        compose.onNodeWithTag("clearControl").performScrollTo()
        screenshot(activity, "98_control_gray")
        compose.onNode(hasText("선화")).performScrollTo().performClick()
        settle()
        waitFor("선화") { showsTag("controlMap") }
        settle(1000)
        compose.onNodeWithTag("clearControl").performScrollTo()
        screenshot(activity, "99_control_line")
        assertEquals("line", draft.control!!.kind)
        compose.onNode(hasText("3:2")).performScrollTo().performClick()
        settle(1000)
        tap("resize")
        waitFor("크기 조절") { showsTag("resizeFrame") }
        compose.onNodeWithTag("resizeFrame").performTouchInput { down(center); repeat(8) { moveBy(Offset(0f, -height * 0.05f)) }; up() }
        settle()
        screenshot(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, "99b_resize_crop")
        compose.onNodeWithTag("resizeUse").performClick()
        settle()
        assertTrue("위로 끌면 아래쪽이 남는다: ${draft.control!!.place}", draft.control!!.place.run { y > 0.6f && zoom == 1f })
        tap("resize")
        waitFor("크기 조절") { showsTag("resizeFrame") }
        compose.onNode(hasText("여백 넣기")).performClick()
        settle()
        screenshot(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, "99c_resize_margins")
        compose.onNodeWithTag("resizeFrame").performMouseInput { moveTo(center); scroll(-1f) }
        settle()
        compose.onNodeWithTag("resizeUse").performClick()
        settle()
        assertTrue("바퀴를 올리면 커진다: ${draft.control!!.place}", draft.control!!.place.zoom in 0.1f..0.9f)
        waitFor("여백") { showsTag("controlMap") }
        settle(1000)
        compose.onNodeWithTag("clearControl").performScrollTo()
        screenshot(activity, "99d_resize_done")
        assertEquals(draft, DraftStore(app).load())
        startGenerating()
        waitFor("시작") { app.controller.state.value is GenState.Running }
        assertEquals("line" to 1f, request.control!!.let { it.kind to it.strength })
        assertEquals(draft.control!!.place, request.control!!.place)
        finish()
        val info = app.history.entries.value.first().info
        assertTrue("구도 그림을 읽는 단계가 있다", Stage.GUIDE in info.timings)
        assertEquals("line", info.control!!.kind)
        waitFor("결과") { showsTag("result") }
        // 인페인트를 하는 동안에는 쉬고, 끄면 보내지 않는다
        tap("inpaint")
        waitEditor()
        swipe(Offset(0.4f, 0.4f), Offset(0.6f, 0.5f))
        compose.onNodeWithTag("inpaintDone").performClick()
        waitFor("카드") { showsTag("inpaintCard") }
        assertTrue(shows("하는 동안에는 쓰지 않습니다"))
        startGenerating()
        waitFor("시작") { app.controller.state.value is GenState.Running }
        assertNull(request.control)
        assertNotNull(request.inpaint)
    }
}

/** DeX처럼 큰 창에서 키보드와 마우스로 쓸 때 */
@OptIn(ExperimentalTestApi::class)
@Config(qualifiers = "ko-w1280dp-h800dp-land-mdpi-keysexposed-qwerty")
class InpaintWideTest : PaintTest() {
    @Test fun `그림 자리에서 칠하고 왼쪽 단추로 바로 그린다`() {
        generateToEnd()
        tap("inpaint")
        waitEditor()
        val paint = compose.onNodeWithTag("paint")
        assertTrue("설정이 왼쪽에 그대로 있다", showsTag("form") && paint.getUnclippedBoundsInRoot().left >= 420.dp)
        assertTrue(compose.onNodeWithTag("inpaintTools").getUnclippedBoundsInRoot().left >= paint.getUnclippedBoundsInRoot().right)
        compose.onNodeWithTag("generate").assertIsNotEnabled()
        paint.performMouseInput {
            moveTo(Offset(width * 0.45f, height * 0.4f)); press()
            for (i in 1..6) moveTo(Offset(width * (0.45f + 0.02f * i), height * 0.45f))
            release()
        }
        settle()
        assertTrue(draft.inpaint!!.hasRegion)
        // 오른쪽 단추로 끌면 옮기고, 휠은 확대한다
        val edits = vm.editor.value!!.edits
        paint.performMouseInput {
            press(MouseButton.Secondary); moveBy(Offset(30f, 10f)); release(MouseButton.Secondary)
            scroll(-2f)
        }
        settle()
        assertEquals(edits, vm.editor.value!!.edits)
        paint.performKeyInput { pressKey(Key.O) }
        settle()
        assertEquals(InpaintTool.OBJECT, vm.editor.value!!.tool)
        screenshot(activity, "107_wide_object")
        paint.performKeyInput { pressKey(Key.P) }
        paint.performKeyInput { pressKey(Key.RightBracket) }
        settle()
        assertEquals(24f * 1.2f, vm.editor.value!!.penWidth, 0.01f)
        paint.performMouseInput { moveTo(center); press(); moveBy(Offset(60f, 40f)); release() }
        settle()
        assertTrue(draft.inpaint!!.hasPen)
        screenshot(activity, "100_wide_inpaint")
        paint.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        settle()
        assertFalse(draft.inpaint!!.hasPen)
        // 프롬프트를 쓰는 동안에는 글자가 도구를 바꾸지 않는다
        compose.onNodeWithTag("prompt").performClick()
        compose.onNodeWithTag("prompt").performKeyInput { pressKey(Key.B) }
        settle()
        assertEquals(InpaintTool.PEN, vm.editor.value!!.tool)
        compose.onNodeWithTag("generate").performClick()
        waitFor("시작") { app.controller.state.value is GenState.Running }
        assertNotNull(request.inpaint!!.region)
        assertNull(vm.editor.value)
        finish()
        waitFor("결과") { showsTag("result") }
        settle(1000)
        screenshot(activity, "101_wide_inpaint_result")
    }
}
