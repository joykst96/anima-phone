package app.anima.phone.backend

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.net.Uri
import android.content.Context
import android.util.Size
import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

// 구도 제어와 인페인트에 넣는 그림을 만드는 계산. 식은 웹 아니마(anima-webgpu-next)의 control-map.js, inpaint.js와 같다.
// 그림을 줄이는 방법만 다르다(웹은 Lanczos, 여기는 절반씩 줄인 뒤 쌍선형).

/** 사진에 적힌 회전을 바로잡고, 투명한 곳은 흰색으로 채워 읽는다. @throws IOException 그림으로 읽을 수 없을 때 */
internal fun readPicture(context: Context, uri: Uri, maxSide: Int = 4096): Bitmap {
    val source = if (uri.scheme == "file") ImageDecoder.createSource(File(uri.path!!)) else ImageDecoder.createSource(context.contentResolver, uri)
    val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        var sample = 1
        while (maxOf(info.size.width, info.size.height) / sample > maxSide) sample *= 2
        decoder.setTargetSampleSize(sample)
    }
    val flat = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
    Canvas(flat).run { drawColor(Color.WHITE); drawBitmap(image, 0f, 0f, null) }
    image.recycle()
    return flat
}

/** 앱에서 만든 포즈. 그림 대신 장면을 적은 파일이라, 만들 그림의 크기가 바뀌어도 그 크기로 다시 그린다 */
internal const val POSE_FILE = ".pose"
internal val Uri.isPose get() = path?.endsWith(POSE_FILE) == true

internal object PoseAssets {
    private var rigs: PoseRigs? = null
    @Synchronized fun rigs(context: Context): PoseRigs = rigs ?: PoseRigs(
        context.assets.open("pose/mhr_bodies.json").bufferedReader().use { it.readText() },
        context.assets.open("pose/mhr_bodies.bin").use { it.readBytes() },
    ).also { rigs = it }
}

/** 구도 제어 그림에서 쓸 곳과, 그것이 만들 그림 안에서 차지할 곳 */
internal data class Placed(val picture: Bitmap, val at: Rect)

/**
 * 구도 제어에 쓸 그림을 [size]에 놓을 크기로 읽는다. 여백은 아직 없다. 따라 그릴 것을 뽑은 뒤에 [onto]로 채워야
 * 깊이나 선이 여백의 경계를 그림으로 보지 않는다. 앱에서 만든 포즈는 늘 [size]로 그린다. @throws IOException 읽을 수 없을 때
 */
internal fun readControl(context: Context, image: Uri, size: Size, place: Placement = Placement()): Placed {
    if (!image.isPose) {
        val whole = readPicture(context, image)
        val (cut, at) = place.lay(whole.width, whole.height, size)
        return Placed(whole.cutTo(cut, Size(at.width(), at.height())), at)
    }
    val scene = try {
        PoseScene.fromJson(JSONObject(File(image.path!!).readText()))
    } catch (e: JSONException) {
        throw IOException(e)
    }
    // 외곽선 굵기(4화소)는 1024급 그림에 맞춘 것이라, 작게 쓸 때도 크게 그려 줄인다
    val by = if (size.width * size.height < 700_000) 2 else 1
    val (w, h) = size.width * by to size.height * by
    return Placed(Bitmap.createBitmap(PoseRender.render(scene, w, h, PoseAssets.rigs(context)), w, h, Bitmap.Config.ARGB_8888).cropTo(size), Rect(0, 0, size.width, size.height))
}

/** 가운데를 [size]의 비율로 잘라 그 크기로 맞춘다. */
internal fun Bitmap.cropTo(size: Size) = cutTo(Placement().lay(width, height, size).cut, size)

private fun Bitmap.cutTo(cut: Rect, size: Size): Bitmap {
    if (width == size.width && height == size.height && cut.width() == width && cut.height() == height) return this
    var image = Bitmap.createBitmap(this, cut.left, cut.top, cut.width(), cut.height())
    while (image.width >= size.width * 2 && image.height >= size.height * 2) { // 한 번에 줄이면 계단이 생긴다
        image = Bitmap.createScaledBitmap(image, image.width / 2, image.height / 2, true)
    }
    return Bitmap.createScaledBitmap(image, size.width, size.height, true)
}

/** 따라 그릴 그림을 [size]의 [at]에 놓고 남는 곳을 채운다 */
internal fun Bitmap.onto(size: Size, at: Rect, kind: String): Bitmap {
    if (width == size.width && height == size.height) return this
    val out = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(ControlMap.blank(this, kind))
    canvas.drawBitmap(this, at.left.toFloat(), at.top.toFloat(), null)
    return out
}

