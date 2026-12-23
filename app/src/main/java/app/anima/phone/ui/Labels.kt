package app.anima.phone.ui

import app.anima.phone.backend.ErrorCode
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.Stage
import app.anima.phone.gen.GenQueue
import app.anima.phone.gen.GenState
import app.anima.phone.gen.ImportState

val Stage.label
    get() = when (this) {
        Stage.TEXT -> "프롬프트 읽기"
        Stage.REFERENCE -> "참조 그림 읽기"
        Stage.LOAD -> "모델 올리기"
        Stage.LORA -> "LoRA 넣기"
        Stage.SAMPLE -> "그리는 중"
        Stage.DECODE -> "마무리"
    }

val ErrorCode.title
    get() = when (this) {
        ErrorCode.LOW_MEMORY -> "메모리가 부족합니다"
        ErrorCode.MODEL_MISSING -> "모델 파일이 없습니다"
        ErrorCode.UNSUPPORTED_DEVICE -> "이 기기에서는 그림을 만들 수 없습니다"
        ErrorCode.BAD_IMAGE -> "참조 그림을 읽지 못했습니다"
        ErrorCode.LORA_UNSUPPORTED -> "켠 LoRA를 쓸 수 없습니다"
        ErrorCode.INTERNAL -> "그림을 만들다 오류가 났습니다"
    }

val ErrorCode.advice
    get() = when (this) {
        ErrorCode.LOW_MEMORY -> "다른 앱을 닫고 다시 시도하세요. 프롬프트와 설정은 그대로 있습니다."
        ErrorCode.MODEL_MISSING -> "모델 폴더를 골라 앱에 넣으세요."
        ErrorCode.UNSUPPORTED_DEVICE -> "지금은 스냅드래곤 8 Gen 2가 든 기기에서만 됩니다."
        ErrorCode.BAD_IMAGE -> "다른 그림을 고르거나 참조 그림을 지우세요."
        ErrorCode.LORA_UNSUPPORTED -> "LoRA를 끄거나 다른 파일로 바꾸세요."
        ErrorCode.INTERNAL -> "다시 생성해 보세요."
    }

/** 여러 장이면 몇 번째인지 붙인다. */
fun queueTitle(text: String, queue: GenQueue) = if (queue.total > 1) "$text (${queue.started}/${queue.total})" else text

/** 여러 장의 예상 시간. 어림이라 2분부터는 분으로만 적는다. */
fun roughTime(seconds: Int): String = when {
    seconds < 120 -> "${seconds}초"
    seconds < 3570 -> "${(seconds + 30) / 60}분"
    else -> ((seconds + 30) / 60).let { "${it / 60}시간" + if (it % 60 > 0) " ${it % 60}분" else "" }
}

/** 스텝 번호는 그리는 단계에서만 뜻이 있다. */
fun progressLabel(state: GenState.Running): String {
    if (state.cancelling) return "취소하는 중"
    return state.progress?.let(::stageLabel) ?: "준비하는 중"
}

fun stageLabel(p: GenEvent.Progress) =
    if (p.stage == Stage.SAMPLE) "${p.stage.label} ${p.step}/${p.totalSteps}" else p.stage.label

/** 예: 캐릭터, 캐릭터, 스타일 (두 캐릭터) */
fun referenceLabel(modes: List<String>, twoCharacters: Boolean) =
    modes.joinToString(", ") + if (twoCharacters) " (두 캐릭터)" else ""

/** [label]은 판의 이름 */
fun importTitle(state: ImportState.Running, label: String = "") =
    "$label 모델 ".trimStart() + if (state.downloading) "받는 중" else "넣는 중"

fun importLabel(state: ImportState.Running) = when {
    state.cancelling -> "취소하는 중"
    state.totalBytes == 0L -> "준비하는 중"
    else -> "${fileSize(state.doneBytes)} / ${fileSize(state.totalBytes)}"
}

/** 받는 속도와 남은 시간. 폴더에서 넣을 때는 금방 끝나서 없다. */
fun paceLabel(state: ImportState.Running): String? {
    if (!state.downloading || state.cancelling || state.totalBytes == 0L) return null
    val speed = state.bytesPerSecond ?: return "연결하는 중"
    val left = state.secondsLeft ?: return "연결을 기다리는 중"
    val rate = if (speed >= 10_000_000) "${speed / 1_000_000}MB/초" else "%.1fMB/초".format(speed / 1e6)
    return "$rate, ${timeLeft(left)}"
}

private fun timeLeft(seconds: Long): String {
    val minutes = (seconds + 59) / 60
    return when {
        minutes <= 1 -> "1분 안에 끝남"
        minutes < 60 -> "약 ${minutes}분 남음"
        else -> "약 ${minutes / 60}시간" + (if (minutes % 60 > 0) " ${minutes % 60}분" else "") + " 남음"
    }
}

val ImportState.Failed.title get() = if (downloading) "모델을 다 받지 못했습니다" else "모델을 넣지 못했습니다"

fun fileSize(bytes: Long) = if (bytes in 1..<100_000_000) "${(bytes / 1_000_000).coerceAtLeast(1)}MB" else "%.1fGB".format(bytes / 1e9)

/** 이름 둘까지만 적고 나머지는 세어서 적는다. */
fun fileSummary(names: List<String>) =
    names.take(2).joinToString(", ") + if (names.size > 2) " 외 ${names.size - 2}개" else ""

fun seconds(millis: Long) = "%.1f초".format(millis / 1000f)

/** 0.05 단위라 끝자리 0은 떼고 1.0, 0.85처럼 쓴다. */
fun strengthText(value: Float) = "%.2f".format(value).let { if (it.endsWith("0")) it.dropLast(1) else it }
