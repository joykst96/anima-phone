package app.anima.phone.backend

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Size
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.msg
import java.io.DataInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 화면에서 골라 보는 상황. 진짜 백엔드에는 없다. */
enum class FakeScenario(val label: String) {
    NORMAL("정상"),
    MODEL_MISSING("모델 파일 없음"),
    IMPORT_FAILS("모델 넣기 실패"),
    DOWNLOAD_FAILS("모델 받다가 끊김"),
    NO_DOWNLOAD("모델 받기 미지원"),
    UNSUPPORTED_DEVICE("지원하지 않는 기기"),
    LOW_MEMORY("메모리 부족"),
    BAD_IMAGE("참조 그림 읽기 실패"),
    LORA_UNSUPPORTED("LoRA 사용 불가"),
    INTERNAL("그리는 중 오류"),
    NO_EXTRAS("참조·LoRA 미지원 기기"),
    OLD_GRAPHS("LLLite를 받는 1024급 그래프 없음"),
    COMPATIBLE("호환 모드, 모델 파일 없음"),
    COMPATIBLE_FAILS("호환 모드, 그리는 중 오류");

    val newChip get() = this == COMPATIBLE || this == COMPATIBLE_FAILS
}

/**
 * NPU 없이 엔진의 단계와 시간을 흉내 낸다. 그림은 assets/fake의 시험용 그림이라 프롬프트와 무관하다.
 * 시간은 실측 범위의 가운데 값이다. 실측이 없어 임의로 정한 값은 LORA 시간과 모델을 복사하고 받는 속도뿐이다.
 */
class FakeBackend(private val context: Context, private val timeScale: Float = 1f) : AnimaBackend {
    @Volatile var scenario = FakeScenario.NORMAL

    private val busy = AtomicBoolean(false)
    @Volatile private var encodedReferences = emptyList<Reference>()

    /** 진짜 백엔드가 쓰는 목록. 이름과 크기만 빌린다. */
    private val manifest by lazy {
        val listed = context.assets.open("models.tsv").bufferedReader().use { ModelStore.parse(it.readText()) }
        // 아직 목록에 없는 판은 첫 판의 파일을 빌려 채운다
        listed + (MODELS.keys - listed.mapNotNull { it.model }.toSet())
            .flatMap { id -> listed.filter { it.model == ModelStore.FIRST }.map { it.copy(path = "$id/${it.path}") } }
    }

    /** 처음에는 [WITHOUT_MODELS]면 아무것도 없고, 아니면 첫 판만 들어 있다. 그 뒤에 넣은 것과 지운 것 */
    private val imported = mutableSetOf<String>()
    private val deleted = mutableSetOf<String>()
    private val parts = mutableMapOf<String, Long>() // 받다 만 파일의 크기
    private var dropped = false

    private class Slice(val stage: Stage, val step: Int, val total: Int, val millis: Long)

    override suspend fun capabilities(): Capabilities {
        val missing = missing(ModelStore.FIRST)
        val models = MODELS.map { (id, label) ->
            val absent = missing(id)
            val kept = own(id).sumOf { if (it in absent) parts[it.path] ?: 0 else it.size }
            ModelChoice(id, label, absent.isEmpty(), absent.sumOf { it.size }, own(id).sumOf { it.size }, kept, sparse = true, guidedFull = scenario != FakeScenario.OLD_GRAPHS)
        }
        val extras = scenario != FakeScenario.NO_EXTRAS
        return Capabilities(
            sizes = SIZES.flatMap { g -> g.options.map { it.size } },
            plans = PLANS,
            deviceSupported = scenario != FakeScenario.UNSUPPORTED_DEVICE,
            compatible = scenario.newChip,
            refModes = if (extras) REF_MODES else emptyList(),
            loraRankLimit = if (extras) LORA_RANK_LIMIT else 0,
            modelReady = models.any { it.ready },
            missingFiles = missing.map { it.path },
            modelBytes = files(ModelStore.FIRST).sumOf { it.size },
            missingBytes = missing.sumOf { it.size },
            maxReferences = if (extras) MAX_REFERENCES else 0,
            twoCharacters = if (extras) TWO else null,
            modelPage = PAGE.takeIf { scenario != FakeScenario.NO_DOWNLOAD },
            sizeGroups = SIZES,
            models = models,
            controlKinds = if (extras) Names.CONTROLS else emptyList(),
            inpaint = extras,
            objects = extras,
        )
    }

