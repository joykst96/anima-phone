package app.anima.phone.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.anima.phone.backend.FoundObjects
import app.anima.phone.backend.brush
import app.anima.phone.backend.cut
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

enum class InpaintTool { REGION, OBJECT, PEN, ERASER }

/**
 * 그림 위에 칠하는 상태. 화면을 돌리거나 창 크기를 바꿔도 남게 뷰모델이 들고 있는다.
 * 마스크(다시 그릴 곳)와 펜(색)은 그림과 같은 크기의 층에 따로 칠한다. 좌표는 모두 그림의 화소다.
 */
class InpaintEditor(val base: Bitmap, region: Bitmap?, pen: Bitmap?, val sketch: Boolean) {
    val width get() = base.width
    val height get() = base.height
    val size get() = Size(width, height)

    /** 층은 한 번 칠한 것을 겹쳐 칠해도 진해지지 않게 불투명하게 칠하고, 보일 때만 비치게 한다 */
    val region: Bitmap = layer(region, Bitmap.Config.ALPHA_8)
    val pen: Bitmap = layer(pen, Bitmap.Config.ARGB_8888)
    private val regionCanvas = Canvas(this.region)
    private val penCanvas = Canvas(this.pen)

    private fun layer(from: Bitmap?, config: Bitmap.Config) =
        Bitmap.createBitmap(width, height, config).also { if (from != null) Canvas(it).drawBitmap(from, 0f, 0f, null) }

    var tool by mutableStateOf(if (sketch) InpaintTool.PEN else InpaintTool.REGION)
        private set

    /** 물건 눌러 고르기. 쓸 수 없으면 null */
    var objects: ObjectPicker? = null

    /** 지우개가 지울 층 */
    var erasePen by mutableStateOf(sketch)
    var regionWidth by mutableFloatStateOf(90f)
    var penWidth by mutableFloatStateOf(24f)
    var eraserWidth by mutableFloatStateOf(70f)
    var color by mutableIntStateOf(Color.rgb(0x32, 0x59, 0xbe))
        private set
    var colors by mutableStateOf(PALETTE)
        private set

    /** 다음에 누른 곳의 색을 집는다 */
    var picking by mutableStateOf(false)

    /** 칠할 때마다 늘어 화면을 다시 그리게 한다 */
    var drawn by mutableIntStateOf(0)
        private set

    /** 한 획이 끝나거나 되돌릴 때마다 는다 */
    var edits by mutableIntStateOf(0)
        private set
    var hasRegion by mutableStateOf(region != null)
        private set
    var hasPen by mutableStateOf(pen != null)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    val painted get() = hasPen || hasRegion && !sketch

    /** 파일에 적은 뒤로 바뀌었는가 */
    var savedEdits = 0

    private class Edit(val onPen: Boolean, val at: Rect, val before: Bitmap, val after: Bitmap) {
        val cost get() = at.width() * at.height()
    }
    private val undos = ArrayDeque<List<Edit>>()
    private val redos = ArrayDeque<List<Edit>>()

    private var stroke: Stroke? = null
    private class Stroke(val onPen: Boolean, val before: Bitmap, val paint: android.graphics.Paint, var x: Float, var y: Float, val dirty: Rect)
    val stroking get() = stroke != null

    fun choose(next: InpaintTool) {
        if (sketch && next == InpaintTool.REGION || next == InpaintTool.OBJECT && objects == null) return
        if (next == InpaintTool.OBJECT) objects?.prepare() else objects?.forget()
        picking = false
        if (next == InpaintTool.ERASER && tool == InpaintTool.ERASER && !sketch) erasePen = !erasePen // 한 번 더 누르면 지울 층을 바꾼다
        // 지우개로 바꾸면 방금 칠하던 층을 지운다
        else if (next == InpaintTool.ERASER && tool != InpaintTool.ERASER) erasePen = tool == InpaintTool.PEN
        tool = next
    }

