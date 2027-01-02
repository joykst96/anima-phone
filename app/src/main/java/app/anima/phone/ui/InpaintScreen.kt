package app.anima.phone.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.anima.phone.R
import app.anima.phone.backend.Inpainting
import app.anima.phone.data.InpaintItem
import app.anima.phone.gen.Connection
import app.anima.phone.text
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// 그림 위에 칠하는 화면. 폰에서는 화면을 다 쓰고, 넓은 창에서는 그림 자리를 대신한다. 도구와 단축키는 웹 아니마를 따른다.

@Composable
fun InpaintScreen(vm: MainViewModel, editor: InpaintEditor, item: InpaintItem) {
    Column(Modifier.fillMaxSize()) {
        TopBar(
            stringResource(if (editor.sketch) R.string.sketch else R.string.inpaint), vm::closeEditor,
            action = { TextAction(stringResource(R.string.inpaint_done), vm::closeEditor, Modifier.padding(end = 12.dp).testTag("inpaintDone")) },
        )
        PaintArea(vm, editor, item.grow, Modifier.weight(1f).fillMaxWidth(), zoomButtons = false)
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 12.dp).pageWidth()) {
                Tools(editor)
                // 도구를 바꿔도 그림 자리가 움직이지 않게 높이를 맞춘다
                Box(Modifier.fillMaxWidth().heightIn(min = 140.dp), Alignment.TopStart) { ToolOptions(editor) }
                History(editor)
            }
        }
    }
}

/** 넓은 창의 그림 자리. 왼쪽이 그림, 오른쪽이 도구 */
@Composable
fun InpaintStage(vm: MainViewModel, editor: InpaintEditor, item: InpaintItem, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
            PaintArea(vm, editor, item.grow, Modifier.weight(1f).fillMaxHeight().clip(MaterialTheme.shapes.small), zoomButtons = true)
            Column(Modifier.width(264.dp).fillMaxHeight().verticalScroll(rememberScrollState()).testTag("inpaintTools"), Arrangement.spacedBy(4.dp)) {
                Tools(editor)
                ToolOptions(editor)
                History(editor)
                RowDivider()
                InpaintSettings(vm, item, editor.sketch)
                Spacer(Modifier.height(8.dp))
                PrimaryButton(stringResource(R.string.inpaint_done), vm::closeEditor, Modifier.testTag("inpaintDone"))
            }
        }
        Note(stringResource(R.string.inpaint_keys, if (editor.objects != null) "B O P E" else "B P E"), Modifier.padding(top = 10.dp))
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

@Composable
private fun Tools(editor: InpaintEditor) {
    val tools = if (editor.sketch) listOf(InpaintTool.PEN, InpaintTool.ERASER) else InpaintTool.entries.filter { it != InpaintTool.OBJECT || editor.objects != null }
    Segments(tools, editor.tool, { stringResource(it.label) }, Modifier.fillMaxWidth().testTag("tools"), editor::choose)
}

private val InpaintTool.label
    get() = when (this) {
        InpaintTool.REGION -> R.string.tool_region
        InpaintTool.OBJECT -> R.string.tool_object
        InpaintTool.PEN -> R.string.tool_pen
        InpaintTool.ERASER -> R.string.tool_eraser
    }

@Composable
private fun ToolOptions(editor: InpaintEditor) {
    Column(Modifier.fillMaxWidth()) {
        if (editor.tool == InpaintTool.OBJECT) return@Column editor.objects?.let { ObjectOptions(editor, it) } ?: Unit
        val name = stringResource(R.string.brush_width)
        ValueSlider(name, editor.brushWidth, InpaintEditor.MIN_WIDTH..InpaintEditor.MAX_WIDTH, 1f, { it.roundToInt().toString() }, name, live = true) { editor.brushWidth = it }
        when (editor.tool) {
            InpaintTool.REGION -> Note(stringResource(R.string.region_hint), Modifier.padding(vertical = 6.dp))
            InpaintTool.PEN -> PenColors(editor)
            InpaintTool.OBJECT -> Unit
            InpaintTool.ERASER -> if (!editor.sketch) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text(stringResource(R.string.erase_what))
                Segments(listOf(false, true), editor.erasePen, { stringResource(if (it) R.string.tool_pen else R.string.tool_region) }, Modifier.weight(1f)) { editor.erasePen = it }
            }
        }
    }
}