    /** 물건 찾는 모델은 늘 처음부터 받는다 */
    private var objects = false
    override suspend fun objectBytes() = if (objects) 0 else OBJECT_BYTES
    override fun downloadObjects(): Flow<ImportEvent> = flow {
        if (scenario == FakeScenario.DOWNLOAD_FAILS) return@flow emit(ImportEvent.Failed(msg(R.string.import_disconnected)))
        for (i in 0..20) {
            emit(ImportEvent.Progress(OBJECT_BYTES * i / 20, OBJECT_BYTES))
            delay((400 * timeScale).toLong())
        }
        objects = true
        emit(ImportEvent.Done)
    }
    override suspend fun readObjects(picture: Bitmap, key: String) = delay((6000 * timeScale).toLong())

    /** 그림은 보지 않고 누른 자리에 크기가 다른 동그라미 셋을 낸다 */
    override suspend fun findObjects(key: String, x: Float, y: Float, size: Size): FoundObjects {
        delay((200 * timeScale).toLong())
        return FoundObjects(listOf(60, 140, 300).map { r ->
            ByteArray(size.width * size.height) { i -> val dx = i % size.width - x; val dy = i / size.width - y; if (dx * dx + dy * dy < r * r) 1 else 0 }
        }, 1)
    }

    private fun own(model: String) = manifest.filter { it.model == model }
    private fun files(model: String) = manifest.filter { it.model == null || it.model == model }
    private fun missing(model: String) = files(model).filterNot {
        it.path in imported || scenario !in WITHOUT_MODELS && (it.model == null || it.model == ModelStore.FIRST) && it.path !in deleted
    }

    override suspend fun deleteModel(modelId: String): Boolean {
        if (modelId !in MODELS || !busy.compareAndSet(false, true)) return false
        val paths = own(modelId).map { it.path }.toSet()
        imported -= paths
        deleted += paths
        parts -= paths
        busy.set(false)
        return true
    }

    /** 고른 폴더는 보지 않고 1분에 걸쳐 복사하는 척한다. 진짜처럼 끝난 파일은 남아 이어서 할 수 있다. */
    override fun importModels(folder: Uri, modelId: String): Flow<ImportEvent> = putModels {
        val need = missing(modelId.ifEmpty { ModelStore.FIRST })
        val total = need.sumOf { it.size }
        parts.clear()
        emit(ImportEvent.Progress(0, total))
        var done = 0L
        for (file in need) {
            val end = done + file.size
            while (done < end) {
                val part = minOf(COPY_STEP, end - done)
                delay((part * 1000 / COPY_PER_SECOND * timeScale).toLong())
                done += part
                emit(ImportEvent.Progress(done, total))
                if (scenario == FakeScenario.IMPORT_FAILS && done > total / 2) {
                    return@putModels emit(ImportEvent.Failed(msg(R.string.import_corrupt, file.path)))
                }
            }
            imported += file.path
        }
        emit(ImportEvent.Done)
    }