internal object ControlMap {
    /**
     * 여백을 채울 색. PC에서 그려 보고 골랐다: 흑백을 검정으로, 선화를 회색이나 검정으로 채우면 그 자리에 어두운 띠나 구조물을 그린다. 선화의 흰색은 선이 없는 곳, 깊이의 검정은 가장 먼 곳이다.
     * 그대로 쓰는 그림은 흰 종이일 수도 검은 바탕일 수도 있어 가장자리의 색(가운데값)을 쓴다
     */
    fun blank(map: Bitmap, kind: String): Int = when (kind) {
        "gray" -> Color.rgb(128, 128, 128)
        "line" -> Color.WHITE
        "as" -> {
            val edge = (0 until map.width).flatMap { listOf(map.getPixel(it, 0), map.getPixel(it, map.height - 1)) } +
                (0 until map.height).flatMap { listOf(map.getPixel(0, it), map.getPixel(map.width - 1, it)) }
            fun middle(part: (Int) -> Int) = edge.map(part).sorted()[edge.size / 2]
            Color.rgb(middle(Color::red), middle(Color::green), middle(Color::blue))
        }
        else -> Color.BLACK
    }

    /** [picture]에서 따라 그릴 것만 남긴 그림. 모델이 있어야 만드는 것([kind] = depth)이면 null */
    fun of(picture: Bitmap, kind: String): Bitmap? = when (kind) {
        "gray" -> gray(luma(picture), picture.width, picture.height)
        "line" -> line(picture)
        "as", "pose" -> picture
        else -> null
    }

    /** [depth] = 모델이 낸 [side]×[side]의 깊이(클수록 가깝다). 가까울수록 밝게, 가장 먼 곳이 검은색이 되게 [size]로 맞춘다 */
    fun depth(depth: FloatArray, side: Int, size: Size): Bitmap {
        val lo = depth.min()
        val range = (depth.max() - lo).coerceAtLeast(1e-6f)
        val small = gray(FloatArray(depth.size) { (depth[it] - lo) / range * 255 }, side, side)
        return Bitmap.createScaledBitmap(small, size.width, size.height, true)
    }

    private fun luma(b: Bitmap): FloatArray {
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        return FloatArray(px.size) { i -> 0.299f * Color.red(px[i]) + 0.587f * Color.green(px[i]) + 0.114f * Color.blue(px[i]) }
    }

    private fun gray(v: FloatArray, w: Int, h: Int): Bitmap {
        val px = IntArray(v.size) { i -> v[i].roundToInt().coerceIn(0, 255).let { Color.rgb(it, it, it) } }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** 밝기를 주변 평균으로 나눠 선만 남긴다(흰 바탕에 검은 선). 선 굵기가 그림 크기를 따라가게 흐리는 폭을 짧은 변에 맞춘다 */
    private fun line(b: Bitmap): Bitmap {
        val s = minOf(b.width, b.height) / 1024f
        val fine = blur(luma(b), b.width, b.height, 0.8f * s + 0.2f)
        val wide = blur(fine, b.width, b.height, 4 * s)
        val out = FloatArray(fine.size) { i ->
            val d = 1 - (fine[i] + 8) / (wide[i] + 8) // 8: 어두운 면의 잡음을 선으로 키우지 않게
            255 * (1 - ((d - 0.03f) * 6).coerceIn(0f, 1f))
        }
        return gray(out, b.width, b.height)
    }

    private fun blur(v: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
        val r = maxOf(1, ceil(sigma * 3).toInt())
        val kernel = FloatArray(2 * r + 1) { exp(-(it - r) * (it - r) / (2 * sigma * sigma)) }
        val sum = kernel.sum()
        for (i in kernel.indices) kernel[i] /= sum
        fun pass(src: FloatArray, n: Int, lines: Int, step: Int, line: Int): FloatArray {
            val out = FloatArray(src.size)
            for (j in 0 until lines) for (i in 0 until n) {
                var s = 0f
                for (d in -r..r) s += kernel[d + r] * src[j * line + (i + d).coerceIn(0, n - 1) * step]
                out[j * line + i * step] = s
            }
            return out
        }
        return pass(pass(v, w, h, 1, w), h, w, w, 1)
    }
}

/** 인페인트의 마스크. 값은 화소마다 0 또는 1이고, 1이 다시 그릴 곳이다. */
internal object Inpainting {
    /** 넓히는 폭의 범위와 기본값(화소) */
    val GROW = 0..64
    const val DEFAULT_GROW = 16

    /** 사용자가 칠한 [region]과 펜으로 그린 [pen]을 합친다. */
    fun mask(region: Bitmap?, pen: Bitmap?, size: Size): ByteArray {
        val out = ByteArray(size.width * size.height)
        val px = IntArray(out.size)
        fun add(layer: Bitmap, least: Int) {
            layer.getPixels(px, 0, size.width, 0, 0, size.width, size.height)
            for (i in px.indices) if (Color.alpha(px[i]) >= least) out[i] = 1
        }
        region?.let { add(it, 128) }
        pen?.let { add(it, 8) }
        return out
    }

