package app.anima.phone

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import app.anima.phone.backend.OpenPose
import app.anima.phone.backend.isPose
import app.anima.phone.backend.readControl
import app.anima.phone.data.DraftStore
import app.anima.phone.gen.GenState
import app.anima.phone.ui.BodyPose
import app.anima.phone.ui.FlatPose
import app.anima.phone.ui.Lens
import app.anima.phone.ui.Spot
import java.io.File
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** 구도 제어에서 포즈를 만들어 쓸 때 */
@OptIn(ExperimentalTestApi::class)
abstract class PoseTest : PaintTest() {
    protected val editor get() = vm.posing.value!!
    protected fun open() {
        tap("makePose")
        waitFor("포즈 편집") { showsTag("poseBodyArea") }
        settle(600)
    }
    /** 3D 화면에서 관절이 보이는 곳 */
    protected fun jointSpot(person: Int, bone: String): Offset {
        val size = compose.onNodeWithTag("poseBodyArea").fetchSemanticsNode().size
        val pose = editor.body
        val s = minOf(size.width.toDouble() / pose.width, size.height.toDouble() / pose.height)
        val p = Lens(pose.camera, size.width / 2.0, size.height / 2.0, pose.height * s).project(pose.people[person].worldPosition(bone))!!
        return Offset(p[0].toFloat(), p[1].toFloat())
    }
    /** 2D 화면에서 관절이 보이는 곳 */
    protected fun flatSpot(person: Int, joint: Int): Offset {
        val size = compose.onNodeWithTag("poseFlat").fetchSemanticsNode().size
        val f = editor.flat
        val s = minOf(size.width.toDouble() / f.width, size.height.toDouble() / f.height)
        val q = f.people[person][joint]!!
        return Offset(((size.width - f.width * s) / 2 + q.x * s).toFloat(), ((size.height - f.height * s) / 2 + q.y * s).toFloat())
    }
    protected fun touchDrag(tag: String, from: Offset, by: Offset) {
        compose.onNodeWithTag(tag).performTouchInput {
            down(from)
            for (i in 1..10) moveTo(from + by * (i / 10f))
            up()
        }
        settle(300)
    }
    protected fun touch(tag: String, at: Offset) {
        compose.onNodeWithTag(tag).performTouchInput { down(at); up() }
        settle(300)
    }
    protected fun choose(tag: String, name: String) {
        compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag(tag))).performScrollTo().performClick()
        settle(300)
    }
}