    /** 2분에 걸쳐 받는 척한다. 진짜처럼 파일 중간부터 이어지고, [FakeScenario.DOWNLOAD_FAILS]에서는 절반을 넘긴 뒤 한 번만 끊긴다. */
    override fun downloadModels(modelId: String): Flow<ImportEvent> = putModels {
        if (scenario == FakeScenario.NO_DOWNLOAD) return@putModels emit(ImportEvent.Failed(msg(R.string.import_no_download)))
        val need = missing(modelId.ifEmpty { ModelStore.FIRST })
        val total = need.sumOf { it.size }
        var done = need.sumOf { parts[it.path] ?: 0 }
        emit(ImportEvent.Progress(done, total))
        for (file in need) {
            while (true) {
                val had = parts[file.path] ?: 0
                val part = minOf(DOWNLOAD_PER_SECOND / 4, file.size - had)
                if (part <= 0) break
                delay((part * 1000 / DOWNLOAD_PER_SECOND * timeScale).toLong())
                parts[file.path] = had + part
                done += part
                emit(ImportEvent.Progress(done, total))
                if (scenario == FakeScenario.DOWNLOAD_FAILS && !dropped && done > total / 2) {
                    dropped = true
                    return@putModels emit(ImportEvent.Failed(msg(R.string.import_disconnected)))
                }
            }
            parts -= file.path
            imported += file.path
        }
        emit(ImportEvent.Done)
    }

    private fun putModels(work: suspend FlowCollector<ImportEvent>.() -> Unit): Flow<ImportEvent> = flow {
        if (!busy.compareAndSet(false, true)) return@flow emit(ImportEvent.Failed(msg(R.string.import_busy)))
        try {
            work()
        } finally {
            busy.set(false)
        }
    }

    override fun estimateSeconds(req: GenRequest): Int =
        if (scenario.newChip) 0 else timeline(req, fresh = true)?.let { (it.sumOf(Slice::millis) / 1000f).roundToInt() } ?: 0

    override fun generate(req: GenRequest): Flow<GenEvent> = flow {
        if (!busy.compareAndSet(false, true)) {
            emit(GenEvent.Failed(ErrorCode.INTERNAL, msg(R.string.fail_busy)))
            return@flow
        }
        try {
            when (scenario) {
                FakeScenario.UNSUPPORTED_DEVICE -> {
                    emit(GenEvent.Failed(ErrorCode.UNSUPPORTED_DEVICE, Msg.Raw("HTP v73 NPU를 찾을 수 없습니다.")))
                    return@flow
                }
                else -> Unit
            }
            val model = req.modelId.ifEmpty { ModelStore.FIRST }
            if (model !in MODELS || missing(model).isNotEmpty()) {
                emit(GenEvent.Failed(ErrorCode.MODEL_MISSING, msg(R.string.fail_model_files, Names.model(model))))
                return@flow
            }
            if (SIZES.none { g -> g.options.any { it.size == req.size } }) {
                emit(GenEvent.Failed(ErrorCode.INTERNAL, msg(R.string.fail_size, req.size)))
                return@flow
            }
            val slices = timeline(req)
            if (slices == null) {
                emit(GenEvent.Failed(ErrorCode.INTERNAL, Msg.Raw("모르는 속도 모드입니다: ${req.planId}")))
                return@flow
            }
            val modes = req.references.map { r -> REF_MODES.find { it.id == r.mode } }
            if (null in modes || modes.size > MAX_REFERENCES || req.twoCharacters && modes.count { it!!.character } > TWO.maxImages) {
                emit(GenEvent.Failed(ErrorCode.INTERNAL, Msg.Raw("참조 그림의 수나 방식이 맞지 않습니다.")))
                return@flow
            }
            val plan = PLANS.first { it.id == req.planId }
            if ((req.control != null || req.inpaint != null) && !plan.guided && capabilities().models.find { it.id == req.modelId }?.guidedFull != true || req.control != null && req.inpaint != null) {
                emit(GenEvent.Failed(ErrorCode.INTERNAL, Msg.Raw("구도 제어나 인페인트를 쓸 수 없는 설정입니다.")))
                return@flow
            }
            val edit = req.inpaint?.let { withContext(Dispatchers.IO) { Inpainting.read(context, it) } }
            if (edit != null && (Size(edit.original.width, edit.original.height) != req.size || edit.mask.none { it == 1.toByte() })) {
                emit(GenEvent.Failed(ErrorCode.INTERNAL, Msg.Raw("고칠 그림의 크기가 다르거나 칠한 곳이 없습니다.")))
                return@flow
            }
            val total = slices.sumOf { it.millis }.toFloat()
            val timings = linkedMapOf<Stage, Long>()
            var elapsed = 0L
            var sample: Bitmap? = null
            var preview: Bitmap? = null
            for (s in slices) {
                val sampling = s.stage == Stage.SAMPLE
                emit(GenEvent.Progress(s.stage, if (sampling) s.step else 0, if (sampling) s.total else 0, elapsed / total, preview))
                delay((s.millis * timeScale).toLong())
                failureAt(s, req)?.let { emit(it); return@flow }
                elapsed += s.millis
                timings.merge(s.stage, s.millis, Long::plus)
                if (s.stage == Stage.REFERENCE && s.step == s.total) encodedReferences = req.references
                if (sampling) preview = previewOf(sample ?: draw(req, edit).also { sample = it }, s.step, s.total)
            }
            emit(GenEvent.Done(sample ?: draw(req, edit), req.seed, timings, promptCut = req.prompt.length + req.negativePrompt.length > CUT_LETTERS))
        } finally {
            busy.set(false)
        }
    }

