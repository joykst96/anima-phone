package app.anima.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.Size
import app.anima.phone.backend.ControlMap
import app.anima.phone.backend.FoundObjects
import app.anima.phone.backend.Inpainting
import app.anima.phone.backend.ObjectMask
import app.anima.phone.backend.Placement
import app.anima.phone.backend.cropTo
import app.anima.phone.backend.onto
import app.anima.phone.ui.InpaintEditor
import app.anima.phone.ui.InpaintTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 구도 제어와 인페인트의 계산, 칠하기 */
@RunWith(RobolectricTestRunner::class)
class PicturesTest {
    private fun mask(w: Int, h: Int, on: (Int, Int) -> Boolean) = ByteArray(w * h) { if (on(it % w, it / w)) 1 else 0 }
    private fun white(w: Int, h: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }

    @Test fun `넓히기는 하나씩 세어 본 것과 같다`() {
        val w = 37
        val h = 23
        val src = mask(w, h) { x, y -> (x * 7 + y * 13) % 61 == 0 || x == 0 && y == 22 }
        for (r in listOf(0, 1, 3, 9, 40)) {
            val slow = mask(w, h) { x, y ->
                (maxOf(0, y - r)..minOf(h - 1, y + r)).any { b -> (maxOf(0, x - r)..minOf(w - 1, x + r)).any { a -> src[b * w + a] == 1.toByte() } }
            }
            assertTrue("반지름 $r", slow.contentEquals(Inpainting.dilate(src, w, h, r)))
        }
    }

    @Test fun `얹는 비율은 칠한 곳에서 1이고 넓힌 띠 밖에서 0이다`() {
        val w = 96
        val h = 80
        val src = mask(w, h) { x, y -> x in 40..50 && y in 30..44 }
        for (grow in listOf(0, 3, 16, 24)) {
            val blend = Inpainting.blend(src, w, h, grow)
            val area = Inpainting.dilate(src, w, h, grow)
            for (i in src.indices) {
                if (src[i] == 1.toByte()) assertEquals("칠한 곳 $grow", 1f, blend[i], 1e-4f)
                if (area[i] == 0.toByte()) assertEquals("띠 밖 $grow", 0f, blend[i], 1e-4f)
            }
        }
        val drawn = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        val out = Inpainting.paste(white(w, h), drawn, Inpainting.blend(src, w, h, 16))
        assertEquals(Color.BLACK, out.getPixel(45, 36))
        assertEquals(Color.WHITE, out.getPixel(5, 5))
        assertTrue("경계는 섞인다", Color.red(out.getPixel(45, 53)) in 1..254)
    }

