package app.anima.phone.backend

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.util.Size
import androidx.annotation.StringRes
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.msg
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

// 화면과 엔진 사이의 약속

interface AnimaBackend {
    suspend fun capabilities(): Capabilities

    /** 수집을 취소하면 생성도 멈춘다. 한 번에 하나만 돈다. */
    fun generate(req: GenRequest): Flow<GenEvent>
    suspend fun inspectLora(file: Uri): LoraInfo

    /** 버튼을 누른 뒤 그림이 나올 때까지의 어림. 모델 올리기까지 다 넣고, 참조 그림은 처음 쓰는 것으로 친다 */
    fun estimateSeconds(req: GenRequest): Int = 0

    /**
     * 사용자가 고른 폴더(ACTION_OPEN_DOCUMENT_TREE)에서 [modelId] 판에 필요한 파일을 앱 안으로 복사하고 검사한다. 취소하거나 실패해도 끝난 파일은 남아 이어서 할 수 있다.
     * [modelId] = [ModelChoice.id]. 비어 있으면 첫째 판
     */
    fun importModels(folder: Uri, modelId: String = ""): Flow<ImportEvent> = flowOf(ImportEvent.Failed(msg(R.string.import_no_files)))

    /** [modelId] 판에 없는 파일을 [Capabilities.modelPage]에서 받는다. 끊기면 스스로 다시 잇고, 취소하거나 실패해도 받던 데서 이어 받을 수 있다 */
    fun downloadModels(modelId: String = ""): Flow<ImportEvent> = flowOf(ImportEvent.Failed(msg(R.string.import_no_download)))

    /** [modelId] 판에만 쓰는 파일을 지운다([ModelChoice.keptBytes]만큼 빈다). 다른 판과 같이 쓰는 파일은 남긴다. 그리거나 받는 중이면 지우지 않고 false */
    suspend fun deleteModel(modelId: String): Boolean = false

    /** [image]에서 구도 제어가 따라 그릴 것만 남긴 그림. 고르는 화면에서 미리 보인다. 미리 보일 수 없으면 null. [kind] = [ControlKind.id] */
    suspend fun controlMap(image: Uri, kind: String, size: Size, place: Placement = Placement()): Bitmap? = null

    // 인페인트 화면에서 물건 눌러 고르기. 그리는 중에는 부르지 않는다(메모리가 모자란다)
    /** 쓰기 전에 더 받아야 하는 크기(바이트). 0이면 바로 쓸 수 있다 */
    suspend fun objectBytes(): Long = 0
    fun downloadObjects(): Flow<ImportEvent> = flowOf(ImportEvent.Failed(msg(R.string.import_no_download)))

    /** [picture]를 읽어 둔다. 몇 초 걸린다. 같은 [key]로 읽어 둔 것이 있으면 바로 끝난다. 취소할 수 있다 */
    suspend fun readObjects(picture: Bitmap, key: String) = Unit

    /** 읽어 둔 그림의 ([x], [y])에 있는 물건. [size] = 그림의 크기 */
    suspend fun findObjects(key: String, x: Float, y: Float, size: Size): FoundObjects = FoundObjects(emptyList(), 0)
}

/** 시드는 0부터 이 값까지. 엔진이 32비트만 쓴다 */
const val MAX_SEED = 4294967295L