    var brushWidth: Float
        get() = when (tool) { InpaintTool.REGION, InpaintTool.OBJECT -> regionWidth; InpaintTool.PEN -> penWidth; InpaintTool.ERASER -> eraserWidth }
        set(value) {
            val v = value.coerceIn(MIN_WIDTH, MAX_WIDTH)
            when (tool) { InpaintTool.REGION, InpaintTool.OBJECT -> regionWidth = v; InpaintTool.PEN -> penWidth = v; InpaintTool.ERASER -> eraserWidth = v }
        }

    /** 색을 고르면 펜으로 바꾸고, 고른 색을 앞에 둔다. */
    fun use(next: Int) {
        color = next or (0xFF shl 24)
        if (color !in colors) colors = (listOf(color) + colors).take(PALETTE.size)
        picking = false
        objects?.forget()
        tool = InpaintTool.PEN
    }

    fun pick(x: Float, y: Float) {
        val px = x.toInt()
        val py = y.toInt()
        if (px !in 0 until width || py !in 0 until height) return
        val over = pen.getPixel(px, py)
        use(if (Color.alpha(over) >= 128) over else base.getPixel(px, py))
    }

    fun start(x: Float, y: Float) {
        val onPen = if (tool == InpaintTool.ERASER) erasePen else tool == InpaintTool.PEN
        val layer = if (onPen) pen else region
        stroke = Stroke(onPen, layer.copy(layer.config!!, false), brush(if (onPen) color else Color.BLACK, brushWidth, tool == InpaintTool.ERASER), x, y, Rect())
        move(x, y)
    }

    fun move(x: Float, y: Float) {
        val s = stroke ?: return
        // 점 하나도 찍히게 아주 짧은 선으로 긋는다
        (if (s.onPen) penCanvas else regionCanvas).drawLine(s.x, s.y, if (x == s.x && y == s.y) x + 0.01f else x, y, s.paint)
        val r = s.paint.strokeWidth / 2 + 2
        val touched = Rect(floor(minOf(s.x, x) - r).toInt(), floor(minOf(s.y, y) - r).toInt(), ceil(maxOf(s.x, x) + r).toInt(), ceil(maxOf(s.y, y) + r).toInt())
        if (touched.intersect(0, 0, width, height)) s.dirty.union(touched)
        s.x = x
        s.y = y
        drawn++
    }

    fun end() {
        val s = stroke ?: return
        stroke = null
        if (s.dirty.isEmpty) return
        val layer = if (s.onPen) pen else region
        push(listOf(Edit(s.onPen, s.dirty, cut(s.before, s.dirty), cut(layer, s.dirty))))
    }

    /** 손가락이 하나 더 닿아 확대로 바뀌면 그리던 획을 없던 것으로 한다. */
    fun cancel() {
        val s = stroke ?: return
        stroke = null
        put(s.onPen, s.before, Rect(0, 0, width, height))
        drawn++
    }

    /** 방금 고른 물건. [edits]가 달라지면(다른 것을 칠하거나 되돌리면) 지난 것이다 */
    private class Picked(val x: Float, val y: Float, val masks: List<ByteArray>, val base: IntArray, val at: Int, val edits: Int)
    private var picked by mutableStateOf<Picked?>(null)

    /** 몇 번째 후보인가(1부터)와 후보의 수. 방금 고른 물건이 없으면 null */
    val candidate get() = picked?.takeIf { it.edits == edits && it.masks.isNotEmpty() }?.let { it.at + 1 to it.masks.size }

    /** 누른 자리에서 아무것도 못 찾았다 */
    val nothingFound get() = picked?.let { it.edits == edits && it.masks.isEmpty() } == true

    /** ([x], [y])에서 찾은 물건을 마스크에 더한다. */
    fun put(x: Float, y: Float, found: FoundObjects) {
        picked = Picked(x, y, found.masks, IntArray(width * height).also { region.getPixels(it, 0, width, 0, 0, width, height) }, 0, edits)
        putCandidate(found.best)
    }

    /** 방금 고른 물건의 자리([near] 화소 안)를 다시 누르면 다음 후보로 바꾼다. 다른 자리면 false */
    fun next(x: Float, y: Float, near: Float): Boolean {
        val p = picked?.takeIf { it.edits == edits && it.masks.isNotEmpty() } ?: return false
        if (hypot(x - p.x, y - p.y) > near) return false
        putCandidate(p.at + 1)
        return true
    }