    /** 인페인트면 진짜처럼 칠한 곳에만 새 그림을 얹는다. */
    private suspend fun draw(req: GenRequest, edit: Inpainting.Input?): Bitmap {
        val drawn = loadSample(req)
        if (edit == null || req.inpaint!!.sketch) return drawn
        return withContext(Dispatchers.Default) {
            Inpainting.paste(edit.original, drawn, Inpainting.blend(edit.mask, drawn.width, drawn.height, req.inpaint.grow))
        }
    }

    override suspend fun controlMap(image: Uri, kind: String, size: Size, place: Placement): Bitmap? = withContext(Dispatchers.Default) {
        val (picture, at) = readControl(context, image, size, place)
        ControlMap.of(picture, kind)?.onto(size, at, kind)
    }

    /** [fresh]면 참조 그림을 처음 읽는 것으로 친다. */
    private fun timeline(req: GenRequest, fresh: Boolean = false): List<Slice>? {
        val steps = (if (req.size.width * req.size.height <= 512 * 512) SMALL_STEP_MILLIS else STEP_MILLIS)[req.planId]?.map { if (req.sparse && it == FULL_STEP) it - 1000 else it } ?: return null
        return buildList {
            add(Slice(Stage.TEXT, 1, 1, 3500))
            if (req.loras.isNotEmpty()) add(Slice(Stage.LORA, 1, 1, 800))
            val count = req.references.size
            if (count > 0 && (fresh || req.references != encodedReferences || scenario == FakeScenario.BAD_IMAGE)) {
                // 인코딩은 장수와 상관없이 합쳐서 7.5초, 읽기는 장마다 1.2초
                repeat(count) { add(Slice(Stage.REFERENCE, it + 1, count, 7500L / count + 1200)) }
            }
            if (req.control != null || req.inpaint != null) add(Slice(Stage.GUIDE, 1, 1, if (req.inpaint != null) 2400 else 200))
            repeat(2) { add(Slice(Stage.LOAD, it + 1, 2, 4500)) } // 한 장마다 새로 올린다
            steps.forEachIndexed { i, ms -> add(Slice(Stage.SAMPLE, i + 1, steps.size, ms)) }
            add(Slice(Stage.DECODE, 1, 1, 1000))
        }
    }