/** 물건 도구가 지금 무엇을 하는지 */
@Composable
private fun ObjectOptions(editor: InpaintEditor, picker: ObjectPicker) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("objectOptions"), Arrangement.spacedBy(8.dp)) {
        when (val s = picker.state) {
            is ObjectState.Missing -> {
                Note(stringResource(R.string.object_intro))
                val metered = Connection.now(LocalContext.current).metered
                PrimaryButton(stringResource(if (metered) R.string.object_download_metered else R.string.object_download, objectSize(s.bytes)), picker::download, Modifier.testTag("objectDownload"))
            }
            is ObjectState.Downloading -> {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.object_downloading))
                    Text("${(s.fraction * 100).toInt()}%")
                }
                LinearProgressIndicator({ s.fraction }, Modifier.fillMaxWidth())
                TextAction(stringResource(R.string.cancel), { picker.stop(); picker.prepare() })
            }
            ObjectState.Idle, ObjectState.Reading -> {
                Text(stringResource(R.string.object_reading))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Note(stringResource(if (picker.target != null) R.string.object_reading_picked else R.string.object_hint))
            }
            is ObjectState.Failed -> {
                Text(s.message.text(), color = MaterialTheme.colorScheme.error)
                TextAction(stringResource(R.string.object_retry), if (s.downloading) picker::download else picker::prepare, Modifier.testTag("objectRetry"))
            }
            ObjectState.Ready, ObjectState.Finding -> {
                val (at, count) = editor.candidate ?: (0 to 0)
                Note(when {
                    s == ObjectState.Finding -> stringResource(R.string.object_finding)
                    editor.nothingFound -> stringResource(R.string.object_none)
                    count > 1 -> stringResource(R.string.object_next, at, count)
                    else -> stringResource(R.string.object_hint)
                })
            }
        }
    }
}

