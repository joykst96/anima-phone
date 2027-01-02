package app.anima.phone.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.anima.phone.R
import app.anima.phone.backend.PoseRender
import app.anima.phone.backend.PoseSkeleton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

// 구도 제어에 쓸 포즈를 만드는 화면. 폰에서는 화면을 다 쓰고, 넓은 창에서는 그림 자리를 대신한다.

@Composable
fun PoseScreen(vm: MainViewModel, editor: PoseEditor) {
    val more = rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar(
            stringResource(R.string.pose_edit), vm::leavePose,
            action = { TextAction(stringResource(R.string.pose_use), vm::usePose, Modifier.padding(end = 12.dp).testTag("poseUse")) },
        )
        Canvas(editor, Modifier.weight(1f).fillMaxWidth())
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            // 2D와 3D를 오가도 그림 자리가 움직이지 않게 높이를 맞춘다
            Column(Modifier.fillMaxWidth().navigationBarsPadding().height(256.dp).verticalScroll(rememberScrollState()).padding(16.dp, 10.dp).pageWidth().testTag("poseTools")) {
                Options(vm, editor, more)
            }
        }
    }
    Dialogs(vm, editor)
}

/** 넓은 창의 그림 자리. 왼쪽이 그림, 오른쪽이 도구 */
@Composable
fun PoseStage(vm: MainViewModel, editor: PoseEditor, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
        Canvas(editor, Modifier.weight(1f).fillMaxHeight().clip(MaterialTheme.shapes.small))
        Column(Modifier.width(264.dp).fillMaxHeight()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("poseTools")) { Options(vm, editor) }
            Spacer(Modifier.height(8.dp))
            PrimaryButton(stringResource(R.string.pose_use), vm::usePose, Modifier.testTag("poseUse"), enabled = !editor.busy)
            TextAction(stringResource(R.string.cancel), vm::leavePose, Modifier.testTag("poseCancel"))
        }
    }
    Dialogs(vm, editor)
}

@Composable
private fun Dialogs(vm: MainViewModel, editor: PoseEditor) {
    if (editor.asking) AlertDialog(
        onDismissRequest = { editor.asking = false },
        title = { Text(stringResource(R.string.pose_lift_ask)) },
        text = { Text(stringResource(R.string.pose_lift_text)) },
        confirmButton = { TextButton({ editor.asking = false; vm.liftPose() }, Modifier.testTag("askLift")) { Text(stringResource(R.string.pose_lift)) } },
        dismissButton = { TextButton({ editor.asking = false; editor.onFlat = false }, Modifier.testTag("askKeep")) { Text(stringResource(R.string.pose_lift_no)) } },
    )
    if (!vm.leavingPose) return
    AlertDialog(
        onDismissRequest = { vm.answerLeavePose(false) },
        title = { Text(stringResource(R.string.pose_discard_ask)) },
        text = { Text(stringResource(R.string.pose_discard_text)) },
        confirmButton = { TextButton({ vm.answerLeavePose(true) }) { Text(stringResource(R.string.discard), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ vm.answerLeavePose(false) }) { Text(stringResource(R.string.keep)) } },
    )
}

@Composable
private fun Canvas(editor: PoseEditor, modifier: Modifier) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(editor, editor.onFlat) { focus.requestFocus() }
    fun key(e: KeyEvent): Boolean {
        val redo = e.key == Key.Y || e.key == Key.Z && e.isShiftPressed
        if (!e.isCtrlPressed || !redo && e.key != Key.Z) return false
        if (e.type == KeyEventType.KeyDown) if (redo) editor.redo() else editor.undo()
        return true
    }
    val keys = modifier.onKeyEvent(::key).focusRequester(focus).focusable().pointerInput(editor) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).let { e ->
                editor.mouse = e.changes.first().type == PointerType.Mouse
                if (e.type == PointerEventType.Press) focus.requestFocus()
            }
        }
    }
    if (editor.onFlat) FlatCanvas(editor, keys) else BodyCanvas(editor.body, keys)
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

@Composable
private fun Act(name: Int, tag: String, enabled: Boolean = true, onClick: () -> Unit) =
    TextAction(stringResource(name), { if (enabled) onClick() }, Modifier.testTag(tag).alpha(if (enabled) 1f else 0.38f))

@Composable
private fun bodyName(id: String) = when (id) {
    "female" -> stringResource(R.string.pose_female)
    "male" -> stringResource(R.string.pose_male)
    "child" -> stringResource(R.string.pose_child)
    else -> stringResource(R.string.pose_plain)
}