    @Test fun `구도 그림은 선만 남기거나 흑백으로 바꾼다`() {
        val picture = white(512, 512).also { Canvas(it).drawRect(250f, 0f, 254f, 512f, android.graphics.Paint().apply { color = Color.RED }) }
        val line = ControlMap.of(picture, "line")!!
        assertTrue("선은 검다", Color.red(line.getPixel(252, 200)) < 60)
        assertEquals("바탕은 희다", Color.WHITE, line.getPixel(100, 200))
        assertEquals(76, Color.green(ControlMap.of(picture, "gray")!!.getPixel(252, 200))) // 0.299 × 255
        assertEquals(null, ControlMap.of(picture, "depth"))
        val cut = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888).also { b -> b.eraseColor(Color.GREEN); Canvas(b).drawRect(400f, 0f, 1200f, 800f, android.graphics.Paint().apply { color = Color.BLUE }) }.cropTo(Size(512, 512))
        assertEquals(Size(512, 512), Size(cut.width, cut.height))
        assertEquals("가운데만 남는다", Color.BLUE, cut.getPixel(3, 256))
    }

    @Test fun `키우면 잘리고 줄이면 여백이 생긴다`() {
        val wide = Size(1600, 800)
        val square = Size(512, 512)
        fun lay(place: Placement, size: Size = square) = place.lay(wide.width, wide.height, size)
        assertEquals("가운데를 꼭 채운다", Placement.Laid(Rect(400, 0, 1200, 800), Rect(0, 0, 512, 512)), lay(Placement()))
        assertEquals(Rect(0, 0, 800, 800), lay(Placement(x = 0f)).cut)
        assertEquals(Rect(1200, 400, 1600, 800), lay(Placement(x = 1f, y = 1f, zoom = 2f)).cut)
        assertEquals("다 들어간다", Placement.Laid(Rect(0, 0, 1600, 800), Rect(0, 128, 512, 384)), lay(Placement(zoom = 0f)))
        assertEquals("아래에 붙인다", Rect(0, 256, 512, 512), lay(Placement(y = 1f, zoom = 0f)).at)
        val between = lay(Placement(zoom = 0.5f))
        assertTrue("조금 잘리고 조금 남는다: $between", between.cut.width() in 801..1599 && between.at.height() in 257..511)
        assertEquals("비율이 바뀌어도 다 들어간다", wide.width, lay(Placement(zoom = 0f), Size(832, 1216)).cut.width())
        // 배율로 바꿔도 이어진다
        assertEquals(0f, Placement().scaled(0.01f, 1600, 800, square).zoom, 1e-4f)
        assertEquals(Placement.MAX_ZOOM, Placement().scaled(99f, 1600, 800, square).zoom, 1e-4f)
        assertEquals(Placement().scale(1600, 800, square) * 0.8f, Placement().scaled(0.8f, 1600, 800, square).scale(1600, 800, square), 1e-4f)
        assertTrue(Placement.alike(1024, 1024, square) && !Placement.alike(1600, 800, square))
    }

    @Test fun `여백은 종류에 맞는 색으로 채운다`() {
        val size = Size(1216, 832)
        val (_, at) = Placement(zoom = 0f).lay(832, 1216, size)
        assertEquals(Rect(323, 0, 892, 832), at)
        val map = Bitmap.createBitmap(at.width(), at.height(), Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        for ((kind, color) in mapOf("gray" to Color.rgb(128, 128, 128), "line" to Color.WHITE, "depth" to Color.BLACK, "pose" to Color.BLACK, "as" to Color.RED)) {
            val out = map.onto(size, at, kind)
            assertEquals(size, Size(out.width, out.height))
            assertEquals(kind, listOf(color, Color.RED, Color.RED, color), listOf(10, 330, 885, 1205).map { out.getPixel(it, 400) })
        }
    }

    @Test fun `깊이는 가까울수록 밝고 가장 먼 곳이 검다`() {
        val map = ControlMap.depth(FloatArray(16) { 3f + it % 4 }, 4, Size(8, 4)) // 오른쪽이 가깝다
        assertEquals(Size(8, 4), Size(map.width, map.height))
        assertEquals(Color.BLACK, map.getPixel(0, 0))
        assertEquals(Color.WHITE, map.getPixel(7, 3))
        assertTrue(Color.red(map.getPixel(2, 1)) < Color.red(map.getPixel(5, 1)))
    }

    @Test fun `물건 마스크는 부스러기를 지우고 구멍을 메워 그림 크기로 키운다`() {
        val n = ObjectMask.LOW
        // 왼쪽 반이 물건. 그 안의 2×2 구멍과 밖의 3×3 부스러기는 없어져야 한다
        fun low(half: Int) = FloatArray(n * n) {
            val x = it % n
            val y = it / n
            val hole = x in 20..21 && y in 20..21
            val crumb = x in 200..202 && y in 100..102
            if (x < half && !hole || crumb) 4f else -4f
        }
        val found = ObjectMask.read(low(128) + low(64) + FloatArray(n * n) { -1f } + floatArrayOf(0.9f, 0.5f, 0.7f), Size(832, 1216))
        assertEquals("빈 후보는 빠지고 작은 것부터", listOf(208 * 1216, 416 * 1216), found.masks.map { m -> m.count { it.toInt() == 1 } })
        assertEquals("점수가 높은 것", 1, found.best)
        val mask = found.masks[1]
        assertEquals(listOf(1, 1, 0, 0), listOf(66 to 97, 415 to 1215, 416 to 0, 653 to 480).map { (x, y) -> mask[y * 832 + x].toInt() })
    }

    @Test fun `고른 물건은 마스크에 더해지고 다시 누르면 다른 후보로 바뀐다`() {
        val e = InpaintEditor(white(200, 100), null, null, sketch = false)
        fun on(x: Int, y: Int) = Color.alpha(e.region.getPixel(x, y)) >= 128
        fun box(r: Int) = mask(200, 100) { x, y -> x in 50 - r..50 + r && y in 50 - r..50 + r }
        e.line(150f, 50f, 160f, 50f)
        assertFalse(e.next(50f, 50f, 10f))
        e.put(50f, 50f, FoundObjects(listOf(box(5), box(20)), 1))
        assertEquals(2 to 2, e.candidate)
        assertTrue("칠해 둔 것은 남는다", on(155, 50) && on(65, 50) && !on(80, 50))
        assertFalse("먼 곳은 새로 찾는다", e.next(90f, 50f, 10f))
        assertTrue(e.next(52f, 50f, 10f))
        assertEquals(1 to 2, e.candidate)
        assertTrue("큰 후보는 걷히고 작은 것만 남는다", on(155, 50) && on(54, 50) && !on(65, 50))
        e.undo()
        assertTrue(on(65, 50))
        assertEquals("되돌리면 새로 찾는다", null, e.candidate)
        e.undo()
        assertTrue(on(155, 50) && !on(50, 50))
        e.put(10f, 10f, FoundObjects(emptyList(), 0))
        assertTrue(e.nothingFound)
    }

    private fun InpaintEditor.line(x0: Float, y0: Float, x1: Float, y1: Float) { start(x0, y0); move(x1, y1); end() }

    @Test fun `칠하고 지우고 되돌린다`() {
        val e = InpaintEditor(white(256, 256), null, null, sketch = false)
        fun region(x: Int, y: Int) = Color.alpha(e.region.getPixel(x, y))
        e.brushWidth = 20f
        e.line(50f, 50f, 150f, 50f)
        assertEquals(255, region(100, 50))
        assertEquals(0, region(100, 70))
        assertTrue(e.hasRegion && !e.hasPen)
        e.use(Color.RED)
        assertEquals(InpaintTool.PEN, e.tool)
        e.line(50f, 100f, 150f, 100f)
        assertEquals(Color.RED, e.pen.getPixel(100, 100))
        // 지우개는 방금 쓰던 층부터, 한 번 더 누르면 다른 층을 지운다
        e.choose(InpaintTool.ERASER)
        assertTrue(e.erasePen)
        e.choose(InpaintTool.ERASER)
        assertFalse(e.erasePen)
        e.line(0f, 50f, 256f, 50f)
        assertFalse(e.hasRegion)
        assertTrue(e.hasPen)
        e.undo()
        assertEquals(255, region(100, 50))
        e.clear()
        assertFalse(e.painted)
        e.undo()
        assertTrue(e.hasRegion && e.hasPen)
        e.redo()
        assertFalse(e.painted)
        e.undo(); e.undo(); e.undo()
        assertFalse(e.painted)
        assertFalse(e.canUndo)
        e.redo()
        assertEquals(255, region(100, 50))
        // 그리던 획을 그만두면 흔적이 없다
        e.choose(InpaintTool.REGION)
        e.start(200f, 200f); e.move(220f, 220f); e.cancel()
        assertEquals(0, region(210, 210))
        assertEquals(255, region(100, 50))
        // 스포이트
        e.picking = true
        e.pick(5f, 5f)
        assertEquals(Color.WHITE, e.color)
        assertFalse(e.picking)
    }
}