private fun objectSize(bytes: Long) = "${(bytes + 500_000) / 1_000_000}MB"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PenColors(editor: InpaintEditor) {
    var mixing by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        for (c in editor.colors) {
            val on = c == editor.color
            val name = stringResource(R.string.pen_color, "#%06X".format(c and 0xFFFFFF))
            Box(
                Modifier.size(36.dp).clip(CircleShape).selectable(on, role = Role.RadioButton) { editor.use(c) }.semantics { contentDescription = name },
                Alignment.Center,
            ) {
                Box(Modifier.size(if (on) 30.dp else 24.dp).background(Color(c), CircleShape).border(if (on) 3.dp else 1.dp, if (on) colors.primary else colors.outline, CircleShape))
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
        TextAction(stringResource(if (editor.picking) R.string.eyedropper_on else R.string.eyedropper), { editor.picking = !editor.picking }, Modifier.testTag("eyedropper"))
        TextAction(stringResource(R.string.color_mix), { mixing = true })
    }
    if (mixing) ColorDialog(editor.color, onUse = { editor.use(it); mixing = false }, onDismiss = { mixing = false })
}

@Composable
private fun ColorDialog(from: Int, onUse: (Int) -> Unit, onDismiss: () -> Unit) {
    val start = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(from, it) } }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var saturation by remember { mutableFloatStateOf(start[1]) }
    var value by remember { mutableFloatStateOf(start[2]) }
    val color = android.graphics.Color.HSVToColor(floatArrayOf(hue, saturation, value))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.color_mix)) },
        text = {
            Column {
                Box(Modifier.fillMaxWidth().height(48.dp).background(Color(color), MaterialTheme.shapes.small).border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small))
                Spacer(Modifier.height(8.dp))
                val percent = { v: Float -> "${(v * 100).roundToInt()}%" }
                stringResource(R.string.color_hue).let { ValueSlider(it, hue, 0f..360f, 1f, { v -> "${v.roundToInt()}°" }, it, live = true) { v -> hue = v } }
                stringResource(R.string.color_saturation).let { ValueSlider(it, saturation, 0f..1f, 0.01f, percent, it, live = true) { v -> saturation = v } }
                stringResource(R.string.color_value).let { ValueSlider(it, value, 0f..1f, 0.01f, percent, it, live = true) { v -> value = v } }
            }
        },
        confirmButton = { TextButton({ onUse(color) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun History(editor: InpaintEditor) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
        Act(R.string.undo, editor.canUndo, "undo", editor::undo)
        Act(R.string.redo, editor.canRedo, "redo", editor::redo)
        Act(R.string.clear_all, editor.hasRegion || editor.hasPen, "clearAll", editor::clear)
    }
}

/** 지금 할 것이 없으면 흐리게 두고 누르지 못하게 한다. 사라지면 옆 단추가 밀린다. */
@Composable
private fun Act(name: Int, enabled: Boolean, tag: String, onClick: () -> Unit) =
    TextAction(stringResource(name), { if (enabled) onClick() }, Modifier.testTag(tag).alpha(if (enabled) 1f else 0.38f))

/** 얼마나 다시 그릴지. 칠하는 화면과 만들기 화면에서 같이 쓴다. */
@Composable
fun InpaintSettings(vm: MainViewModel, item: InpaintItem, sketch: Boolean) {
    val title = stringResource(R.string.denoise)
    SettingTitle(title, Modifier.padding(top = 10.dp, bottom = 8.dp))
    if (!sketch) {
        Segments(DENOISE.keys.toList(), DENOISE.keys.find { abs(it - item.strength) < 0.01f }, { stringResource(DENOISE.getValue(it)) }, Modifier.fillMaxWidth().testTag("denoise")) { vm.setDenoise(it) }
    }
    ValueSlider(null, item.strength, 0.05f..1f, 0.05f, ::strengthText, title) { vm.setDenoise(it) }
    Note(stringResource(R.string.denoise_hint))
    if (!sketch) {
        val grow = stringResource(R.string.grow)
        ValueSlider(grow, item.grow.toFloat(), Inpainting.GROW.first.toFloat()..Inpainting.GROW.last.toFloat(), 1f, { it.roundToInt().toString() }, grow) { vm.setGrow(it.roundToInt()) }
    }
}

private val DENOISE = mapOf(0.6f to R.string.denoise_color, 0.8f to R.string.denoise_shape, 1f to R.string.denoise_replace)

/** 그림이 놓인 자리. [scale] = 그림 화소 하나가 화면에서 차지하는 화소 수. null이면 자리에 맞춘다 */
internal data class View(val scale: Float, val offset: Offset) {
    fun toImage(p: Offset) = (p - offset) / scale
    fun zoomed(by: Float, at: Offset, fit: Float): View {
        val next = (scale * by).coerceIn(fit * 0.5f, maxOf(16f, fit * 4))
        return View(next, at - (at - offset) * (next / scale))
    }
}

private enum class Gesture { NONE, DRAW, PICK, PAN, PINCH, IGNORE }

/**
 * 한 손가락이나 펜으로 칠하고, 두 손가락으로 확대하고 옮긴다. 물건 도구일 때는 한 손가락으로 끌어도 옮긴다.
 * 마우스는 휠로 확대하고 오른쪽이나 가운데 단추로 끌거나 Space를 누른 채 끌어 옮긴다.
 */
@Composable
private fun PaintArea(vm: MainViewModel, editor: InpaintEditor, grow: Int, modifier: Modifier, zoomButtons: Boolean) {
    var area by remember { mutableStateOf(IntSize.Zero) }
    var moved by remember(editor) { mutableStateOf<View?>(null) }
    var cursor by remember { mutableStateOf<Offset?>(null) }
    var space by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    fun fit(): View {
        val scale = minOf(area.width.toFloat() / editor.width, area.height.toFloat() / editor.height).coerceAtLeast(0.01f) * 0.96f
        return View(scale, Offset((area.width - editor.width * scale) / 2, (area.height - editor.height * scale) / 2))
    }
    fun view() = moved ?: fit()
    fun zoom(by: Float, at: Offset = Offset(area.width / 2f, area.height / 2f)) { moved = view().zoomed(by, at, fit().scale) }

    LaunchedEffect(editor) { focus.requestFocus() }
    LaunchedEffect(editor, editor.edits) { vm.painted(editor) }
    // 넓힌 띠는 한 획이 끝날 때마다 뒤에서 다시 구한다
    val band by produceState<Bitmap?>(null, editor, editor.edits, grow) {
        value = if (editor.sketch || grow == 0 || !editor.painted) null else {
            val region = editor.region.copy(Bitmap.Config.ALPHA_8, false)
            val pen = editor.pen.copy(Bitmap.Config.ARGB_8888, false)
            withContext(Dispatchers.Default) {
                val mask = Inpainting.mask(region, pen, editor.size)
                val wide = Inpainting.dilate(mask, editor.width, editor.height, grow)
                val px = IntArray(wide.size) { if (wide[it] > mask[it]) BAND else 0 }
                Bitmap.createBitmap(px, editor.width, editor.height, Bitmap.Config.ARGB_8888)
            }
        }
    }

    fun key(e: KeyEvent): Boolean {
        val down = e.type == KeyEventType.KeyDown
        when {
            e.key == Key.Spacebar -> space = down
            e.isCtrlPressed && (e.key == Key.Y || e.key == Key.Z && e.isShiftPressed) -> if (down) editor.redo()
            e.isCtrlPressed && e.key == Key.Z -> if (down) editor.undo()
            e.isCtrlPressed -> return false
            e.key == Key.B -> if (down) editor.choose(InpaintTool.REGION)
            e.key == Key.O && editor.objects != null -> if (down) editor.choose(InpaintTool.OBJECT)
            e.key == Key.P -> if (down) editor.choose(InpaintTool.PEN)
            e.key == Key.E -> if (down && e.nativeKeyEvent.repeatCount == 0) editor.choose(InpaintTool.ERASER)
            e.key == Key.LeftBracket -> if (down) editor.brushWidth /= 1.2f
            e.key == Key.RightBracket -> if (down) editor.brushWidth *= 1.2f
            else -> return false
        }
        return true
    }

    val name = stringResource(R.string.paint_area)
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest).clipToBounds().onSizeChanged { area = it }
            .onKeyEvent(::key).focusRequester(focus).focusable()
            .semantics { contentDescription = name }.testTag("paint")
            .onWheel { event, delta ->
                zoom(1.15f.pow(-delta.y), event.changes.first().position)
                true
            }
            .pointerInput(editor) {
                awaitPointerEventScope {
                    var now = Gesture.NONE
                    var pressed = Offset.Zero
                    fun begin(e: PointerEvent): Gesture {
                        focus.requestFocus()
                        val c = e.changes.first { it.pressed }
                        val at = view().toImage(c.position)
                        pressed = c.position
                        return when {
                            e.buttons.isSecondaryPressed || e.buttons.isTertiaryPressed || space -> Gesture.PAN
                            editor.picking || e.keyboardModifiers.isAltPressed -> { editor.pick(at.x, at.y); Gesture.IGNORE }
                            editor.tool == InpaintTool.OBJECT -> Gesture.PICK
                            else -> { editor.start(at.x, at.y); Gesture.DRAW }
                        }
                    }
                    try {
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.type == PointerEventType.Scroll) continue
                            val first = e.changes.first()
                            cursor = first.position.takeIf { first.type == PointerType.Mouse && e.type != PointerEventType.Exit }
                            val fingers = e.changes.count { it.pressed }
                            when {
                                fingers == 0 -> {
                                    if (now == Gesture.DRAW) editor.end()
                                    if (now == Gesture.PICK) {
                                        val at = view().toImage(pressed)
                                        val inside = at.x >= 0 && at.y >= 0 && at.x < editor.width && at.y < editor.height
                                        if (inside && !editor.next(at.x, at.y, SAME_SPOT.toPx() / view().scale)) editor.objects?.pick(at)
                                    }
                                    now = Gesture.NONE
                                }
                                fingers > 1 -> {
                                    if (now == Gesture.DRAW) editor.cancel()
                                    now = Gesture.PINCH
                                    val centroid = e.calculateCentroid(useCurrent = false)
                                    if (centroid != Offset.Unspecified) {
                                        zoom(e.calculateZoom(), centroid)
                                        moved = view().let { it.copy(offset = it.offset + e.calculatePan()) }
                                    }
                                }
                                // 위에 놓인 단추를 누른 것이다
                                now == Gesture.NONE -> now = if (first.isConsumed) Gesture.IGNORE else begin(e)
                                now == Gesture.PICK -> if ((first.position - pressed).getDistance() > viewConfiguration.touchSlop) {
                                    moved = view().let { it.copy(offset = it.offset + first.position - pressed) }
                                    now = Gesture.PAN
                                }
                                now == Gesture.PAN || now == Gesture.PINCH -> moved = view().let { it.copy(offset = it.offset + e.calculatePan()) }
                                now == Gesture.DRAW -> {
                                    val v = view()
                                    val c = e.changes.first { it.pressed }
                                    for (h in c.historical) v.toImage(h.position).let { editor.move(it.x, it.y) }
                                    v.toImage(c.position).let { editor.move(it.x, it.y) }
                                }
                            }
                            if (now != Gesture.IGNORE) e.changes.forEach { it.consume() } // 단추가 눌림을 끝까지 받게 둔다
                        }
                    } finally {
                        editor.end() // 그리다 화면이 바뀌어도 그은 데까지는 남긴다
                    }
                }
            },
    ) {
        val smooth = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
        val pink = remember { Paint(Paint.FILTER_BITMAP_FLAG).apply { color = REGION } }
        val outline = MaterialTheme.colorScheme.outlineVariant
        Box(Modifier.fillMaxSize().drawBehind {
            editor.drawn // 칠할 때마다 다시 그린다
            if (area == IntSize.Zero) return@drawBehind
            val v = view()
            drawRect(outline, v.offset - Offset(1f, 1f), androidx.compose.ui.geometry.Size(editor.width * v.scale + 2, editor.height * v.scale + 2), style = Stroke(1.dp.toPx()))
            val matrix = Matrix().apply { setScale(v.scale, v.scale); postTranslate(v.offset.x, v.offset.y) }
            drawIntoCanvas {
                val c = it.nativeCanvas
                c.drawBitmap(editor.base, matrix, smooth)
                c.drawBitmap(editor.pen, matrix, smooth)
                if (!editor.sketch) {
                    band?.let { b -> c.drawBitmap(b, matrix, smooth) }
                    c.drawBitmap(editor.region, matrix, pink)
                }
            }
            editor.objects?.target?.let { at ->
                val p = at * v.scale + v.offset
                drawCircle(Color.White, 9.dp.toPx(), p)
                drawCircle(Color(REGION or (0xFF shl 24)), 6.dp.toPx(), p)
            }
            cursor?.takeIf { editor.tool != InpaintTool.OBJECT }?.let { at ->
                val r = (editor.brushWidth / 2 * v.scale).coerceAtLeast(2f)
                drawCircle(Color.Black, r + 1, at, style = Stroke(1.dp.toPx()))
                drawCircle(Color.White, r, at, style = Stroke(1.dp.toPx()))
            }
        }.testTag("paintLayer"))
        Row(
            Modifier.align(Alignment.BottomEnd).padding(8.dp).background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f), MaterialTheme.shapes.small).padding(horizontal = 14.dp),
            Arrangement.spacedBy(20.dp),
        ) {
            if (zoomButtons) {
                val out = stringResource(R.string.zoom_out)
                TextAction("−", { zoom(1 / 1.4f) }, Modifier.semantics { contentDescription = out })
            }
            if (zoomButtons || moved != null) TextAction(stringResource(R.string.zoom_fit), { moved = null }, Modifier.testTag("fit"))
            if (zoomButtons) {
                val closer = stringResource(R.string.zoom_in)
                TextAction("+", { zoom(1.4f) }, Modifier.semantics { contentDescription = closer })
            }
        }
    }
}

// 웹 아니마와 같은 색(#ff2fa0). 칠한 곳은 0.45, 넓힌 띠는 0.2만큼 비친다
private const val REGION = 0x73FF2FA0
private const val BAND = 0x33FF2FA0

/** 같은 물건을 다시 누른 것으로 칠 거리 */
private val SAME_SPOT = 20.dp