@Composable
private fun Options(vm: MainViewModel, editor: PoseEditor, more: MutableState<Boolean>? = null) {
    Segments(listOf(false, true), editor.onFlat, { stringResource(if (it) R.string.pose_flat else R.string.pose_body) }, Modifier.fillMaxWidth().testTag("poseKind"), editor::show)
    Spacer(Modifier.height(8.dp))
    if (editor.onFlat) FlatOptions(vm, editor, more) else BodyOptions(editor, more)
}

/** 도구 세 개씩 한 줄. 폭을 똑같이 나눠 단추가 늘 같은 자리에 있다 */
@Composable
private fun Three(vararg cells: @Composable () -> Unit) = cells.toList().chunked(3).forEach { row ->
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        repeat(3) { i -> Box(Modifier.weight(1f)) { row.getOrNull(i)?.invoke() } }
    }
}

@Composable
private fun MoreButton(more: MutableState<Boolean>?) {
    if (more != null) Act(if (more.value) R.string.pose_less else R.string.pose_more, "poseMore") { more.value = !more.value }
}

/** [number]번째 사람임을 앞에 적는다. 혼자면 적지 않는다 */
@Composable
private fun whose(number: Int, people: Int, text: String) = if (people > 1) stringResource(R.string.pose_whose, number + 1, text) else text

/** [more] = null이면 모두 펼친다(넓은 창). 폰에서는 자주 쓰는 두 줄만 보이고 나머지는 더보기로 바꿔 본다 */
@Composable
private fun BodyOptions(editor: PoseEditor, more: MutableState<Boolean>?) {
    val pose = editor.body
    val picked = pose.picked
    val undo = @Composable { Act(R.string.undo, "poseUndo", pose.canUndo, pose::undo) }
    val redo = @Composable { Act(R.string.redo, "poseRedo", pose.canRedo, pose::redo) }
    val view = @Composable { Act(R.string.pose_reset_view, "poseResetView", onClick = pose::resetView) }
    val add = @Composable { Act(R.string.pose_add, "poseAdd", onClick = pose::addPerson) }
    val mirror = @Composable { Act(R.string.pose_mirror, "poseMirror", pose.body != null, pose::mirror) }
    val reset = @Composable { Act(R.string.pose_reset, "poseReset", pose.body != null, pose::resetPose) }
    val remove = @Composable { Act(R.string.pose_remove, "poseRemove", pose.body != null, pose::removePerson) }
    if (more?.value != true) {
        Segments(listOf(false, true), pose.moving, { stringResource(if (it) R.string.pose_move else R.string.pose_turn) }, Modifier.fillMaxWidth().testTag("poseMode"), pose::choose)
        Hint(
            when {
                pose.people.isEmpty() -> stringResource(R.string.pose_add_someone)
                picked == null -> stringResource(if (pose.moving) R.string.pose_pick_person else R.string.pose_pick_joint)
                pose.moving -> whose(picked.person, pose.people.size, stringResource(R.string.pose_drag_arrow))
                else -> whose(picked.person, pose.people.size, stringResource(if (pose.crowded) R.string.pose_pick_next else R.string.pose_drag_ring, stringArrayResource(R.array.pose_bones)[BodyPose.BONES.indexOf(picked.bone)]))
            },
            if (editor.mouse) R.string.pose_view_mouse else R.string.pose_view_hint,
        )
        if (more != null) return Three(undo, redo, view, add, mirror, { MoreButton(more) })
    }
    if (more == null) Three(undo, redo, view, add, mirror, reset, remove)
    Segments(pose.bodies, pose.body, { bodyName(it) }, Modifier.fillMaxWidth().testTag("poseBody"), pose::setBody)
    val name = stringResource(R.string.pose_fov)
    ValueSlider(name, pose.camera.fov.toFloat(), 10f..90f, 1f, { "${it.roundToInt()}°" }, name) { pose.setFov(it.roundToInt().toDouble()) }
    if (more != null) Three(reset, remove, { MoreButton(more) })
}

/** 고른 것과 다음에 할 일 한 줄, 화면을 다루는 법 한 줄. 글이 바뀌어도 아래 단추가 움직이지 않게 두 줄 높이를 지킨다 */
@Composable
private fun Hint(text: String, second: Int? = null) = Column(Modifier.padding(vertical = 6.dp).heightIn(min = 36.dp).testTag("poseHint")) {
    Note(text)
    if (second != null) Note(stringResource(second))
}

