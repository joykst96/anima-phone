package app.anima.phone.backend

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import android.util.Size
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * S23+의 NPU로 그리는 진짜 백엔드. 계산은 [EngineProcess]가 하고, 여기서는 요청을 작업 파일로 옮기고 진행 상황을 되돌린다.
 *
 * 엔진은 그림 한 장마다 새로 뜬다. 모델이 약 3.7GB라, 올린 채 두면 다음 장의 준비와 디코드가 느려지고 다른 앱들이 종료된다(실측).
 */
class NpuBackend(private val context: Context) : AnimaBackend {
    private val store by lazy { ModelStore(context) }

    /** 모델을 받는 주소. 저장소를 고쳐도 이 앱에 맞는 판을 받도록 커밋까지 적혀 있다(legal/upload.py가 쓴다) */
    private val modelSource by lazy { context.assets.open("model_source.txt").bufferedReader().use { it.readText().trim() } }
    private val work = File(context.cacheDir, "engine")
    private val loraDir = File(work, "loras")
    private val libs = File(context.applicationInfo.nativeLibraryDir)
    private val busy = AtomicBoolean(false)

    override suspend fun capabilities(): Capabilities = withContext(Dispatchers.IO) {
        val missing = store.missing()
        val models = store.models.map { ModelChoice(it, LABELS[it] ?: it, store.missing(it).isEmpty(), store.missing(it).sumOf { f -> f.size }, store.ownBytes(it)) }
        Capabilities(
            sizes = SIZES.flatMap { g -> g.options.map { it.size } },
            plans = listOf(Plan("sp8", "기본", 8, 24)),
            deviceSupported = Build.SOC_MODEL in SOCS,
            refModes = MODES.map { it.mode },
            loraRankLimit = 64,
            modelReady = models.any { it.ready },
            missingFiles = missing.map { it.path },
            modelBytes = store.totalBytes(),
            missingBytes = missing.sumOf { it.size },
            maxReferences = RefPlan.MAX_IMAGES,
            twoCharacters = TwoCharacters(RefPlan.MAX_CHARACTERS, 32),
            modelPage = modelSource.substringBefore("/resolve/"),
            sizeGroups = SIZES,
            models = models,
        )
    }

    override suspend fun inspectLora(file: Uri): LoraInfo = withContext(Dispatchers.IO) {
        val name = displayName(file)
        val lora = try {
            LoraFile.read(localLora(file).first)
        } catch (e: Exception) { // 제공 앱이 SecurityException 등을 내기도 한다
            if (e is CancellationException) throw e
            Log.w(TAG, "LoRA를 읽지 못함", e)
            return@withContext LoraInfo(name, 0, false, "safetensors 형식의 LoRA 파일이 아닙니다.")
        }
        when {
            lora.problem != null -> LoraInfo(name, lora.rank, false, lora.problem)
            lora.rank > 64 -> LoraInfo(name, lora.rank, false, "랭크가 상한 64보다 큽니다.")
            else -> LoraInfo(name, lora.rank, true, null)
        }
    }