data class Capabilities(
    /** 그릴 수 있는 크기 전부. 첫째가 기본 */
    val sizes: List<Size>,
    val plans: List<Plan>,
    /** false면 생성을 막고 이유를 보여 준다 */
    val deviceSupported: Boolean,
    /** 참조 그림마다 고르는 '따라 할 것'. 첫째가 기본. 빈 목록이면 참조 미지원 */
    val refModes: List<RefMode>,
    /** 참조를 안 쓸 때, 켠 LoRA들의 랭크 합 상한. 0이면 LoRA 미지원 */
    val loraRankLimit: Int,
    /** 바로 그릴 수 있는 판이 하나라도 있다. 판마다의 상태는 [models]에 있다 */
    val modelReady: Boolean,
    /** 아래 셋은 첫째 판 기준 */
    val missingFiles: List<String>,
    /** 모델 전체 크기와, 그중 아직 넣지 않은 크기(바이트) */
    val modelBytes: Long = 0,
    val missingBytes: Long = 0,
    /** 한 번에 넣을 수 있는 참조 그림 수 */
    val maxReferences: Int = 0,
    /** null이면 '두 캐릭터' 미지원 */
    val twoCharacters: TwoCharacters? = null,
    /** 모델을 받는 곳의 웹 주소(보여 주기용). null이면 받기 미지원 */
    val modelPage: String? = null,
    /** [sizes]를 '크기 → 비율'로 고르게 묶은 것. 비율의 순서와 이름은 묶음마다 같다. 첫째 묶음의 첫째 비율이 기본. 비어 있으면 [sizes]만 쓴다 */
    val sizeGroups: List<SizeGroup> = emptyList(),
    /** 고를 수 있는 모델 판. 첫째가 기본. 비어 있으면 판이 하나뿐이다 */
    val models: List<ModelChoice> = emptyList(),
    /** 구도 제어로 따라 그릴 것. 첫째가 기본. 비어 있으면 미지원 */
    val controlKinds: List<ControlKind> = emptyList(),
    /** 그림의 한 부분만 다시 그리기와 스케치에서 시작하기 */
    val inpaint: Boolean = false,
    /** 인페인트 화면에서 물건을 눌러 고르기 */
    val objects: Boolean = false,
    /** 시험하지 않은 새 칩이다([Chip.COMPATIBLE]). 시험하지 않았다고 알리고, 예상 시간은 보이지 않는다 */
    val compatible: Boolean = false,
)

/** [approxSeconds] = 이 묶음으로 한 장 그리는 시간의 어림(모델 올리기 포함, 참조·LoRA 없을 때), [fixedPlan] = 속도 모드를 고를 수 없는 크기인가(첫째 모드로 친다) */
data class SizeGroup(val id: String, val label: Msg, val approxSeconds: Int, val options: List<SizeOption>, val fixedPlan: Boolean = false)

/** [ratio] = "2:3"처럼 보여 줄 이름. 실제 비율과는 조금 다를 수 있다 */
data class SizeOption(val ratio: String, val size: Size)

/**
 * 모델 판. [ready]면 바로 그릴 수 있다. [missingBytes] = 이 판을 쓰려면 더 받아야 하는 크기(다른 판과 같이 쓰는 파일이 없으면 그것까지),
 * [ownBytes] = 이 판만 쓰는 크기, [sparse] = 희소 어텐션 그래프가 들어 있는가(1024급에서만 쓴다), [guidedFull] = LLLite를 받는 1024급 그래프가 들어 있는가(SPEED를 끄고 구도 제어와 인페인트를 쓸 때), [keptBytes] = 그 가운데 지금 폰에 있는 크기(지우면 비는 크기). 쓸 수 없는 판에도 옛 파일이 남아 있을 수 있다
 */
data class ModelChoice(val id: String, val label: Msg, val ready: Boolean, val missingBytes: Long, val ownBytes: Long, val keptBytes: Long = 0, val sparse: Boolean = false, val guidedFull: Boolean = false)

/**
 * [approxSeconds]는 모델이 올라가 있을 때의 시간. 모델 올리기와 참조 그림 읽기는 빠져 있다.
 * [speed] = SPEED(절반 크기로 시작해 마지막 3스텝만 제 크기로 그리기)를 쓰는가. 쓰는 것과 안 쓰는 것이 하나씩 있으면 화면에서 켜고 끈다. null이면 상관없는 모드
 * [guided] = 구도 제어와 인페인트를 어느 판에서나 쓸 수 있는가. 아니면 [ModelChoice.guidedFull]인 판에서만 된다
 */
data class Plan(val id: String, val label: Msg, val steps: Int, val approxSeconds: Int, val guided: Boolean = true, val speed: Boolean? = null)

/** [hint] = 무엇을 따라 그리는지 한 줄 설명 */
data class ControlKind(val id: String, val label: Msg, val hint: Msg)

/** [character] = 캐릭터를 따라 하는 모드인가('두 캐릭터'에서 센다), [loraRankLimit] = 이 모드를 쓸 때의 상한. 여러 장이면 가장 작은 상한을 따른다 */
data class RefMode(val id: String, val label: Msg, val character: Boolean, val loraRankLimit: Int)

/** [maxImages] = 켰을 때 캐릭터 모드로 넣을 수 있는 그림 수, [loraRankLimit] = 켰을 때의 상한 */
data class TwoCharacters(val maxImages: Int, val loraRankLimit: Int)