    /** [from]번째부터 보아 마스크가 달라지는 첫 후보로 바꾼다. */
    private fun putCandidate(from: Int) {
        val p = picked ?: return
        val now = IntArray(width * height).also { region.getPixels(it, 0, width, 0, 0, width, height) }
        for (k in p.masks.indices) {
            val at = (from + k) % p.masks.size
            val mask = p.masks[at]
            val next = IntArray(now.size) { if (mask[it].toInt() == 1) Color.BLACK else p.base[it] }
            val changed = Rect()
            for (i in now.indices) if (Color.alpha(now[i]) >= 128 != Color.alpha(next[i]) >= 128) {
                val x = i % width
                val y = i / width
                if (changed.isEmpty) changed.set(x, y, x + 1, y + 1) else changed.union(x, y, x + 1, y + 1)
            }
            if (changed.isEmpty) continue
            val before = cut(region, changed)
            region.setPixels(next, 0, width, 0, 0, width, height)
            push(listOf(Edit(false, changed, before, cut(region, changed))))
            picked = Picked(p.x, p.y, p.masks, p.base, at, edits)
            return
        }
    }

    fun clear() {
        val all = Rect(0, 0, width, height)
        val list = listOfNotNull(false.takeIf { hasRegion }, true.takeIf { hasPen }).map { onPen ->
            val layer = if (onPen) pen else region
            val before = layer.copy(layer.config!!, false)
            layer.eraseColor(0)
            Edit(onPen, all, before, layer.copy(layer.config!!, false))
        }
        if (list.isNotEmpty()) push(list)
    }

    fun undo() = replay(undos, redos) { it.before }
    fun redo() = replay(redos, undos) { it.after }

    private fun replay(from: ArrayDeque<List<Edit>>, to: ArrayDeque<List<Edit>>, which: (Edit) -> Bitmap) {
        if (stroke != null) return
        val step = from.removeLastOrNull() ?: return
        step.forEach { put(it.onPen, which(it), it.at) }
        to.addLast(step)
        changed()
    }

    private fun put(onPen: Boolean, piece: Bitmap, at: Rect) {
        val canvas = if (onPen) penCanvas else regionCanvas
        canvas.save()
        canvas.clipRect(at)
        canvas.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR)
        canvas.drawBitmap(piece, at.left.toFloat(), at.top.toFloat(), null)
        canvas.restore()
    }

    private fun push(step: List<Edit>) {
        undos.addLast(step)
        redos.clear()
        while (undos.size > MAX_STEPS || undos.size > 1 && undos.sumOf { s -> s.sumOf { it.cost } } > MAX_PIXELS) undos.removeFirst()
        changed()
    }

    private fun changed() {
        canUndo = undos.isNotEmpty()
        canRedo = redos.isNotEmpty()
        hasRegion = filled(region, 128)
        hasPen = filled(pen, 8)
        edits++
        drawn++
    }

    private fun filled(layer: Bitmap, least: Int): Boolean {
        val row = IntArray(width * 64)
        for (y in 0 until height step 64) {
            val rows = minOf(64, height - y)
            layer.getPixels(row, 0, width, 0, y, width, rows)
            for (i in 0 until width * rows) if (Color.alpha(row[i]) >= least) return true
        }
        return false
    }

    companion object {
        const val MIN_WIDTH = 2f
        const val MAX_WIDTH = 300f
        private const val MAX_STEPS = 60
        private const val MAX_PIXELS = 8_000_000 // 펜 층이면 전후를 합쳐 64MB
        private val PALETTE = listOf(
            Color.rgb(0x32, 0x59, 0xbe), Color.BLACK, Color.WHITE, Color.rgb(0xd6, 0x3c, 0x3c),
            Color.rgb(0xf0, 0xb4, 0x8c), Color.rgb(0xf2, 0xc9, 0x3c), Color.rgb(0x4f, 0x9e, 0x57),
        )
    }
}