@Composable
private fun FlatOptions(vm: MainViewModel, editor: PoseEditor, more: MutableState<Boolean>?) {
    val flat = editor.flat
    val openPose = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::openOpenPose) }
    val under = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::setUnder) }
    val pictures = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val undo = @Composable { Act(R.string.undo, "poseUndo", flat.canUndo, flat::undo) }
    val redo = @Composable { Act(R.string.redo, "poseRedo", flat.canRedo, flat::redo) }
    val hides = flat.picked.isEmpty() || flat.picked.any { flat.people[it.person][it.joint]!!.shown }
    val hide = @Composable { Act(if (hides) R.string.pose_hide else R.string.pose_show, "poseHide", flat.picked.isNotEmpty()) { flat.toggleShown() } }
    val bigger = @Composable { Act(R.string.pose_bigger, "poseBigger", flat.selected >= 0) { flat.scale(1.1) } }
    val smaller = @Composable { Act(R.string.pose_smaller, "poseSmaller", flat.selected >= 0) { flat.scale(1 / 1.1) } }
    val add = @Composable { Act(R.string.pose_add, "poseAdd", onClick = flat::addPerson) }
    val remove = @Composable { Act(R.string.pose_remove, "poseRemove", flat.target >= 0, flat::removePerson) }
    val reset = @Composable { Act(R.string.pose_start_over, "poseReset", onClick = flat::reset) }
    if (more?.value != true) {
        PrimaryButton(stringResource(if (editor.busy) R.string.pose_lifting else R.string.pose_lift), vm::liftPose, Modifier.testTag("poseLift"), enabled = !editor.busy && flat.people.isNotEmpty())
        val one = flat.picked.singleOrNull()
        Hint(
            when {
                flat.crowded -> stringResource(R.string.pose_crowded)
                one != null -> whose(one.person, flat.people.size, stringResource(R.string.pose_joint_picked, stringArrayResource(R.array.pose_joints)[one.joint]))
                flat.picked.isNotEmpty() -> stringResource(R.string.pose_joints_picked, flat.picked.size)
                !editor.flatChanged -> stringResource(R.string.pose_flat_apart)
                else -> stringResource(R.string.pose_flat_hint)
            },
        )
        if (more != null) return Three(undo, redo, hide, bigger, smaller, { MoreButton(more) })
    }
    if (more == null) Three(undo, redo, hide, bigger, smaller)
    Three(add, remove, reset)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
        Act(R.string.pose_open, "poseOpen") { openPose.launch(pictures) }
        if (editor.under == null) Act(R.string.pose_under, "poseUnder") { under.launch(pictures) } else Act(R.string.pose_under_remove, "poseUnderRemove") { editor.under = null }
    }
    if (editor.under != null) stringResource(R.string.pose_under_strength).let { ValueSlider(it, editor.underAlpha, 0.1f..1f, 0.05f, { v -> "${(v * 100).roundToInt()}%" }, it, live = true) { v -> editor.underAlpha = v } }
    Segments(listOf("female", "male", "child"), flat.body, { bodyName(it) }, Modifier.fillMaxWidth().testTag("poseBody")) { flat.body = it }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Note(stringResource(R.string.pose_body_hint), Modifier.weight(1f).padding(top = 4.dp))
        MoreButton(more)
    }
}

private enum class Touch { NONE, WAIT, DRAG, BOX, PAN, IGNORE }

/** 손가락은 마우스보다 넓게 짚는다 */
private fun PointerInputScope.reach(type: PointerType, finger: Float, mouse: Float) = (if (type == PointerType.Mouse) mouse else finger).dp.toPx()

@Composable
private fun FitButton(shown: Boolean, modifier: Modifier, onClick: () -> Unit) {
    if (shown) Box(modifier.padding(8.dp).background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f), MaterialTheme.shapes.small).padding(horizontal = 14.dp)) {
        TextAction(stringResource(R.string.zoom_fit), onClick, Modifier.testTag("fit"))
    }
}

// ───── 2D ─────