    private suspend fun failureAt(s: Slice, req: GenRequest): GenEvent.Failed? = when {
        s.stage == Stage.LOAD && s.step == 2 && scenario == FakeScenario.LOW_MEMORY ->
            GenEvent.Failed(ErrorCode.LOW_MEMORY, Msg.Raw("모델 2번째 묶음을 올리지 못했습니다(오류 1002)."))
        s.stage == Stage.REFERENCE && (scenario == FakeScenario.BAD_IMAGE || !canDecode(req.references[s.step - 1].image)) ->
            GenEvent.Failed(ErrorCode.BAD_IMAGE, Msg.Raw("참조 그림의 형식을 알 수 없습니다."))
        s.stage == Stage.LORA && scenario == FakeScenario.LORA_UNSUPPORTED ->
            GenEvent.Failed(ErrorCode.LORA_UNSUPPORTED, Msg.Raw("LoRA의 층 구조가 이 모델과 맞지 않습니다."))
        s.stage == Stage.SAMPLE && s.step == 4 && scenario in setOf(FakeScenario.INTERNAL, FakeScenario.COMPATIBLE_FAILS) ->
            GenEvent.Failed(ErrorCode.INTERNAL, Msg.Raw("NPU가 4번째 스텝에서 응답하지 않았습니다."))
        else -> null
    }