    override fun generate(req: GenRequest): Flow<GenEvent> = flow {
        if (!busy.compareAndSet(false, true)) {
            emit(GenEvent.Failed(ErrorCode.INTERNAL, "이미 다른 그림을 만들고 있습니다."))
            return@flow
        }
        var engine: EngineProcess? = null
        try {
            val caps = capabilities()
            if (!caps.deviceSupported) throw Failure(ErrorCode.UNSUPPORTED_DEVICE, "이 기기(${Build.SOC_MODEL})의 NPU는 지원하지 않습니다.")
            val model = req.modelId.ifEmpty { ModelStore.FIRST }
            val choice = caps.models.find { it.id == model } ?: throw Failure(ErrorCode.INTERNAL, "모르는 모델입니다: $model")
            if (!choice.ready) throw Failure(ErrorCode.MODEL_MISSING, "${choice.label} 모델 파일이 없습니다.")
            if (req.size !in caps.sizes) throw Failure(ErrorCode.INTERNAL, "그릴 수 없는 크기입니다: ${req.size}")
            val clock = Fraction(req)
            var last = GenEvent.Progress(Stage.TEXT, 0, 0, 0f)
            emit(last)
            val job = withContext(Dispatchers.IO) { writeJob(req) }
            // 띄우는 도중에 취소돼도 finally가 끝낼 수 있게, 돌려받기 전에 적어 둔다
            val e = withContext(Dispatchers.IO) { EngineProcess(libs, store.dir, work, job) { Log.i(TAG, it) }.also { engine = it } }
            val timings = linkedMapOf<Stage, Long>()
            var cut = false
            while (true) {
                val line = try {
                    withTimeoutOrNull(SILENCE_MILLIS) { e.lines.receive() } ?: throw Failure(ErrorCode.INTERNAL, "엔진이 응답하지 않아 멈췄습니다.")
                } catch (_: ClosedReceiveChannelException) {
                    throw Failure(ErrorCode.LOW_MEMORY, "그리는 중에 엔진이 종료됐습니다.")
                }
                val word = line.split(' ', limit = 4)
                when (word[0]) {
                    "@p" -> {
                        val named = Stage.valueOf(word[1])
                        val step = word[2].toInt()
                        val total = word[3].toInt()
                        // 참조 그림은 모델을 올린 뒤에 한 번 더 읽는다(2초). 화면이 되돌아가지 않게 모델 올리기로 친다
                        val stage = if (named == Stage.REFERENCE && step > total / 2) Stage.LOAD else named
                        val sampling = stage == Stage.SAMPLE
                        last = GenEvent.Progress(stage, if (sampling) step else 0, if (sampling) total else 0, clock.at(named, step), last.preview)
                        emit(last)
                    }
                    "@v" -> withContext(Dispatchers.IO) { readPreview() }?.let {
                        last = last.copy(preview = it)
                        emit(last)
                    }
                    "@cut" -> cut = true
                    "@t" -> timings.merge(Stage.valueOf(word[1]), word[2].toLong(), Long::plus)
                    "@fail" -> throw Failure(ErrorCode.valueOf(word[1]), line.substringAfter("${word[1]} "))
                    "@done" -> {
                        emit(GenEvent.Done(withContext(Dispatchers.IO) { readImage(req.size) }, req.seed, timings, cut))
                        return@flow
                    }
                }
            }
        } catch (f: Failure) {
            emit(GenEvent.Failed(f.code, f.text))
        } finally {
            // 취소했을 때: NPU가 계산 중이면 그 계산(최대 3초쯤)이 끝난 뒤에 멈춘다. 다음 장이 겹치지 않게 끝날 때까지 기다린다
            // 취소된 뒤에는 withContext가 돌아오면서 다시 취소로 끝나 그 아랫줄이 돌지 않는다. 그래서 안에서 푼다
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    engine?.stop()
                } finally {
                    busy.set(false)
                }
            }
        }
    }

    override fun estimateSeconds(req: GenRequest): Int = Fraction(req).seconds

    override fun importModels(folder: Uri, modelId: String) = putModels { store.import(modelId.ifEmpty { ModelStore.FIRST }) { ModelStore.list(context, folder) } }

    override fun downloadModels(modelId: String) = putModels { store.download(ModelDownload(modelSource), modelId.ifEmpty { ModelStore.FIRST }) }

    override suspend fun deleteModel(modelId: String): Boolean {
        if (modelId !in store.models || !busy.compareAndSet(false, true)) return false
        try {
            withContext(NonCancellable + Dispatchers.IO) { store.delete(modelId) }
        } finally {
            busy.set(false)
        }
        return true
    }

    private fun putModels(work: () -> Flow<ImportEvent>): Flow<ImportEvent> = flow {
        if (!busy.compareAndSet(false, true)) return@flow emit(ImportEvent.Failed("그림을 만들거나 모델을 넣는 중에는 할 수 없습니다."))
        try {
            emitAll(work())
        } finally {
            busy.set(false)
        }
    }

    private fun writeJob(req: GenRequest): File {
        work.mkdirs()
        val modes = req.references.map { r -> MODES.find { it.mode.id == r.mode } ?: throw Failure(ErrorCode.INTERNAL, "모르는 참조 방식입니다: ${r.mode}") }
        val two = req.twoCharacters && modes.any { it.mode.character }
        if (modes.size > RefPlan.MAX_IMAGES) throw Failure(ErrorCode.INTERNAL, "참조 그림은 ${RefPlan.MAX_IMAGES}장까지입니다.")
        if (two && modes.count { it.mode.character } > RefPlan.MAX_CHARACTERS) throw Failure(ErrorCode.INTERNAL, "두 캐릭터를 켜면 캐릭터 그림은 ${RefPlan.MAX_CHARACTERS}장까지입니다.")
        val base = if (modes.isEmpty()) "g_none" else if (two) "g_duo" else "g_tgt"
        val lines = mutableListOf(
            "seed ${req.seed}", "size ${req.size.width} ${req.size.height}",
            // 512급은 작은 그래프 하나로 처음부터 끝까지 그린다. 1024급은 앞 5스텝을 절반 크기로 그린다
            "plan ${if (small(req.size)) "lo8" else req.planId}", "base $base", "out ${File(work, "out.rgba")}",
        )
        // 0.2판은 모델 폴더에 그대로 있다
        if (req.modelId.isNotEmpty() && req.modelId != ModelStore.FIRST) lines += "model ${req.modelId}"
        File(work, "prompt.txt").run { writeText(req.prompt); lines += "prompt $this" }
        if (req.negativePrompt.isNotBlank()) File(work, "negative.txt").run { writeText(req.negativePrompt); lines += "neg $this 1" }
        val used = req.loras.filter { it.strength != 0f }.mapIndexed { i, use ->
            val (file, id) = try {
                localLora(use.file)
            } catch (e: Exception) {
                throw Failure(ErrorCode.LORA_UNSUPPORTED, "LoRA 파일을 열지 못했습니다: ${displayName(use.file)}")
            }
            val lora = try {
                LoraFile.read(file)
            } catch (_: IOException) {
                throw Failure(ErrorCode.LORA_UNSUPPORTED, "safetensors 형식의 LoRA 파일이 아닙니다.")
            }
            lora.problem?.let { throw Failure(ErrorCode.LORA_UNSUPPORTED, it) }
            val table = File(work, "lora$i.tab").apply { writeText(lora.table) }
            lines += "lora $file $table ${use.strength}"
            file to "$id:${use.strength}"
        }
        if (used.isNotEmpty()) lines += "loraid ${used.joinToString(",") { it.second }}"
        val shares = RefPlan.shares(modes.map { !it.mode.character })
        req.references.forEachIndexed { i, ref ->
            val out = File(work, "ref$i.rgb")
            try {
                writeRgb(ref.image, out)
            } catch (e: IOException) {
                throw Failure(ErrorCode.BAD_IMAGE, if (modes.size > 1) "참조 그림 ${i + 1}을 읽지 못했습니다." else "참조 그림을 읽지 못했습니다.")
            }
            val mode = modes[i]
            // 두 캐릭터: 캐릭터용 변조값이 옷과 눈 색을 더 잘 지킨다. 읽는 블록은 원본 SnapRef처럼 줄이지 않는다
            val duo = two && mode.mode.character
            lines += "ref $out ${if (duo) "refmods_char.bin" else mode.mods} ${if (duo) "r_duo" else mode.ref} ${shares[i].tokens} ${if (duo) "all" else mode.read} ${shares[i].bias}"
        }
        // 다시 쓰는 것은 그림을 인코딩한 값뿐이라 그림과 크기(자리 수)만 같으면 된다
        if (modes.isNotEmpty()) lines += "refid ${hash(req.references.mapIndexed { i, r -> "${r.image} ${r.image.path?.let(::File)?.lastModified()} ${shares[i].tokens}" }.joinToString())}"
        return File(work, "job.txt").apply { writeText(lines.joinToString("\n", postfix = "\n")) }
    }

    /** 엔진은 content:// 주소를 못 여니 앱 안에 사본을 둔다. 파일과, 내용을 가리키는 열쇠를 돌려준다. */
    @Synchronized
    private fun localLora(uri: Uri): Pair<File, String> {
        val (size, modified) = if (uri.scheme == "file") File(uri.path!!).let { it.length() to it.lastModified() } else stamp(uri)
        val id = hash("$uri $size $modified")
        val file = File(loraDir, id)
        if (!file.exists()) {
            loraDir.mkdirs()
            // 오래 안 쓴 사본부터 지워 몇 개만 남긴다
            loraDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(LORA_COPIES - 1)?.forEach { it.delete() }
            val part = File(loraDir, "$id.part")
            try {
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("열 수 없음")
                input.use { from -> part.outputStream().use(from::copyTo) }
                if (!part.renameTo(file)) throw IOException("사본을 만들지 못함")
            } finally {
                part.delete()
            }
        }
        file.setLastModified(System.currentTimeMillis())
        return file to id
    }

    private fun stamp(uri: Uri): Pair<Long, Long> =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            fun long(name: String) = c.getColumnIndex(name).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong) ?: 0L
            if (c.moveToFirst()) long(OpenableColumns.SIZE) to long(DocumentsContract.Document.COLUMN_LAST_MODIFIED) else null
        } ?: (0L to 0L)

    /** 가로·세로(int 둘)와 RGB. 크기 맞추기는 엔진이 한다. 투명한 곳은 흰색으로 둔다. */
    private fun writeRgb(uri: Uri, out: File) {
        val source = if (uri.scheme == "file") ImageDecoder.createSource(File(uri.path!!)) else ImageDecoder.createSource(context.contentResolver, uri)
        val image = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            var sample = 1
            while (maxOf(info.size.width, info.size.height) / sample > MAX_SIDE) sample *= 2
            decoder.setTargetSampleSize(sample)
        }
        val flat = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        Canvas(flat).run { drawColor(Color.WHITE); drawBitmap(image, 0f, 0f, null) }
        image.recycle()
        val row = IntArray(flat.width)
        val bytes = ByteArray(flat.width * 3)
        out.outputStream().buffered(1 shl 16).use { o ->
            o.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(flat.width).putInt(flat.height).array())
            for (y in 0 until flat.height) {
                flat.getPixels(row, 0, flat.width, 0, y, flat.width, 1)
                for (x in row.indices) {
                    bytes[x * 3] = (row[x] shr 16).toByte()
                    bytes[x * 3 + 1] = (row[x] shr 8).toByte()
                    bytes[x * 3 + 2] = row[x].toByte()
                }
                o.write(bytes)
            }
        }
        flat.recycle()
    }

    /** 스텝 미리보기: 너비·높이(int32) + RGBA. 없어도 그림에는 영향이 없으니 실패하면 건너뛴다 */
    private fun readPreview(): Bitmap? = try {
        val data = ByteBuffer.wrap(File(work, "preview.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        Bitmap.createBitmap(data.getInt(), data.getInt(), Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(data.slice()) }
    } catch (e: Exception) {
        Log.w(TAG, "미리보기를 읽지 못함", e)
        null
    }

    private fun readImage(size: Size): Bitmap {
        val file = File(work, "out.rgba")
        return Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(ByteBuffer.wrap(file.readBytes()))
            file.delete()
        }
    }

    private fun displayName(file: Uri): String {
        val fromProvider = if (file.scheme != "content") null else try {
            context.contentResolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (_: RuntimeException) {
            null
        }
        return (fromProvider ?: file.lastPathSegment ?: "LoRA").substringAfterLast('/').removeSuffix(".safetensors")
    }

    private fun hash(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    private class Failure(val code: ErrorCode, val text: String) : Exception(text)

    /** 단계마다 걸리는 시간(실측)으로 전체에서 얼마나 왔는지를 어림한다. 건너뛴 단계는 뛰어넘을 뿐, 뒤로 가지는 않는다. */
    private class Fraction(req: GenRequest) {
        private val parts = buildList {
            val refs = req.references.size
            add(Triple(Stage.TEXT, 0, 3300L))
            if (req.loras.isNotEmpty()) add(Triple(Stage.LORA, 0, 400L))
            repeat(refs) { add(Triple(Stage.REFERENCE, it + 1, 7500L / refs)) }
            repeat(2) { add(Triple(Stage.LOAD, it + 1, 2900L)) }
            repeat(refs) { add(Triple(Stage.REFERENCE, refs + it + 1, 1200L)) }
            // 6번째 스텝은 1024²용 그래프로 바꿔 올리는 시간(약 4초)이 든다
            if (small(req.size)) repeat(8) { add(Triple(Stage.SAMPLE, it + 1, 950L)) }
            else repeat(8) { add(Triple(Stage.SAMPLE, it + 1, if (it < 5) 950L else if (it == 5) 8500L else 4800L)) }
            add(Triple(Stage.DECODE, 0, 1000L))
        }
        private val total = parts.sumOf { it.third }.toFloat()
        private var last = 0f
        val seconds get() = (total / 1000).roundToInt()

        fun at(stage: Stage, step: Int): Float {
            val i = parts.indexOfFirst { it.first == stage && it.second == step }
            if (i >= 0) last = maxOf(last, parts.take(i).sumOf { it.third } / total)
            return last
        }
    }

    /** [mods] = 참조를 읽을 때의 변조값, [ref] = 그때 쓰는 LoRA 묶음, [read] = 참조를 보는 블록 범위(char = 14~20, all = 0~20) */
    private class Mode(val mode: RefMode, val mods: String, val ref: String, val read: String)

    private companion object {
        const val TAG = "AnimaEngine"
        const val LORA_COPIES = 6
        const val MAX_SIDE = 4096

        /** 엔진이 이만큼 아무 말이 없으면 멈춘 것으로 본다. 정상일 때 가장 긴 침묵은 글 처리다: 보통 3초지만 600토큰을 느린 코어에서 하면 59초가 걸렸다 */
        const val SILENCE_MILLIS = 120_000L

        /** 512² 그래프(1,024토큰) 하나로 그릴 수 있는 크기 */
        fun small(size: Size) = size.width * size.height <= 512 * 512

        /**
         * 크기는 모두 32의 배수이고, 토큰(16×16화소)이 512급은 1,024개, 1024급은 4,096개 이하여야 한다(그래프의 토큰 수가 정해져 있다).
         * 768급은 큰 그래프를 써야 해서 1024급보다 빠르지 않아 넣지 않았고, 1280급은 6,400토큰짜리 그래프가 따로 있어야 한다.
         */
        val SIZES = listOf(
            SizeGroup("1024", "1024급", 29, listOf(
                SizeOption("1:1", Size(1024, 1024)), SizeOption("2:3", Size(832, 1216)), SizeOption("3:2", Size(1216, 832)),
                SizeOption("9:16", Size(768, 1344)), SizeOption("16:9", Size(1344, 768)),
            )),
            SizeGroup("512", "512급", 15, listOf(
                SizeOption("1:1", Size(512, 512)), SizeOption("2:3", Size(384, 576)), SizeOption("3:2", Size(576, 384)),
                SizeOption("9:16", Size(384, 672)), SizeOption("16:9", Size(672, 384)),
            )),
        )
        val LABELS = mapOf("turbo-v0.2" to "터보 0.2", "turbo-v1.1" to "터보 1.1", "turbo-v1.2" to "터보 1.2", "turbo-v1.2b" to "터보 1.2b")

        /** NPU 세대가 HTP v73인 칩. 컴파일해 둔 모델이 이 세대 전용이다. */
        val SOCS = setOf("SM8550")
        val MODES = listOf(
            Mode(RefMode("char", "캐릭터", true, 64), "refmods_char.bin", "r_ref", "char"),
            Mode(RefMode("char_style", "캐릭터+스타일", true, 64), "refmods_cs.bin", "r_ref", "all"),
            Mode(RefMode("style", "스타일", false, 64), "refmods_style.bin", "r_style", "all"),
        )
    }
}