/** 관절을 끌면 그 관절, 뼈를 끌면 사람 전체가 움직인다. 빈 곳을 끌면 상자로 고르고, 두 손가락이나 휠로 확대한다 */
@Composable
private fun FlatCanvas(editor: PoseEditor, modifier: Modifier) {
    val flat = editor.flat
    var area by remember { mutableStateOf(IntSize.Zero) }
    var moved by remember(editor, flat.width, flat.height) { mutableStateOf<View?>(null) }
    var box by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    fun fit(): View {
        val scale = minOf(area.width.toFloat() / flat.width, area.height.toFloat() / flat.height).coerceAtLeast(0.01f)
        return View(scale, Offset((area.width - flat.width * scale) / 2, (area.height - flat.height * scale) / 2))
    }
    fun view() = moved ?: fit()
    val name = stringResource(R.string.pose_flat_area)
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest).clipToBounds().onSizeChanged { area = it }
            .semantics { contentDescription = name }.testTag("poseFlat")
            .onWheel { e, delta -> moved = view().zoomed(1.15f.pow(-delta.y), e.changes.first().position, fit().scale); true }
            .pointerInput(editor) {
                awaitPointerEventScope {
                    var now = Touch.NONE
                    var from = Offset.Zero
                    var at: Spot? = null
                    var lastTap: Pair<Spot, Long>? = null
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Scroll) continue
                        val first = e.changes.first()
                        val fingers = e.changes.count { it.pressed }
                        when {
                            fingers == 0 -> {
                                if (now == Touch.DRAG) flat.drop()
                                if (now == Touch.WAIT) { // 끌지 않고 뗐다
                                    flat.drop()
                                    val tapped = at
                                    if (tapped == null) flat.pickNone()
                                    else if (tapped.joint >= 0 && lastTap?.first == tapped && first.uptimeMillis - lastTap.second < viewConfiguration.doubleTapTimeoutMillis) {
                                        flat.toggleShown(setOf(tapped))
                                        lastTap = null
                                    } else lastTap = tapped.let { it to first.uptimeMillis }
                                }
                                box?.takeIf { now == Touch.BOX }?.let { (a, b) ->
                                    val p = view().toImage(a)
                                    val q = view().toImage(b)
                                    flat.pickIn(p.x.toDouble(), p.y.toDouble(), q.x.toDouble(), q.y.toDouble(), e.keyboardModifiers.isShiftPressed)
                                }
                                box = null
                                now = Touch.NONE
                            }
                            fingers > 1 -> {
                                flat.drop(keep = false)
                                box = null
                                now = Touch.PAN
                                moved = pinched(e, view(), fit().scale)
                            }
                            now == Touch.NONE -> if (first.isConsumed) now = Touch.IGNORE else {
                                from = first.position
                                if (e.buttons.isSecondaryPressed || e.buttons.isTertiaryPressed) now = Touch.PAN else {
                                    val p = view().toImage(from)
                                    at = flat.jointAt(p.x.toDouble(), p.y.toDouble(), (reach(first.type, 22f, 10f) / view().scale).toDouble())
                                        ?: flat.boneAt(p.x.toDouble(), p.y.toDouble(), (reach(first.type, 14f, 6f) / view().scale).toDouble())
                                    at?.let { flat.grab(it, whole = e.keyboardModifiers.isShiftPressed) }
                                    now = Touch.WAIT
                                }
                            }
                            now == Touch.PAN -> moved = view().let { it.copy(offset = it.offset + e.calculatePan()) }
                            now == Touch.WAIT || now == Touch.DRAG || now == Touch.BOX -> {
                                val d = first.position - from
                                if (now == Touch.WAIT && d.getDistance() > reach(first.type, 6f, 2f)) now = if (at != null) Touch.DRAG else Touch.BOX
                                if (now == Touch.DRAG) flat.drag((d.x / view().scale).toDouble(), (d.y / view().scale).toDouble())
                                if (now == Touch.BOX) box = from to first.position
                            }
                        }
                        if (now != Touch.IGNORE) e.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        val smooth = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
        Box(Modifier.fillMaxSize().drawBehind {
            if (area == IntSize.Zero) return@drawBehind
            val v = view()
            drawRect(Color.Black, v.offset, Size(flat.width * v.scale, flat.height * v.scale))
            editor.under?.let { u ->
                val s = minOf(flat.width.toFloat() / u.width, flat.height.toFloat() / u.height) * v.scale
                val m = Matrix().apply { setScale(s, s); postTranslate(v.offset.x + (flat.width * v.scale - u.width * s) / 2, v.offset.y + (flat.height * v.scale - u.height * s) / 2) }
                smooth.alpha = (editor.underAlpha * 255).roundToInt()
                drawIntoCanvas { it.nativeCanvas.drawBitmap(u, m, smooth) }
            }
            drawFigures(flat, v)
            box?.let { (a, b) ->
                drawRect(Color.White, Offset(minOf(a.x, b.x), minOf(a.y, b.y)), Size(abs(a.x - b.x), abs(a.y - b.y)), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
            }
        })
        FitButton(moved != null, Modifier.align(Alignment.BottomEnd)) { moved = null }
    }
}

/** 두 손가락으로 벌리고 옮긴 뒤의 자리 */
private fun pinched(e: PointerEvent, view: View, fit: Float): View {
    val centroid = e.calculateCentroid(useCurrent = false)
    if (centroid == Offset.Unspecified) return view
    return view.zoomed(e.calculateZoom(), centroid, fit).let { it.copy(offset = it.offset + e.calculatePan()) }
}