data class GenRequest(
    val prompt: String,
    val seed: Long,
    val size: Size,
    val planId: String,
    /** [Capabilities.maxReferences]장까지. 순서는 화면의 칸 순서 */
    val references: List<Reference>,
    val loras: List<LoraUse>,
    /** 부정 프롬프트. 비어 있거나 공백뿐이면 안 쓴다. 가중치 문법은 [prompt]와 같다 */
    val negativePrompt: String = "",
    /**
     * 켜면 캐릭터 모드의 그림들을 서로 다른 사람으로 읽는다. 끄면 여러 장이어도 한 사람의 다른 모습으로 읽는다.
     * 캐릭터 그림이 한 장이면 다른 한 사람은 프롬프트로 정해진다
     */
    val twoCharacters: Boolean = false,
    /** [ModelChoice.id]. 비어 있으면 첫째 판 */
    val modelId: String = "",
    /** 구도 제어와 인페인트는 모델의 같은 자리를 써서 한 번에 하나만 들어 있다 */
    val control: ControlUse? = null,
    val inpaint: InpaintUse? = null,
    /** 1024급 그래프에서 가까운 곳은 모두, 먼 곳은 드문드문 본다. [ModelChoice.sparse]인 판에서만 켠다 */
    val sparse: Boolean = false,
)

/** [image]의 구도를 따라 그린다. 비율이 다르면 가운데를 잘라 쓴다. [kind] = [ControlKind.id], 강도는 0~2, 기본 1 */
data class ControlUse(val image: Uri, val kind: String, val strength: Float, val place: Placement = Placement())

/**
 * 구도 제어에 넣은 그림을 만들 그림의 틀에 놓는 방법. [zoom] = 0이면 그림이 다 들어가 여백이 생기고, 1이면 틀을 꼭 채우고(잘리는 곳이 가장 적다), 더 크면 그만큼 당긴다.
 * 비율이 바뀌어도 "다 넣기"와 "꼭 채우기"가 그대로이게 배율 대신 이렇게 적는다. [x]·[y] = 남거나 넘치는 만큼 안에서의 자리(0 = 왼쪽·위에 맞춤, 1 = 오른쪽·아래에 맞춤)
 */
data class Placement(val x: Float = 0.5f, val y: Float = 0.5f, val zoom: Float = 1f) {
    /** [width]×[height] 그림에서 쓸 곳 [cut]과 그것이 [size] 안에서 차지할 곳 [at] */
    data class Laid(val cut: Rect, val at: Rect)

    /** 그림의 한 점이 틀의 몇 점이 되는가 */
    fun scale(width: Int, height: Int, size: Size): Float {
        val (whole, full) = ends(width, height, size)
        return if (zoom < 1) whole * (full / whole).pow(zoom) else full * zoom
    }

    /** 배율을 [by]배로. 다 들어가는 크기보다 작게는 줄이지 않는다 */
    fun scaled(by: Float, width: Int, height: Int, size: Size): Placement {
        val (whole, full) = ends(width, height, size)
        val to = (scale(width, height, size) * by).coerceIn(whole, full * MAX_ZOOM)
        return copy(zoom = if (to >= full) to / full else ln(to / whole) / ln(full / whole))
    }

    fun lay(width: Int, height: Int, size: Size): Laid {
        val scale = scale(width, height, size)
        fun cut(all: Int, frame: Int, at: Float) = minOf(all, (frame / scale).roundToInt()).coerceAtLeast(1).let { n -> ((all - n) * at).toInt().let { it to it + n } }
        fun put(all: Int, frame: Int, at: Float) = minOf(frame, (all * scale).roundToInt()).coerceAtLeast(1).let { n -> ((frame - n) * at).toInt().let { it to it + n } }
        val (l, r) = cut(width, size.width, x)
        val (t, b) = cut(height, size.height, y)
        val (left, right) = put(width, size.width, x)
        val (top, bottom) = put(height, size.height, y)
        return Laid(Rect(l, t, r, b), Rect(left, top, right, bottom))
    }