@Config(qualifiers = "ko-w360dp-h780dp-xhdpi")
class PoseFlowTest : PoseTest() {
    @Test fun `그림 없이 포즈를 만들어 구도 제어에 쓴다`() {
        compose.onNodeWithTag("makePose").performScrollTo()
        screenshot(activity, "110_control_pose_entry")
        open()
        screenshot(activity, "111_pose_body")
        val before = editor.body.people[0].worldPosition("l_wrist")
        touch("poseBodyArea", jointSpot(0, "l_uparm"))
        assertEquals(BodyPose.Picked(0, "l_uparm"), editor.body.picked)
        screenshot(activity, "112_pose_picked")
        // 바깥 고리의 오른쪽을 위로 끌면 화면에서 시계 반대 방향으로 돈다: 몸 앞에서 보는 왼팔은 오른쪽에 있으니 팔이 올라간다
        val ring = minOf(compose.onNodeWithTag("poseBodyArea").fetchSemanticsNode().size.let { minOf(it.width, it.height) } * 0.17f, 84 * 2f).coerceAtLeast(48 * 2f) * 1.28f
        touchDrag("poseBodyArea", jointSpot(0, "l_uparm") + Offset(ring, 0f), Offset(0f, -ring))
        val raised = editor.body.people[0].worldPosition("l_wrist")
        assertTrue("손이 올라간다: ${before[1]} → ${raised[1]}", raised[1] > before[1] + 0.2)
        screenshot(activity, "113_pose_raised")
        tap("poseUndo")
        assertEquals(before[1], editor.body.people[0].worldPosition("l_wrist")[1], 1e-4)
        tap("poseRedo")
        assertEquals(raised[1], editor.body.people[0].worldPosition("l_wrist")[1], 1e-4)
        tap("poseUndo")
        touchDrag("poseBodyArea", jointSpot(0, "c_spine1") + Offset(ring * 1.6f, -ring * 2.2f), Offset(150f, 0f))
        assertNotEquals("빈 곳을 끌면 시점이 돈다", 0.0, editor.body.camera.pos[0], 0.05)
        tap("poseMirror")
        tap("poseAdd")
        assertEquals(2, editor.body.people.size)
        assertTrue("더한 사람은 바로 옮길 수 있다", editor.body.moving && shows("2번 사람, 가운데 네모"))
        screenshot(activity, "114_pose_two")
        editor.body.pick(null)
        settle()
        assertNull("여럿인데 고르지 않았으면 바꿀 사람이 없다", editor.body.body)
        tap("poseUse")
        waitFor("만들기 화면") { showsTag("controlMap") }
        val control = draft.control!!
        assertEquals("pose" to true, control.kind to control.image.isPose)
        assertEquals(draft, DraftStore(app).load())
        compose.onNodeWithTag("clearControl").performScrollTo()
        settle(500)
        screenshot(activity, "115_control_pose")
        // 다시 열면 만들던 포즈가 그대로 있다
        open()
        assertEquals(2, editor.body.people.size)
        touch("poseBodyArea", jointSpot(1, "r_lowleg"))
        tap("poseMore")
        screenshot(activity, "122_pose_more")
        tap("poseRemove")
        assertEquals(1, editor.body.people.size)
        compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertTrue(shows("고친 포즈를 버릴까요"))
        tapText("버리기")
        assertNull(vm.posing.value)
        assertEquals(control, draft.control)

        startGenerating()
        waitFor("시작") { app.controller.state.value is GenState.Running }
        assertEquals(control.image, request.control!!.image)
        finish()
    }

    @Test fun `2D 관절을 끌어 고치고 3D로 바꾼다`() {
        open()
        choose("poseKind", "2D 관절")
        waitFor("2D") { showsTag("poseFlat") }
        screenshot(activity, "116_pose_flat")
        val start = editor.flat.people[0][4]!!
        touchDrag("poseFlat", flatSpot(0, 4), Offset(-40f, -300f))
        assertTrue("오른쪽 손목만 움직인다", editor.flat.people[0][4]!!.y < start.y - 100 && editor.flat.people[0][3]!!.y > 0)
        assertEquals(setOf(Spot(0, 4)), editor.flat.picked)
        repeat(2) { compose.onNodeWithTag("poseFlat").performTouchInput { down(flatSpot(0, 16)); up(); advanceEventTime(80) } }
        settle()
        assertFalse("두 번 누르면 숨는다", editor.flat.people[0][16]!!.shown)
        screenshot(activity, "117_pose_flat_moved")
        // 고친 것을 두고 3D를 보려 하면 묻는다
        choose("poseKind", "3D 몸")
        screenshot(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, "123_pose_ask")
        tapText("그냥 3D 보기")
        assertTrue("3D는 그대로", showsTag("poseBodyArea") && editor.flatChanged && !editor.body.canUndo)
        choose("poseKind", "2D 관절")
        choose("poseKind", "3D 몸")
        compose.onNodeWithTag("askLift").performClick()
        waitFor("3D") { showsTag("poseBodyArea") && !editor.busy }
        settle(600)
        screenshot(activity, "118_pose_lifted")
        val body = editor.body.people[0]
        assertTrue("손목이 어깨 위", body.worldPosition("r_wrist")[1] > body.worldPosition("r_lowarm")[1])
        assertFalse(editor.flatChanged)
        // 앱이 뒤로 갔다 종료돼도 이어 간다
        vm.keepPainted()
        waitFor("사본") { File(app.filesDir, "pose_editing.json").exists() }
        tap("poseUse")
        waitFor("미리 보기") { showsTag("controlMap") }
        assertFalse(File(app.filesDir, "pose_editing.json").exists())
    }