private fun DrawScope.drawFigures(flat: FlatPose, v: View) {
    fun at(q: Joint) = Offset(q.x.toFloat(), q.y.toFloat()) * v.scale + v.offset
    val stick = maxOf(2.dp.toPx(), 8 * v.scale)
    val dot = maxOf(4.dp.toPx(), 4 * v.scale)
    fun dim(i: Int) = if (flat.selected >= 0 && i != flat.selected) 0.55f else 1f
    val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
    flat.people.forEachIndexed { i, p ->
        PoseSkeleton.LIMBS.forEachIndexed { k, (a, b) ->
            val from = p[a]
            val to = p[b]
            if (from == null || to == null) return@forEachIndexed
            if (from.shown && to.shown) {
                val c = Color(PoseSkeleton.COLORS[k])
                drawLine(Color(c.red * 0.6f, c.green * 0.6f, c.blue * 0.6f, dim(i)), at(from), at(to), stick, StrokeCap.Round)
            } else drawLine(Color(0x73808080), at(from), at(to), 1.dp.toPx(), pathEffect = dash)
        }
    }
    flat.people.forEachIndexed { i, p ->
        p.forEachIndexed { k, q ->
            if (q == null) return@forEachIndexed
            if (Spot(i, k) in flat.picked) drawCircle(Color.White, dot + 4.dp.toPx(), at(q), style = Stroke(2.dp.toPx()))
            if (!q.shown) return@forEachIndexed drawCircle(Color(0xCCA0A0A0), dot, at(q), style = Stroke(1.5.dp.toPx()))
            drawCircle(Color(PoseSkeleton.COLORS[k]).copy(alpha = dim(i)), dot, at(q))
            if (i == flat.selected) drawCircle(Color(0xE6FFFFFF), dot, at(q), style = Stroke(1.dp.toPx()))
        }
    }
}

// ───── 3D ─────

private val AXES = listOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0))
private val AXIS_COLORS = listOf(Color(0xFFFF5A5A), Color(0xFF6BE36B), Color(0xFF6AA0FF))
/** 고리 번호 3 = 화면을 보는 축, 화살표 번호 3 = 화면과 나란한 면 */
private const val FACING = 3

private fun DoubleArray.offset() = Offset(this[0].toFloat(), this[1].toFloat())
private fun segmentDistance(p: Offset, a: Offset, b: Offset): Float {
    val v = b - a
    val t = (((p.x - a.x) * v.x + (p.y - a.y) * v.y) / (v.x * v.x + v.y * v.y).coerceAtLeast(1e-6f)).coerceIn(0f, 1f)
    return (p - a - v * t).getDistance()
}

/**
 * 고른 관절에 붙는 손잡이. 돌릴 때는 그 관절의 축을 도는 고리 셋과 화면을 보는 축의 바깥 고리 하나, 옮길 때는 화살표 셋과 가운데 네모.
 * 크기는 멀리 있어도 화면에서 늘 같다([size] 화소)
 */
private class Gizmo(val lens: Lens, val center: DoubleArray, val axes: List<DoubleArray>, val size: Float) {
    val spot = lens.project(center)?.offset()
    private val metres = size * lens.depth(center) / lens.f
    private val sides = axes.map { a -> (if (abs(a[1]) < 0.9) AXES[1] else AXES[0]).let { (a cross it).unit() }.let { u -> u to (a cross u) } }
    private fun onRing(i: Int, angle: Double) = (sides[i].first * cos(angle) + sides[i].second * sin(angle)) * metres
    /** 고리에서 카메라 쪽 절반의 점들. 뒤쪽은 몸에 가려진 것처럼 숨긴다 */
    fun ring(i: Int): List<Pair<Double, Offset>> = (0..STEPS).mapNotNull { k ->
        val a = 2 * PI * k / STEPS
        val p = onRing(i, a)
        if ((p dot lens.forward) > metres * 0.05) null else lens.project(center + p)?.let { a to it.offset() }
    }
    fun ringAt(p: Offset, reach: Float): Int? {
        val c = spot ?: return null
        val near = (0..2).map { i -> i to (ring(i).minOfOrNull { (it.second - p).getDistance() } ?: Float.MAX_VALUE) } + (FACING to abs((p - c).getDistance() - size * OUTER))
        return near.minBy { it.second }.takeIf { it.second <= reach }?.first
    }
    /** [p]에서 잡은 고리를 1라디안 돌릴 때 잡은 곳이 화면에서 움직이는 방향과 거리 */
    fun pull(i: Int, p: Offset): Offset {
        val a = ring(i).minByOrNull { (it.second - p).getDistance() }?.first ?: return Offset(size, 0f)
        val from = lens.project(center + onRing(i, a)) ?: return Offset(size, 0f)
        val to = lens.project(center + onRing(i, a + 0.02)) ?: return Offset(size, 0f)
        return long((to.offset() - from.offset()) / 0.02f)
    }
    fun arrow(i: Int) = lens.project(center + axes[i] * metres)?.offset()
    fun arrowAt(p: Offset, reach: Float): Int? {
        val c = spot ?: return null
        if ((p - c).getDistance() < reach * 0.8f) return FACING
        return (0..2).mapNotNull { i -> arrow(i)?.let { i to segmentDistance(p, c, it) } }.minByOrNull { it.second }?.takeIf { it.second <= reach }?.first
    }
    /** [i]번 축으로 1m 옮길 때 화면에서 움직이는 방향과 거리 */
    fun push(i: Int): Offset = (arrow(i) ?: return Offset(size, 0f)).let { long(it - spot!!) } / metres.toFloat()
    /** 눈과 나란한 축은 조금만 끌어도 크게 움직이지 않게 한다 */
    private fun long(v: Offset): Offset = v.getDistance().let { if (it < 1e-3f) Offset(size, 0f) else if (it < size * 0.5f) v * (size * 0.5f / it) else v }
    val perPixel get() = lens.depth(center) / lens.f

