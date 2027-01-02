package app.anima.phone.backend

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import app.anima.phone.R
import app.anima.phone.SaidException
import app.anima.phone.msg
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runInterruptible

/** 그림에서 누른 자리의 물건. 눈인지 얼굴인지 사람 전체인지 한 점으로는 알 수 없어 후보가 여럿이다. */
class FoundObjects(
    /** 그림과 같은 크기, 1이면 물건. 작은 것부터이고 빈 것은 없다 */
    val masks: List<ByteArray>,
    /** 가장 그럴듯한 것 */
    val best: Int,
)

/** 모델이 낸 것을 그림에 맞춘다. 식은 웹 아니마의 sam2.js와 같다. */
internal object ObjectMask {
    const val SIDE = 1024 // 모델이 보는 크기. 비율을 지키지 않고 맞춘다
    const val LOW = 256 // 마스크가 나오는 크기
    private const val N = LOW * LOW

    /** [out] = 후보 셋의 로짓과 점수 */
    fun read(out: FloatArray, size: Size): FoundObjects {
        val count = out.size / (N + 1)
        val all = List(count) { Triple(enlarge(tidy(out.copyOfRange(it * N, (it + 1) * N)), size.width, size.height), out[count * N + it], it) }
            .map { (mask, score, _) -> Triple(mask, score, mask.count { it.toInt() == 1 }) }.filter { it.third > 0 }.sortedBy { it.third }
        return FoundObjects(all.map { it.first }, all.indices.maxByOrNull { all[it].second } ?: 0)
    }

    /**
     * 잔구멍을 메우고 부스러기를 지운다. '이 언저리 전부' 같은 애매한 후보는 원본 모델도 격자처럼 얼룩진다.
     * 기준은 물건 넓이의 5%, 많아야 100칸이라 눈처럼 작은 물건은 그대로 남는다.
     */
    fun tidy(v: FloatArray): FloatArray {
        val limit = minOf(100.0, 0.05 * v.count { it > 0 })
        for (inside in listOf(false, true)) {
            val seen = BooleanArray(N)
            val cells = IntArray(N)
            for (start in 0 until N) {
                if (seen[start] || v[start] > 0 != inside) continue
                var count = 0
                fun add(i: Int) {
                    if (seen[i] || v[i] > 0 != inside) return
                    seen[i] = true
                    cells[count++] = i
                }
                add(start)
                var k = 0
                while (k < count) {
                    val i = cells[k++]
                    val x = i % LOW
                    if (x > 0) add(i - 1)
                    if (x < LOW - 1) add(i + 1)
                    if (i >= LOW) add(i - LOW)
                    if (i < N - LOW) add(i + LOW)
                }
                if (count < limit) for (j in 0 until count) v[cells[j]] = -v[cells[j]]
            }
        }
        return v
    }

    /** 쌍선형으로 키운 뒤 0보다 큰 곳 */
    fun enlarge(v: FloatArray, width: Int, height: Int): ByteArray {
        val out = ByteArray(width * height)
        fun at(i: Int, n: Int) = ((i + 0.5f) * LOW / n - 0.5f).coerceIn(0f, LOW - 1f)
        val xs = FloatArray(width) { at(it, width) }
        for (y in 0 until height) {
            val fy = at(y, height)
            val y0 = fy.toInt()
            val b = fy - y0
            val r0 = y0 * LOW
            val r1 = minOf(LOW - 1, y0 + 1) * LOW
            for (x in 0 until width) {
                val x0 = xs[x].toInt()
                val x1 = minOf(LOW - 1, x0 + 1)
                val a = xs[x] - x0
                if ((v[r0 + x0] * (1 - a) + v[r0 + x1] * a) * (1 - b) + (v[r1 + x0] * (1 - a) + v[r1 + x1] * a) * b > 0) out[y * width + x] = 1
            }
        }
        return out
    }
}

/** 물건 찾기와 깊이 추정을 하는 프로그램(runner/finder.cpp). 할 일 하나를 하고 바로 끝난다. [dir] = 출력을 적을 폴더 */
internal class FinderProcess(private val libs: File, private val dir: File) {
    /** 취소하면(스레드가 중단되면) 프로그램도 끝낸다. 출력을 파일로 받아 두어야 끝낼 때 막히지 않는다. */
    fun run(vararg args: String) {
        val said = File(dir, "said.txt")
        val process = ProcessBuilder("$libs/libanima_finder.so", *args).redirectErrorStream(true).redirectOutput(said)
            .apply { environment()["LD_LIBRARY_PATH"] = libs.path }.start()
        val code = try {
            process.waitFor()
        } finally {
            process.destroy()
        }
        if (code == 0) return
        // 128을 넘거나 음수면 시스템이 끝낸 것이다
        throw SaidException(if (code !in 1..127) msg(R.string.object_low_memory) else msg(R.string.object_failed, said.readText().trim().take(200)))
    }
}

/** 크기를 [side]×[side]로 맞춘 RGB 바이트 */
internal fun Bitmap.squareRgb(side: Int): ByteArray {
    val small = Bitmap.createScaledBitmap(this, side, side, true)
    val px = IntArray(side * side).also { small.getPixels(it, 0, side, 0, 0, side, side) }
    return ByteArray(px.size * 3) { (px[it / 3] shr (16 - 8 * (it % 3))).toByte() }
}

/**
 * 물건 찾기. 모델은 처음 쓸 때 따로 받는다(assets/objects.tsv).
 * 그림을 읽은 결과만 [cache]에 한 장 남고 프로그램은 바로 끝나, 그림을 만들 때의 메모리를 뺏지 않는다.
 */
internal class ObjectFinder(context: Context, libs: File, private val source: () -> String) {
    private val store by lazy {
        ModelStore(File(context.filesDir, "extra"), context.assets.open("objects.tsv").bufferedReader().use { ModelStore.parse(it.readText()) })
    }
    private val cache = File(context.cacheDir, "objects")
    private val finder = FinderProcess(libs, cache)

    fun missingBytes() = store.missing().sumOf { it.size }
    fun download(): Flow<ImportEvent> = store.download(ModelDownload(source()))

    private fun seen(key: String) = File(cache, "$key.seen")

    suspend fun read(picture: Bitmap, key: String) {
        val out = seen(key)
        runInterruptible(Dispatchers.IO) {
            if (out.exists()) return@runInterruptible
            cache.deleteRecursively()
            cache.mkdirs()
            val input = File(cache, "in.rgb").apply { writeBytes(picture.squareRgb(ObjectMask.SIDE)) }
            try {
                finder.run("read", "${store.dir}/$ENCODER", input.path, out.path)
            } finally {
                input.delete()
            }
        }
    }

    suspend fun find(key: String, x: Float, y: Float, size: Size): FoundObjects = runInterruptible(Dispatchers.IO) {
        val out = File(cache, "out.f32")
        finder.run("find", "${store.dir}/$DECODER", seen(key).path, "${x / size.width * ObjectMask.SIDE}", "${y / size.height * ObjectMask.SIDE}", out.path)
        val floats = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        ObjectMask.read(FloatArray(floats.remaining()).also { floats.get(it) }, size)
    }

    private companion object {
        const val ENCODER = "objects/sam2.enc.cpu.onnx"
        const val DECODER = "objects/sam2.dec.onnx"
    }
}