    companion object {
        const val MAX_ZOOM = 4f

        /** 그림이 다 들어가는 배율과 틀을 꼭 채우는 배율 */
        private fun ends(width: Int, height: Int, size: Size): Pair<Float, Float> {
            val (w, h) = size.width.toFloat() / width to size.height.toFloat() / height
            return minOf(w, h) to maxOf(w, h)
        }

        /** 비율이 (거의) 같아 여백이 생길 수 없는가 */
        fun alike(width: Int, height: Int, size: Size) = ends(width, height, size).let { (whole, full) -> full / whole < 1.01f }
    }
}

/**
 * [image]의 칠한 곳만 다시 그린다. 그림과 층은 모두 [GenRequest.size]와 같은 크기의 파일이다.
 * [region] = 다시 그릴 곳을 칠한 층, [pen] = 색을 그린 층(그린 곳도 다시 그린다). 안 칠한 층은 null이고 둘 다 없을 수는 없다.
 * [grow] = 칠한 곳을 넓힐 폭(화소), [denoise] = 0~1, 1이면 원래 그림을 남기지 않고 새로 그린다.
 * [sketch]면 그림 전체를 다시 그린다
 */
data class InpaintUse(val image: Uri, val region: Uri?, val pen: Uri?, val grow: Int, val denoise: Float, val sketch: Boolean)

/** [mode] = [RefMode.id] */
data class Reference(val image: Uri, val mode: String)

/** 강도는 0~2, 기본 1 */
data class LoraUse(val file: Uri, val strength: Float)

/** [reason] = 쓸 수 없는 까닭 */
data class LoraInfo(val name: String, val rank: Int, val supported: Boolean, val reason: LoraProblem?)

/** LoRA를 쓸 수 없는 까닭. 화면의 입력값과 함께 이름으로 저장되므로 이름을 바꾸지 않는다. */
enum class LoraProblem(@param:StringRes private val text: Int) {
    NOT_SAFETENSORS(R.string.lora_not_safetensors),
    RANK(R.string.lora_rank_high),
    NO_WEIGHTS(R.string.lora_no_weights),
    OTHER_LAYERS(R.string.lora_other_layers),
    SHAPE(R.string.lora_wrong_shape),
    TYPE(R.string.lora_wrong_type),
    ;

    /** [limit] = [Capabilities.loraRankLimit] */
    fun msg(limit: Int): Msg = Msg.Res(text, if (this == RANK) listOf(limit) else emptyList()) // msg(text)로 쓰면 이 함수 자신을 부른다
}

sealed interface GenEvent {
    /**
     * step = 진행 중인 스텝(1부터, SAMPLE에서만 뜻이 있다. 그 밖은 0), fraction = 전체 0~1.
     * preview = 지금까지 나온 가장 새 미리보기(그림과 비율이 같고 긴 변이 32~168화소라 화면에서 부드럽게 늘려 쓴다).
     * 첫 스텝이 끝나기 전에는 null이고, 한 번 나오면 그 뒤의 모든 Progress에 들어 있다. 새로 나왔을 때만 다른 객체다
     */
    data class Progress(val stage: Stage, val step: Int, val totalSteps: Int, val fraction: Float, val preview: Bitmap? = null) : GenEvent

    /** timings는 밀리초 */
    data class Done(
        val image: Bitmap,
        val seed: Long,
        val timings: Map<Stage, Long>,
        /** 글이 512토큰을 넘어 뒤쪽이 그림에 반영되지 않았다(부정 프롬프트 포함) */
        val promptCut: Boolean = false,
    ) : GenEvent
    data class Failed(val code: ErrorCode, val message: Msg) : GenEvent
}

sealed interface ImportEvent {
    /** 새로 넣을 양 기준. 이미 들어 있는 파일은 빠진다. 이어받기는 0이 아닌 곳에서 시작하고, 파일을 처음부터 다시 받으면 줄어들 수 있다 */
    data class Progress(val doneBytes: Long, val totalBytes: Long) : ImportEvent
    data object Done : ImportEvent

    data class Failed(val message: Msg) : ImportEvent
}

/** 도는 순서대로. GUIDE = 구도 제어나 인페인트의 그림 읽기. 화면은 이 순서로 늘어놓고, 앞 단계로 되돌아가지 않는다고 본다. */
enum class Stage { TEXT, LORA, REFERENCE, GUIDE, LOAD, SAMPLE, DECODE }

enum class ErrorCode { LOW_MEMORY, MODEL_MISSING, UNSUPPORTED_DEVICE, BAD_IMAGE, LORA_UNSUPPORTED, INTERNAL }
