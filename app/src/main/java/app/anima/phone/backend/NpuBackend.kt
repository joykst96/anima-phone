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
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.SaidException
import app.anima.phone.msg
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val finder = ObjectFinder(context, libs) { modelSource }
    private val maps = File(context.cacheDir, "maps") // 깊이 추정이 쓰는 폴더. 마지막 그림의 결과만 남는다
    private val mapping = Mutex()

    private val chip = Chip.of(Build.SOC_MODEL)

    override suspend fun capabilities(): Capabilities = withContext(Dispatchers.IO) {
        val missing = store.missing()
        val models = store.models.map { ModelChoice(it, Names.model(it), store.missing(it).isEmpty(), store.missing(it).sumOf { f -> f.size }, store.ownBytes(it), store.keptBytes(it), sparse = store.has(it, "ps0_1024.onnx"), guidedFull = store.has(it, "pl0_1024.onnx")) }
        Capabilities(
            sizes = SIZES.flatMap { g -> g.options.map { it.size } },
            // sp8 = 절반 크기로 5스텝, 원래 크기로 3스텝. full8 = 원래 크기로 8스텝
            plans = listOf(Plan("sp8", Names.plan("sp8"), 8, 18, speed = true), Plan("full8", Names.plan("full8"), 8, 33, guided = false, speed = false)),
            deviceSupported = chip != Chip.UNSUPPORTED,
            refModes = MODES.map { it.mode },
            loraRankLimit = RANK_LIMIT,
            modelReady = models.any { it.ready },
            missingFiles = missing.map { it.path },
            modelBytes = store.totalBytes(),
            missingBytes = missing.sumOf { it.size },
            maxReferences = RefPlan.MAX_IMAGES,
            twoCharacters = TwoCharacters(RefPlan.MAX_CHARACTERS, 32),
            modelPage = modelSource.substringBefore("/resolve/"),
            sizeGroups = SIZES,
            models = models,
            controlKinds = if (store.has(lite("any"))) Names.CONTROLS else emptyList(),
            inpaint = store.has(lite("inpaint")),
            objects = true,
            compatible = chip == Chip.COMPATIBLE,
        )
    }

    override suspend fun inspectLora(file: Uri): LoraInfo = withContext(Dispatchers.IO) {
        val name = displayName(file)
        val lora = try {
            LoraFile.read(localLora(file).first)
        } catch (e: Exception) { // 제공 앱이 SecurityException 등을 내기도 한다
            if (e is CancellationException) throw e
            Log.w(TAG, "LoRA를 읽지 못함", e)
            return@withContext LoraInfo(name, 0, false, LoraProblem.NOT_SAFETENSORS)
        }
        when {
            lora.problem != null -> LoraInfo(name, lora.rank, false, lora.problem)
            lora.rank > RANK_LIMIT -> LoraInfo(name, lora.rank, false, LoraProblem.RANK)
            else -> LoraInfo(name, lora.rank, true, null)
        }
    }

    override fun generate(req: GenRequest): Flow<GenEvent> = flow {
        if (!busy.compareAndSet(false, true)) {
            emit(GenEvent.Failed(ErrorCode.INTERNAL, msg(R.string.fail_busy)))
            return@flow
        }
        var engine: EngineProcess? = null
        try {
            val caps = capabilities()
            if (!caps.deviceSupported) throw Failure(ErrorCode.UNSUPPORTED_DEVICE, msg(R.string.fail_npu, Build.SOC_MODEL))
            val model = req.modelId.ifEmpty { ModelStore.FIRST }
            val choice = caps.models.find { it.id == model } ?: throw Failure(ErrorCode.INTERNAL, msg(R.string.fail_model, model))
            if (!choice.ready) throw Failure(ErrorCode.MODEL_MISSING, msg(R.string.fail_model_files, choice.label))
            if (req.size !in caps.sizes) throw Failure(ErrorCode.INTERNAL, msg(R.string.fail_size, req.size))
            val clock = Fraction(req)
            var last = GenEvent.Progress(Stage.TEXT, 0, 0, 0f)
            emit(last)
            val edit = req.inpaint?.let { withContext(Dispatchers.IO) { readEdit(it, req.size) } }
            val job = withContext(Dispatchers.IO) { writeJob(req, edit) }
            // 띄우는 도중에 취소돼도 finally가 끝낼 수 있게, 돌려받기 전에 적어 둔다
            val e = withContext(Dispatchers.IO) { EngineProcess(libs, store.dir, work, job) { Log.i(TAG, it) }.also { engine = it } }
            val timings = linkedMapOf<Stage, Long>()
            var cut = false
            while (true) {
                val line = try {
                    withTimeoutOrNull(SILENCE_MILLIS) { e.lines.receive() } ?: throw Failure(ErrorCode.INTERNAL, msg(R.string.fail_silent))
                } catch (_: ClosedReceiveChannelException) {
                    throw Failure(ErrorCode.LOW_MEMORY, msg(R.string.fail_died))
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
                    "@fail" -> throw Failure(ErrorCode.valueOf(word[1]), engineMsg(context, line.substringAfter("${word[1]} ")))
                    "@done" -> {
                        val image = withContext(Dispatchers.IO) { readImage(req.size) }
                        // 칠하지 않은 곳은 원본 화소로 덮는다
                        val whole = if (edit == null || req.inpaint.sketch) image else withContext(Dispatchers.Default) {
                            Inpainting.paste(edit.original, image, Inpainting.blend(edit.mask, image.width, image.height, req.inpaint.grow))
                        }
                        emit(GenEvent.Done(whole, req.seed, timings, cut))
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

    /** 시간은 S23+에서 잰 것이라 다른 칩에서는 모른다고 한다 */
    override fun estimateSeconds(req: GenRequest): Int = if (chip == Chip.COMPATIBLE) 0 else Fraction(req).seconds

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

    override suspend fun objectBytes() = withContext(Dispatchers.IO) { finder.missingBytes() }
    override fun downloadObjects() = finder.download()
    override suspend fun readObjects(picture: Bitmap, key: String) = finder.read(picture, key)
    override suspend fun findObjects(key: String, x: Float, y: Float, size: Size) = finder.find(key, x, y, size)

    /** 그리는 중이면 깊이 추정을 미룬다(메모리가 모자란다) */
    override suspend fun controlMap(image: Uri, kind: String, size: Size, place: Placement): Bitmap? {
        if (kind == DEPTH) while (busy.get()) delay(500)
        return makeMap(image, kind, size, place)
    }

    private suspend fun makeMap(image: Uri, kind: String, size: Size, place: Placement): Bitmap {
        val (picture, at) = withContext(Dispatchers.IO) { readControl(context, image, size, place) }
        ControlMap.of(picture, kind)?.let { return it.onto(size, at, kind) }
        return mapping.withLock {
            runInterruptible(Dispatchers.IO) {
                val rgb = picture.squareRgb(DEPTH_SIDE)
                val out = File(maps, "${hash(rgb)}.depth")
                if (!out.exists()) {
                    maps.deleteRecursively()
                    maps.mkdirs()
                    val input = File(maps, "in.rgb").apply { writeBytes(rgb) }
                    FinderProcess(libs, maps).run("depth", "${store.dir}/$DEPTH_MODEL", input.path, out.path)
                }
                val floats = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                ControlMap.depth(FloatArray(floats.remaining()).also { floats.get(it) }, DEPTH_SIDE, Size(picture.width, picture.height)).onto(size, at, kind)
            }
        }
    }

    private fun readEdit(use: InpaintUse, size: Size): Inpainting.Input {
        val edit = try {
            Inpainting.read(context, use)
        } catch (e: IOException) {
            throw Failure(ErrorCode.BAD_IMAGE, msg(R.string.fail_inpaint))
        }
        if (Size(edit.original.width, edit.original.height) != size || edit.mask.none { it == 1.toByte() }) throw Failure(ErrorCode.INTERNAL, msg(R.string.fail_inpaint))
        return edit
    }

    private fun putModels(work: () -> Flow<ImportEvent>): Flow<ImportEvent> = flow {
        if (!busy.compareAndSet(false, true)) return@flow emit(ImportEvent.Failed(msg(R.string.import_busy)))
        try {
            emitAll(work())
        } finally {
            busy.set(false)
        }
    }

    private suspend fun writeJob(req: GenRequest, edit: Inpainting.Input?): File {
        work.mkdirs()
        if (req.control != null && edit != null) throw Failure(ErrorCode.INTERNAL, msg(R.string.fail_control))
        val modes = req.references.map { r -> MODES.find { it.mode.id == r.mode } ?: throw Failure(ErrorCode.INTERNAL, msg(R.string.fail_reference_mode, r.mode)) }
        val two = req.twoCharacters && modes.any { it.mode.character }
        if (modes.size > RefPlan.MAX_IMAGES) throw Failure(ErrorCode.INTERNAL, msg(R.string.fail_references, RefPlan.MAX_IMAGES))
        if (two && modes.count { it.mode.character } > RefPlan.MAX_CHARACTERS) throw Failure(ErrorCode.INTERNAL, msg(R.string.two_limit, RefPlan.MAX_CHARACTERS))
        val base = if (modes.isEmpty()) "g_none" else if (two) "g_duo" else "g_tgt"
        val lines = mutableListOf(
            "seed ${req.seed}", "size ${req.size.width} ${req.size.height}",
            // 512급은 작은 그래프 하나로 처음부터 끝까지 그린다. 1024급은 앞 5스텝을 절반 크기로 그린다
            "plan ${if (small(req.size)) "lo8" else req.planId}", "base $base", "out ${File(work, "out.rgba")}",
        )
        if (req.sparse) lines += "sparse 1"
        // 0.2판은 모델 폴더에 그대로 있다
        if (req.modelId.isNotEmpty() && req.modelId != ModelStore.FIRST) lines += "model ${req.modelId}"
        File(work, "prompt.txt").run { writeText(req.prompt); lines += "prompt $this" }
        if (req.negativePrompt.isNotBlank()) File(work, "negative.txt").run { writeText(req.negativePrompt); lines += "neg $this 1" }
        val used = req.loras.filter { it.strength != 0f }.mapIndexed { i, use ->
            val (file, id) = try {
                localLora(use.file)
            } catch (e: Exception) {
                throw Failure(ErrorCode.LORA_UNSUPPORTED, msg(R.string.lora_open_failed, displayName(use.file)))
            }
            val lora = try {
                LoraFile.read(file)
            } catch (_: IOException) {
                throw Failure(ErrorCode.LORA_UNSUPPORTED, LoraProblem.NOT_SAFETENSORS.msg(RANK_LIMIT))
            }
            lora.problem?.let { throw Failure(ErrorCode.LORA_UNSUPPORTED, it.msg(RANK_LIMIT)) }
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
                throw Failure(ErrorCode.BAD_IMAGE, if (modes.size > 1) msg(R.string.fail_reference_nth, i + 1) else msg(R.string.fail_reference))
            }
            val mode = modes[i]
            // 두 캐릭터: 캐릭터용 변조값이 옷과 눈 색을 더 잘 지킨다. 읽는 블록은 원본 SnapRef처럼 줄이지 않는다
            val duo = two && mode.mode.character
            lines += "ref $out ${if (duo) "refmods_char.bin" else mode.mods} ${if (duo) "r_duo" else mode.ref} ${shares[i].tokens} ${if (duo) "all" else mode.read} ${shares[i].bias}"
        }
        // 다시 쓰는 것은 그림을 인코딩한 값뿐이라 그림과 크기(자리 수)만 같으면 된다
        if (modes.isNotEmpty()) lines += "refid ${hash(req.references.mapIndexed { i, r -> "${r.image} ${r.image.path?.let(::File)?.lastModified()} ${shares[i].tokens}" }.joinToString())}"
        req.control?.takeIf { it.strength > 0 }?.let { c ->
            val side = if (small(req.size) || req.planId == "full8") req.size else Size(req.size.width / 2, req.size.height / 2) // SPEED를 켜면 절반 크기인 앞 스텝에만 들어간다
            val map = try {
                makeMap(c.image, c.kind, side, c.place)
            } catch (e: SaidException) {
                throw Failure(ErrorCode.INTERNAL, e.text)
            } catch (e: IOException) {
                throw Failure(ErrorCode.BAD_IMAGE, msg(R.string.fail_control))
            }
            val out = File(work, "guide.rgb").apply { writeRgb(map, this) }
            lines += "lite ${store.dir}/${lite(if (c.kind == "pose") "pose" else "any")} $out ${c.strength}${if (c.kind == "pose") " 1" else ""}" // 포즈 모델은 바깥 한 줄을 빼지 않으면 오른쪽과 아래에 검은 띠를 그린다
        }
        if (edit != null) {
            val out = File(work, "edit.rgb").apply { writeRgb(edit.picture, this) }
            val area = Inpainting.dilate(edit.mask, req.size.width, req.size.height, req.inpaint!!.grow)
            val mask = File(work, "edit.mask").apply { writeBytes(area) }
            lines += "edit $out $mask ${req.inpaint.denoise} ${hash(out.readBytes())}"
            // 그림 전체를 다시 그릴 때는 읽을 주변이 없다
            if (area.any { it == 0.toByte() }) lines += "lite ${store.dir}/${lite("inpaint")} $out 1"
        }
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
        writeRgb(flat, out)
        flat.recycle()
    }

    private fun writeRgb(flat: Bitmap, out: File) {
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

    private fun hash(text: String) = hash(text.toByteArray())
    private fun hash(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).take(12).joinToString("") { "%02x".format(it) }

    private class Failure(val code: ErrorCode, val text: Msg) : Exception(text.toString())

    /** 단계마다 걸리는 시간(실측)으로 전체에서 얼마나 왔는지를 어림한다. 건너뛴 단계는 뛰어넘을 뿐, 뒤로 가지는 않는다. */
    private class Fraction(req: GenRequest) {
        private val parts = buildList {
            val refs = req.references.size
            // 글 인코딩은 첫 모델 묶음을 올리는 동안 함께 한다: TEXT는 토큰만 세고, LOAD 1이 인코딩의 대부분을 품는다
            add(Triple(Stage.TEXT, 0, 100L))
            if (req.loras.isNotEmpty()) add(Triple(Stage.LORA, 0, 400L))
            repeat(refs) { add(Triple(Stage.REFERENCE, it + 1, if (it == 0) 700L + 700L * refs else 0L)) } // 읽기는 첫 장에서 한꺼번에 한다
            // 인페인트할 그림을 읽는 데 2.2초, 조건을 만드는 데 0.2초
            if (req.inpaint != null) add(Triple(Stage.GUIDE, 1, 2200L))
            if (req.inpaint != null || req.control != null) add(Triple(Stage.GUIDE, 2, 200L))
            add(Triple(Stage.LOAD, 1, 2900L))
            add(Triple(Stage.LOAD, 2, 2500L))
            repeat(refs) { add(Triple(Stage.REFERENCE, refs + it + 1, 1200L)) }
            // 6번째 스텝은 1024²용 그래프로 바꿔 올리는 시간(약 4초)이 든다
            // 끼우는 것이 없으면 엔진이 경량 그래프를 쓴다(글이 255토큰을 넘을 때만 아니다)
            val light = refs == 0 && req.control == null && req.inpaint == null && req.loras.none { it.strength != 0f }
            val saved = if (!req.sparse) 0L else if (light) 950L else 750L // 희소 어텐션이 1024² 스텝마다 줄이는 시간
            val (low, swap, high) = if (light) listOf(650L, 7300L - saved, 4100L - saved) else listOf(950L, 8500L - saved, 4800L - saved)
            // 디노이즈를 낮추면 엔진이 앞 스텝을 건너뛰고, 남은 스텝을 1부터 센다
            val skipped = req.inpaint?.let { (8 - 64f / (8 / it.denoise.coerceAtLeast(.05f)).toInt()).roundToInt().coerceIn(0, 7) } ?: 0
            for (i in skipped until 8) add(Triple(Stage.SAMPLE, i - skipped + 1, if (small(req.size)) low else if (req.planId == "full8") high else if (i < 5) low else if (i == 5) swap else high))
            add(Triple(Stage.DECODE, 0, 2600L))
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
        const val DEPTH = "depth"
        const val DEPTH_SIDE = 518
        const val DEPTH_MODEL = "lite/depth.onnx"

        /** 구도 제어와 인페인트의 모델(uni/llship.py). 엔진은 같은 자리의 .enc.onnx도 읽는다 */
        fun lite(name: String) = "lite/$name.bin"
        const val RANK_LIMIT = 64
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
            SizeGroup("1024", msg(R.string.size_group, "1024"), 25, listOf(
                SizeOption("1:1", Size(1024, 1024)), SizeOption("2:3", Size(832, 1216)), SizeOption("3:2", Size(1216, 832)),
                SizeOption("9:16", Size(768, 1344)), SizeOption("16:9", Size(1344, 768)),
            )),
            SizeGroup("512", msg(R.string.size_group, "512"), 12, listOf(
                SizeOption("1:1", Size(512, 512)), SizeOption("2:3", Size(384, 576)), SizeOption("3:2", Size(576, 384)),
                SizeOption("9:16", Size(384, 672)), SizeOption("16:9", Size(672, 384)),
            ), fixedPlan = true),
        )

        val MODES = listOf(
            Mode(RefMode("char", Names.mode("char"), true, RANK_LIMIT), "refmods_char.bin", "r_ref", "char"),
            Mode(RefMode("char_style", Names.mode("char_style"), true, RANK_LIMIT), "refmods_cs.bin", "r_ref", "all"),
            Mode(RefMode("style", Names.mode("style"), false, RANK_LIMIT), "refmods_style.bin", "r_style", "all"),
        )
    }
}