    /** 반지름 [r]의 정사각형으로 넓힌다. 줄마다 가장 가까운 칠한 곳까지의 거리를 앞뒤로 잰다 */
    fun dilate(mask: ByteArray, w: Int, h: Int, r: Int): ByteArray {
        if (r <= 0) return mask
        fun pass(src: ByteArray, n: Int, lines: Int, step: Int, line: Int): ByteArray {
            val out = ByteArray(src.size)
            for (j in 0 until lines) {
                val at = j * line
                var last = -r - 1
                for (i in 0 until n) {
                    if (src[at + i * step] != 0.toByte()) last = i
                    if (i - last <= r) out[at + i * step] = 1
                }
                last = n + r
                for (i in n - 1 downTo 0) {
                    if (src[at + i * step] != 0.toByte()) last = i
                    if (last - i <= r) out[at + i * step] = 1
                }
            }
            return out
        }
        return pass(pass(mask, w, h, 1, w), h, w, w, 1)
    }

    /** 결과를 얹는 비율. 칠한 곳에서 1이고 [grow]만큼 넓힌 띠 안에서 0까지 내려간다. 띠 밖은 늘 0이다 */
    fun blend(mask: ByteArray, w: Int, h: Int, grow: Int): FloatArray {
        val r = grow shr 2 // 반지름 r로 두 번 흐리면 2r까지 번진다: 칠한 곳 + 2r에서 시작해 + 4r(grow 이하)에서 끝난다
        val from = dilate(mask, w, h, 2 * r).let { m -> FloatArray(m.size) { m[it].toFloat() } }
        return if (r == 0) from else boxMean(boxMean(from, w, h, r), w, h, r)
    }

    private fun boxMean(v: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        fun pass(src: FloatArray, n: Int, lines: Int, step: Int, line: Int): FloatArray {
            val out = FloatArray(src.size)
            val sum = DoubleArray(n + 1)
            for (j in 0 until lines) {
                for (i in 0 until n) sum[i + 1] = sum[i] + src[j * line + i * step]
                for (i in 0 until n) {
                    val lo = maxOf(0, i - r)
                    val hi = minOf(n, i + r + 1)
                    out[j * line + i * step] = ((sum[hi] - sum[lo]) / (hi - lo)).toFloat()
                }
            }
            return out
        }
        return pass(pass(v, w, h, 1, w), h, w, w, 1)
    }

    /** 칠하지 않은 곳을 [original]의 화소로 되돌린다. VAE를 한 번 거치며 흐려지는 것을 막는다 */
    fun paste(original: Bitmap, drawn: Bitmap, blend: FloatArray): Bitmap {
        val w = original.width
        val h = original.height
        val a = IntArray(w * h).also { original.getPixels(it, 0, w, 0, 0, w, h) }
        val b = IntArray(w * h).also { drawn.getPixels(it, 0, w, 0, 0, w, h) }
        for (i in a.indices) {
            val t = blend[i]
            if (t <= 0f) continue
            fun mix(from: Int, to: Int) = (from + (to - from) * t).roundToInt().coerceIn(0, 255)
            a[i] = Color.rgb(mix(Color.red(a[i]), Color.red(b[i])), mix(Color.green(a[i]), Color.green(b[i])), mix(Color.blue(a[i]), Color.blue(b[i])))
        }
        return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888)
    }

    /** 층(마스크, 펜)을 읽는다. 아직 없으면 null. @throws IOException 파일이 깨졌을 때 */
    fun layer(file: Uri?): Bitmap? {
        val path = file?.path ?: return null
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inMutable = true }) ?: throw IOException("층을 읽지 못함: $path")
    }

    /** [use]의 원본, 펜까지 그린 그림, 다시 그릴 곳 */
    class Input(val original: Bitmap, val picture: Bitmap, val mask: ByteArray)

    fun read(context: Context, use: InpaintUse): Input {
        val original = readPicture(context, use.image)
        val size = Size(original.width, original.height)
        val pen = layer(use.pen)
        val picture = original.copy(Bitmap.Config.ARGB_8888, true)
        if (pen != null) Canvas(picture).drawBitmap(pen, 0f, 0f, null)
        val mask = if (use.sketch) ByteArray(size.width * size.height) { 1 } else mask(layer(use.region), pen, size)
        return Input(original, picture, mask)
    }
}

/** 칠하는 층을 다루는 붓. 지울 때는 칠한 것을 걷어 낸다 */
internal fun brush(color: Int, width: Float, erase: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color
    strokeWidth = width
    strokeCap = Paint.Cap.ROUND
    style = Paint.Style.STROKE
    if (erase) xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
}

/** [from]의 [rect]만 떼어 낸다. 되돌리기에 쓴다 */
internal fun cut(from: Bitmap, rect: Rect): Bitmap = Bitmap.createBitmap(from, rect.left, rect.top, rect.width(), rect.height())