    companion object {
        const val STEPS = 72
        const val OUTER = 1.28f
    }
}

/** 관절(점)을 누르면 고리가 생기고, 고리를 끌면 돌아간다. 빈 곳을 끌면 시점이 돌고, 두 손가락이나 휠로 확대하고 옮긴다 */
@Composable
private fun BodyCanvas(pose: BodyPose, modifier: Modifier) {
    var area by remember { mutableStateOf(IntSize.Zero) }
    var picture by remember(pose) { mutableStateOf<Bitmap?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<Int?>(null) }
    fun frame(): Pair<Offset, Size> {
        pose.drawn // 그림의 크기가 바뀌면 다시 잰다
        val s = minOf(area.width.toFloat() / pose.width, area.height.toFloat() / pose.height)
        val size = Size(pose.width * s, pose.height * s)
        return Offset((area.width - size.width) / 2, (area.height - size.height) / 2) to size
    }
    fun lens(): Lens = frame().let { (at, size) -> Lens(pose.camera, (at.x + size.width / 2).toDouble(), (at.y + size.height / 2).toDouble(), size.height.toDouble()) }
    fun gizmo(density: Float): Gizmo? {
        val p = pose.picked ?: return null
        val body = pose.people.getOrNull(p.person) ?: return null
        val size = (frame().second.minDimension * 0.17f).coerceIn(48 * density, 84 * density)
        if (pose.moving) return Gizmo(lens(), body.worldPosition("root"), AXES, size)
        val turn = body.worldRotation(p.bone)
        return Gizmo(lens(), body.worldPosition(p.bone), AXES.map { it.turned(turn) }, size)
    }
    // 그리는 것이 손가락을 못 따라가면 끄는 동안에는 작게 그린다
    LaunchedEffect(pose, area) {
        if (area == IntSize.Zero) return@LaunchedEffect
        var quick = 560f
        snapshotFlow { pose.drawn to dragging }.conflate().collect { (_, moving) ->
            val size = frame().second
            val h = minOf(size.height, if (moving) quick else 1100f)
            val w = (h * pose.width / pose.height).roundToInt().coerceAtLeast(1)
            val scene = pose.scene()
            val start = System.nanoTime()
            picture = withContext(Dispatchers.Default) {
                val px = PoseRender.preview(scene, w, h.roundToInt(), pose.rigs)
                for (i in px.indices) if (px[i] == android.graphics.Color.BLACK) px[i] = 0 // 바닥 격자가 비치게
                Bitmap.createBitmap(px, w, h.roundToInt(), Bitmap.Config.ARGB_8888)
            }
            val ms = (System.nanoTime() - start) / 1_000_000
            if (moving) quick = (quick * if (ms > 40) 0.85f else if (ms < 20) 1.1f else 1f).coerceIn(280f, 900f)
        }
    }

    // 점이 몰린 곳: 같은 자리를 다시 누르면 가까운 것부터 차례로 고른다. 차례는 처음 누를 때 정한다
    var tapped by remember(pose) { mutableStateOf<Pair<Offset, List<BodyPose.Picked>>?>(null) }
    fun tap(p: Offset, reach: Float, same: Float) {
        tapped?.let { (at, order) ->
            val now = order.indexOf(pose.picked)
            if ((p - at).getDistance() <= same && now >= 0 && order.size > 1) return pose.pick(order[(now + 1) % order.size], crowded = true)
        }
        val lens = lens()
        val joints = pose.people.flatMapIndexed { i, b -> BodyPose.BONES.mapNotNull { bone -> lens.project(b.worldPosition(bone))?.let { BodyPose.Picked(i, bone) to (it.offset() - p).getDistance() } } }
        val best = joints.minByOrNull { it.second }
        val order = joints.filter { it.second <= reach }.sortedBy { it.second }.map { it.first }
        tapped = p to order
        // 옆 점이 손가락으로 가려 누르기 어려울 만큼 가까울 때만 안내를 바꾼다
        val tight = order.size > 1 && joints.first { it.first == order[1] }.second - best!!.second < reach / 2
        val (at, size) = frame()
        val onBody = picture?.let { b ->
            val x = ((p.x - at.x) / size.width * b.width).toInt()
            val y = ((p.y - at.y) / size.height * b.height).toInt()
            x in 0 until b.width && y in 0 until b.height && b.getPixel(x, y) != 0
        } == true
        pose.pick(best?.takeIf { it.second <= reach || onBody }?.first, crowded = tight)
    }

    val name = stringResource(R.string.pose_body_area)
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest).clipToBounds().onSizeChanged { area = it }
            .semantics { contentDescription = name }.testTag("poseBodyArea")
            .onWheel { _, delta -> pose.zoom(1.12.pow(-delta.y.toDouble())); true }
            .pointerInput(pose) {
                awaitPointerEventScope {
                    var now = Touch.NONE
                    var from = Offset.Zero
                    var last = Offset.Zero
                    var grip: Gizmo? = null
                    var pull = Offset.Zero
                    var root = DoubleArray(3)
                    var done = 0.0
                    fun finish() { pose.end(); dragging = false; held = null }
                    fun pan(d: Offset) {
                        val lens = lens()
                        val far = lens.depth(pose.camera.target) / lens.f
                        pose.pan(lens.right * (-d.x * far) + lens.up * (d.y * far))
                    }
                    try {
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.type == PointerEventType.Scroll) continue
                            val first = e.changes.first()
                            val fingers = e.changes.count { it.pressed }
                            when {
                                fingers == 0 -> {
                                    if (now == Touch.WAIT) tap(from, reach(first.type, 26f, 14f), reach(first.type, 20f, 6f))
                                    finish()
                                    now = Touch.NONE
                                }
                                fingers > 1 -> {
                                    if (now != Touch.PAN) { finish(); pose.begin(); dragging = true }
                                    now = Touch.PAN
                                    if (e.calculateCentroid(useCurrent = false) != Offset.Unspecified) {
                                        pose.zoom(e.calculateZoom().toDouble())
                                        pan(e.calculatePan())
                                    }
                                }
                                now == Touch.NONE -> {
                                    from = first.position
                                    last = from
                                    now = when {
                                        first.isConsumed -> Touch.IGNORE
                                        e.buttons.isSecondaryPressed || e.buttons.isTertiaryPressed -> { pose.begin(); dragging = true; Touch.PAN }
                                        else -> Touch.WAIT
                                    }
                                    if (now == Touch.WAIT) {
                                        grip = gizmo(density)
                                        val reach = reach(first.type, 18f, 9f)
                                        held = grip?.run { if (pose.moving) arrowAt(from, reach) else ringAt(from, reach) }
                                        held?.let { i ->
                                            pull = if (i == FACING) Offset.Zero else if (pose.moving) grip!!.push(i) else grip!!.pull(i, from)
                                            root = pose.people[pose.picked!!.person].root.copyOf()
                                            done = 0.0
                                        }
                                    }
                                }
                                now == Touch.PAN -> pan(e.calculatePan())
                                now == Touch.WAIT || now == Touch.DRAG -> {
                                    val d = first.position - from
                                    if (now == Touch.WAIT && d.getDistance() > reach(first.type, 6f, 3f)) { now = Touch.DRAG; pose.begin(); dragging = true }
                                    if (now == Touch.DRAG) {
                                        val i = held
                                        val g = grip
                                        val along = { (d.x * pull.x + d.y * pull.y) / (pull.x * pull.x + pull.y * pull.y).toDouble() }
                                        when {
                                            i == null || g == null -> (first.position - last).let { s -> frame().second.height.let { h -> pose.orbit(2 * PI * s.x / h, 2 * PI * s.y / h) } }
                                            pose.moving -> pose.move(root + if (i == FACING) (g.lens.right * d.x.toDouble() + g.lens.up * -d.y.toDouble()) * g.perPixel else AXES[i] * along())
                                            else -> {
                                                val to = if (i != FACING) along() else {
                                                    val c = g.spot!!
                                                    fun angle(p: Offset) = atan2((p.y - c.y).toDouble(), (p.x - c.x).toDouble())
                                                    angle(from) - angle(first.position) // 화면은 아래가 +라 부호가 반대다
                                                }
                                                // 한 바퀴를 넘는 곳에서 튀지 않게
                                                val step = if (i == FACING) (to - done).let { it - 2 * PI * (it / (2 * PI)).roundToInt() } else to - done
                                                pose.turn(if (i == FACING) g.lens.forward * -1.0 else AXES[i], step, world = i == FACING)
                                                done += step
                                            }
                                        }
                                        last = first.position
                                    }
                                }
                            }
                            if (now != Touch.IGNORE) e.changes.forEach { it.consume() }
                        }
                    } finally {
                        finish() // 끌다 화면이 바뀌어도 한 데까지는 남긴다
                    }
                }
            },
    ) {
        val smooth = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
        Box(Modifier.fillMaxSize().clipToBounds().drawBehind {
            pose.drawn // 바꿀 때마다 다시 그린다
            if (area == IntSize.Zero) return@drawBehind
            val (at, size) = frame()
            val lens = lens()
            drawRect(Color.Black, at, size)
            clipRect(at.x, at.y, at.x + size.width, at.y + size.height) { drawFloor(lens, pose.floor) }
            picture?.let { b ->
                val m = Matrix().apply { setScale(size.width / b.width, size.height / b.height); postTranslate(at.x, at.y) }
                drawIntoCanvas { it.nativeCanvas.drawBitmap(b, m, smooth) }
            }
            val picked = pose.picked
            pose.people.forEachIndexed { i, body ->
                for (bone in BodyPose.BONES) {
                    val p = lens.project(body.worldPosition(bone))?.offset() ?: continue
                    drawCircle(Color.Black.copy(alpha = 0.6f), 5.dp.toPx(), p)
                    drawCircle(if (picked?.person == i) Color.White else Color(0xFFAAAAAA), 3.5.dp.toPx(), p)
                }
            }
            gizmo(density)?.let { g ->
                drawGizmo(g, pose.moving, held)
                if (!pose.moving) g.spot?.let { p ->
                    drawCircle(Color.Black.copy(alpha = 0.6f), 8.dp.toPx(), p)
                    drawCircle(Color(0xFFFFEE00), 6.5.dp.toPx(), p)
                }
            }
        })
    }
}