    private suspend fun canDecode(image: Uri): Boolean = withContext(Dispatchers.IO) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            context.contentResolver.openInputStream(image)?.use { BitmapFactory.decodeStream(it, null, o) }
        } catch (_: IOException) {
        }
        o.outWidth > 0
    }

    private suspend fun loadSample(req: GenRequest): Bitmap = withContext(Dispatchers.IO) {
        val names = when {
            req.references.isNotEmpty() -> listOf("pc_boy", "pc_catmaid", "pc_knight", "pc_witch")
            else -> listOf("sp8_girl", "sp8_city", "sp8_knight", "sp8_dance")
        }
        val name = names[Math.floorMod(req.seed, names.size.toLong()).toInt()]
        val bitmap = context.assets.open("fake/$name.png").use { BitmapFactory.decodeStream(it) }
            ?: throw IOException("시험용 그림을 읽지 못했습니다: $name")
        // 고른 비율로 가운데를 잘라 쓴다. 늘이면 화면이 찌그러뜨린 것과 구별할 수 없다
        val scale = minOf(bitmap.width.toFloat() / req.size.width, bitmap.height.toFloat() / req.size.height)
        val width = (req.size.width * scale).roundToInt()
        val height = (req.size.height * scale).roundToInt()
        val cut = Bitmap.createBitmap(bitmap, (bitmap.width - width) / 2, (bitmap.height - height) / 2, width, height)
        Bitmap.createScaledBitmap(cut, req.size.width, req.size.height, true)
    }

    /** 완성 그림을 줄여 앞 스텝일수록 흐리게 만든다. 진짜처럼 비율이 같고, 마지막 세 스텝만 긴 변이 128화소이고, 스텝마다 새 객체다. */
    private suspend fun previewOf(image: Bitmap, step: Int, total: Int): Bitmap = withContext(Dispatchers.Default) {
        val side = if (step > total - 3) 128 else 64
        val detail = minOf(side, 8 shl (step - 1))
        var small = image
        fun Bitmap.to(long: Int): Bitmap {
            val scale = long.toFloat() / maxOf(image.width, image.height)
            return Bitmap.createScaledBitmap(this, (image.width * scale).roundToInt(), (image.height * scale).roundToInt(), true)
        }
        while (maxOf(small.width, small.height) > detail) { // 한 번에 줄이면 계단이 생긴다
            small = small.to(maxOf(detail, maxOf(small.width, small.height) / 2))
        }
        small.to(side).copy(Bitmap.Config.ARGB_8888, false)
    }

    /** 랭크는 지어내지 않고 safetensors 머리말에서 실제로 읽는다. */
    override suspend fun inspectLora(file: Uri): LoraInfo = withContext(Dispatchers.IO) {
        val name = displayName(file)
        val rank = try {
            readRank(file)
        } catch (_: Exception) {
            return@withContext LoraInfo(name, 0, false, LoraProblem.NOT_SAFETENSORS)
        }
        val limit = capabilities().loraRankLimit
        when {
            rank == 0 -> LoraInfo(name, 0, false, LoraProblem.NO_WEIGHTS)
            rank > limit -> LoraInfo(name, rank, false, LoraProblem.RANK)
            else -> LoraInfo(name, rank, true, null)
        }
    }

    private fun readRank(file: Uri): Int {
        val header = DataInputStream(
            context.contentResolver.openInputStream(file) ?: throw IOException("열 수 없음"),
        ).use { input ->
            val length = java.lang.Long.reverseBytes(input.readLong())
            require(length in 2..MAX_HEADER) { "머리말 길이가 이상함" }
            ByteArray(length.toInt()).also(input::readFully).toString(Charsets.UTF_8)
        }
        val json = JSONObject(header)
        return json.keys().asSequence()
            .filter { k -> DOWN_SUFFIXES.any(k::endsWith) }
            .maxOfOrNull { json.getJSONObject(it).getJSONArray("shape").getInt(0) } ?: 0
    }

    private fun displayName(file: Uri): String {
        val fromProvider = if (file.scheme != "content") null else
            context.contentResolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        return (fromProvider ?: file.lastPathSegment ?: "LoRA").substringAfterLast('/').removeSuffix(".safetensors")
    }

    private companion object {
        const val LORA_RANK_LIMIT = 64
        const val COPY_STEP = 32L shl 20
        const val COPY_PER_SECOND = 70_000_000L
        const val DOWNLOAD_PER_SECOND = 40_000_000L
        const val PAGE = "https://example.com/anima-models"
        val WITHOUT_MODELS = setOf(FakeScenario.MODEL_MISSING, FakeScenario.IMPORT_FAILS, FakeScenario.DOWNLOAD_FAILS, FakeScenario.NO_DOWNLOAD, FakeScenario.COMPATIBLE)
        const val CUT_LETTERS = 2000 // 512토큰쯤
        const val MAX_HEADER = 32L * 1024 * 1024
        val DOWN_SUFFIXES = listOf("lora_down.weight", "lora_A.weight", "lora_A.default.weight")
        val REF_MODES = listOf(
            RefMode("char", Names.mode("char"), true, 64),
            RefMode("char_style", Names.mode("char_style"), true, 64),
            RefMode("style", Names.mode("style"), false, 64),
        )
        const val MAX_REFERENCES = 3
        const val OBJECT_BYTES = 165_780_783L
        val TWO = TwoCharacters(maxImages = 2, loraRankLimit = 32)
        val PLANS = listOf(
            Plan("sp8", Names.plan("sp8"), 8, 24, speed = true),
            Plan("full8", Names.plan("full8"), 8, 45, guided = false, speed = false),
        )

        // S23+ 실측: 512² 스텝 1.2초, 1024² 스텝 5.6초
        const val FULL_STEP = 5600L
        val STEP_MILLIS = mapOf(
            "sp8" to List(5) { 1200L } + List(3) { FULL_STEP },
            "full8" to List(8) { FULL_STEP },
        )
        val SMALL_STEP_MILLIS = mapOf("sp8" to List(8) { 950L })

        val MODELS = Names.MODELS
        val SIZES = listOf(
            SizeGroup("1024", msg(R.string.size_group, "1024"), 36, listOf(
                SizeOption("1:1", Size(1024, 1024)), SizeOption("2:3", Size(832, 1216)), SizeOption("3:2", Size(1216, 832)),
                SizeOption("9:16", Size(768, 1344)), SizeOption("16:9", Size(1344, 768)),
            )),
            SizeGroup("512", msg(R.string.size_group, "512"), 21, listOf(
                SizeOption("1:1", Size(512, 512)), SizeOption("2:3", Size(384, 576)), SizeOption("3:2", Size(576, 384)),
                SizeOption("9:16", Size(384, 672)), SizeOption("16:9", Size(672, 384)),
            ), fixedPlan = true),
        )
    }
}