    @Test fun `OpenPose 그림을 읽는다`() {
        open()
        choose("poseKind", "2D 관절")
        val drawn = FlatPose(600, 900).apply { addPerson(); scale(0.8) }.keypoints()
        val file = File(app.cacheDir, "openpose.png")
        Bitmap.createBitmap(OpenPose.draw(drawn, 600, 900), 600, 900, Bitmap.Config.ARGB_8888).run { file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) } }
        tap("poseMore")
        screenshot(activity, "124_pose_flat_more")
        tap("poseOpen")
        answerPicker(MediaStore.ACTION_PICK_IMAGES, Uri.fromFile(file))
        waitFor("두 사람") { editor.flat.people.size == 2 }
        tap("poseRemove")
        tap("poseRemove")
        tap("poseMore")
        tap("poseUndo")
        tap("poseMore")
        assertEquals(1, editor.flat.people.size)
        tap("poseOpen")
        answerPicker(MediaStore.ACTION_PICK_IMAGES, refImage)
        waitFor("알림") { shows("OpenPose 관절을 찾지 못했습니다") }
    }

    @Test fun `몰린 관절은 같은 곳을 다시 누르면 차례로 고른다`() {
        open()
        val at = jointSpot(0, "c_neck")
        val got = mutableListOf<String>()
        repeat(6) { i ->
            touch("poseBodyArea", at + Offset(i % 3f, 0f))
            got += editor.body.picked!!.bone
        }
        assertEquals("c_neck", got[0])
        assertTrue("빗장뼈도 고를 수 있다: $got", got.containsAll(listOf("l_clavicle", "r_clavicle")))
        assertTrue(shows("다시 누르면"))
        screenshot(activity, "125_pose_again")
        touch("poseBodyArea", jointSpot(0, "l_wrist"))
        assertEquals("l_wrist", editor.body.picked!!.bone)
    }

    @Test fun `크기를 바꿔도 사람이 잘리지 않게 다시 그린다`() {
        open()
        tap("poseUse")
        waitFor("넣기") { draft.control != null }
        for (size in listOf(android.util.Size(1344, 768), android.util.Size(416, 608), android.util.Size(1024, 1024))) {
            val picture = readControl(app, draft.control!!.image, size).picture
            assertEquals(size.width to size.height, picture.width to picture.height)
            val rows = (0 until size.height).filter { y -> (0 until size.width).any { x -> picture.getPixel(x, y) != Color.BLACK } }
            assertTrue("$size: ${rows.first()}~${rows.last()}", rows.first() > size.height * 0.02 && rows.last() < size.height * 0.98 && rows.size > size.height * 0.6)
        }
    }
}

