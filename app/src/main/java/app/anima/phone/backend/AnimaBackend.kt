package app.anima.phone.backend

import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.annotation.StringRes
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.msg
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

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
)

/** [approxSeconds] = 이 묶음으로 한 장 그리는 시간의 어림(모델 올리기 포함, 참조·LoRA 없을 때) */
data class SizeGroup(val id: String, val label: Msg, val approxSeconds: Int, val options: List<SizeOption>)

/** [ratio] = "2:3"처럼 보여 줄 이름. 실제 비율과는 조금 다를 수 있다 */
data class SizeOption(val ratio: String, val size: Size)

/**
 * 모델 판. [ready]면 바로 그릴 수 있다. [missingBytes] = 이 판을 쓰려면 더 받아야 하는 크기(다른 판과 같이 쓰는 파일이 없으면 그것까지),
 * [ownBytes] = 이 판만 쓰는 크기, [keptBytes] = 그 가운데 지금 폰에 있는 크기(지우면 비는 크기). 쓸 수 없는 판에도 옛 파일이 남아 있을 수 있다
 */
data class ModelChoice(val id: String, val label: Msg, val ready: Boolean, val missingBytes: Long, val ownBytes: Long, val keptBytes: Long = 0)

/** [approxSeconds]는 모델이 올라가 있을 때의 시간. 모델 올리기와 참조 그림 읽기는 빠져 있다. */
data class Plan(val id: String, val label: Msg, val steps: Int, val approxSeconds: Int)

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
)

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

/** 도는 순서대로. 화면은 이 순서로 늘어놓고, 앞 단계로 되돌아가지 않는다고 본다. */
enum class Stage { TEXT, LORA, REFERENCE, LOAD, SAMPLE, DECODE }

enum class ErrorCode { LOW_MEMORY, MODEL_MISSING, UNSUPPORTED_DEVICE, BAD_IMAGE, LORA_UNSUPPORTED, INTERNAL }