/** 바닥 격자: 4m를 여덟 칸으로 */
private fun DrawScope.drawFloor(lens: Lens, floor: Double) {
    for (i in -4..4) for (k in -8 until 8) {
        fun line(a: DoubleArray, b: DoubleArray) {
            val p = lens.project(a) ?: return
            val q = lens.project(b) ?: return
            drawLine(if (i == 0) Color(0xFF555555) else Color(0xFF333333), p.offset(), q.offset(), 1.dp.toPx())
        }
        line(doubleArrayOf(i * 0.5, floor, k * 0.25), doubleArrayOf(i * 0.5, floor, (k + 1) * 0.25))
        line(doubleArrayOf(k * 0.25, floor, i * 0.5), doubleArrayOf((k + 1) * 0.25, floor, i * 0.5))
    }
}

private fun DrawScope.drawGizmo(g: Gizmo, moving: Boolean, held: Int?) {
    val c = g.spot ?: return
    // 잡은 것만 남기고 나머지는 흐리게
    fun color(i: Int) = if (held == i) Color(0xFFFFEE00) else (if (i == FACING) Color(0xCCFFFFFF) else AXIS_COLORS[i]).let { if (held == null) it else it.copy(alpha = 0.4f) }
    fun width(i: Int) = (if (held == i) 4f else if (moving || i == FACING) 2.5f else 2f).dp.toPx()
    if (moving) {
        for (i in 0..2) g.arrow(i)?.let { end ->
            drawLine(color(i), c, end, width(i), StrokeCap.Round)
            drawCircle(color(i), 6.dp.toPx(), end)
        }
        val s = 7.dp.toPx()
        drawRoundRect(color(FACING), c - Offset(s, s), Size(2 * s, 2 * s), CornerRadius(2.dp.toPx()))
        return
    }
    for (i in 0..2) g.ring(i).zipWithNext().forEach { (a, b) ->
        if (b.first - a.first < 0.1) drawLine(color(i), a.second, b.second, width(i), StrokeCap.Round)
    }
    drawCircle(color(FACING), g.size * Gizmo.OUTER, c, style = Stroke(width(FACING)))
}