/** DeX처럼 큰 창에서 마우스로 쓸 때 */
@OptIn(ExperimentalTestApi::class)
@Config(qualifiers = "ko-w1280dp-h800dp-land-mdpi-keysexposed-qwerty")
class PoseWideTest : PoseTest() {
    @Test fun `그림 자리에서 마우스로 고치고 바로 그린다`() {
        open()
        assertTrue("설정이 왼쪽에 그대로 있다", showsTag("form"))
        screenshot(activity, "119_pose_wide")
        val far = editor.body.camera.pos[2]
        compose.onNodeWithTag("poseBodyArea").performMouseInput { moveTo(center); scroll(-3f) }
        settle()
        assertTrue("휠로 다가간다", editor.body.camera.pos[2] < far)
        compose.onNodeWithTag("poseBodyArea").performMouseInput { moveTo(center); press(MouseButton.Secondary); moveBy(Offset(60f, 0f)); moveBy(Offset(10f, 0f)); release(MouseButton.Secondary) }
        settle()
        assertTrue("오른쪽 단추로 끌면 시점을 옮긴다", editor.body.camera.target[0] < -0.02)
        tap("poseResetView")
        choose("poseMode", "사람 옮기기")
        val from = jointSpot(0, "root")
        compose.onNodeWithTag("poseBodyArea").performMouseInput { moveTo(from); press(); moveTo(from + Offset(20f, 0f)); moveTo(from + Offset(80f, 0f)); release() }
        settle(300)
        assertEquals("가운데를 끌면 그만큼 따라온다", from.x + 80, jointSpot(0, "root").x, 1.5f)
        assertTrue("마우스에 맞는 안내", shows("오른쪽 단추"))
        screenshot(activity, "120_pose_wide_move")
        compose.onNodeWithTag("poseBodyArea").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        settle()
        assertEquals("Ctrl+Z", from.x, jointSpot(0, "root").x, 1.5f)

        // 편집기를 연 채 비율을 바꾸면 그림 칸도 바로 따라간다
        val square = editor.body.width to editor.body.height
        vm.setSize(android.util.Size(1344, 768))
        settle(600)
        assertEquals(1344 to 768, editor.body.width to editor.body.height)
        assertEquals(1344 to 768, editor.flat.width to editor.flat.height)
        screenshot(activity, "126_pose_wide_resized")
        vm.setSize(android.util.Size(square.first, square.second))
        settle()

        choose("poseKind", "2D 관절")
        // 빈 곳을 끌어 왼쪽 무릎과 발목을 고르고 함께 옮긴다
        val a = flatSpot(0, 12)
        val b = flatSpot(0, 13)
        compose.onNodeWithTag("poseFlat").performMouseInput { moveTo(a + Offset(-12f, -14f)); press(); moveTo(a + Offset(20f, 20f)); moveTo(b + Offset(30f, 14f)); release() }
        settle()
        assertEquals(setOf(Spot(0, 12), Spot(0, 13)), editor.flat.picked)
        val knee = editor.flat.people[0][12]!!
        val ankle = editor.flat.people[0][13]!!
        val at = flatSpot(0, 12)
        compose.onNodeWithTag("poseFlat").performMouseInput { moveTo(at); press(); moveTo(at + Offset(10f, 0f)); moveTo(at + Offset(40f, 0f)); release() }
        settle()
        assertEquals("함께 움직인다", editor.flat.people[0][12]!!.x - knee.x, editor.flat.people[0][13]!!.x - ankle.x, 1e-6)
        assertTrue(editor.flat.people[0][12]!!.x > knee.x + 10)
        screenshot(activity, "121_pose_wide_flat")

        // 고친 채로 생성을 누르면 2D에서 고친 포즈를 3D로 바꿔 쓴다
        startGenerating()
        waitFor("시작") { app.controller.state.value is GenState.Running }
        assertNull(vm.posing.value)
        assertNotNull(request.control)
        assertEquals("pose", request.control!!.kind)
        finish()
    }

    @Test fun `새 사람은 빈 자리에 놓이고 되돌릴 수 있다`() {
        val f = FlatPose(1344, 768)
        repeat(3) { f.addPerson() }
        assertFalse(f.crowded)
        val boxes = f.people.map { p -> p.filterNotNull().let { q -> q.minOf { it.x }..q.maxOf { it.x } } }.sortedBy { it.start }
        assertTrue("옆으로 겹치지 않는다: $boxes", boxes.zipWithNext().all { (a, b) -> a.endInclusive < b.start })
        repeat(3) { f.undo() }
        assertEquals(1, f.people.size)
        repeat(3) { f.redo() }
        assertEquals(4, f.people.size)
        f.grab(Spot(0, 0), whole = false)
        f.drag(5000.0, 0.0)
        assertEquals("그림 밖으로 나가지 않는다", 1344.0, f.people[0][0]!!.x, 1e-9)
        f.drop(keep = false)
        assertTrue(hypot(f.people[0][0]!!.x - 672, 0.0) < 1)
    }
}
