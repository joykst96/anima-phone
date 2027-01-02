package app.anima.phone.ui

import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.backend.ErrorCode
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.Stage
import app.anima.phone.gen.GenQueue
import app.anima.phone.gen.GenState
import app.anima.phone.gen.ImportState
import app.anima.phone.join
import app.anima.phone.msg

val Stage.label
    get() = when (this) {
        Stage.TEXT -> msg(R.string.stage_text)
        Stage.REFERENCE -> msg(R.string.stage_reference)
        Stage.GUIDE -> msg(R.string.stage_guide)
        Stage.LOAD -> msg(R.string.stage_load)
        Stage.LORA -> msg(R.string.stage_lora)
        Stage.SAMPLE -> msg(R.string.stage_sample)
        Stage.DECODE -> msg(R.string.stage_decode)
    }

val ErrorCode.title
    get() = when (this) {
        ErrorCode.LOW_MEMORY -> msg(R.string.error_memory)
        ErrorCode.MODEL_MISSING -> msg(R.string.error_model)
        ErrorCode.UNSUPPORTED_DEVICE -> msg(R.string.error_device)
        ErrorCode.BAD_IMAGE -> msg(R.string.error_image)
        ErrorCode.LORA_UNSUPPORTED -> msg(R.string.error_lora)
        ErrorCode.INTERNAL -> msg(R.string.error_internal)
    }

val ErrorCode.advice
    get() = when (this) {
        ErrorCode.LOW_MEMORY -> msg(R.string.error_memory_advice)
        ErrorCode.MODEL_MISSING -> msg(R.string.error_model_advice)
        ErrorCode.UNSUPPORTED_DEVICE -> msg(R.string.error_device_advice)
        ErrorCode.BAD_IMAGE -> msg(R.string.error_image_advice)
        ErrorCode.LORA_UNSUPPORTED -> msg(R.string.error_lora_advice)
        ErrorCode.INTERNAL -> msg(R.string.error_internal_advice)
    }

/** 여러 장이면 몇 번째인지 붙인다. */
fun queueTitle(text: Msg, queue: GenQueue) =
    if (queue.total > 1) listOf(text, Msg.Raw("(${queue.started}/${queue.total})")).join(" ") else text

/** 여러 장의 예상 시간. 어림이라 2분부터는 분으로만 적는다. */
fun roughTime(seconds: Int): Msg = when {
    seconds < 120 -> msg(R.string.time_seconds, seconds)
    else -> minutesText((seconds + 30) / 60)
}

private fun minutesText(minutes: Int): Msg = when {
    minutes < 60 -> msg(R.string.time_minutes, minutes)
    minutes % 60 == 0 -> msg(R.string.time_hours, minutes / 60)
    else -> msg(R.string.time_hours_minutes, minutes / 60, minutes % 60)
}

/** 스텝 번호는 그리는 단계에서만 뜻이 있다. */
fun progressLabel(state: GenState.Running): Msg {
    if (state.cancelling) return msg(R.string.cancelling)
    return state.progress?.let(::stageLabel) ?: msg(R.string.preparing)
}

fun stageLabel(p: GenEvent.Progress): Msg =
    if (p.stage == Stage.SAMPLE) listOf(p.stage.label, Msg.Raw("${p.step}/${p.totalSteps}")).join(" ") else p.stage.label

/** 예: 캐릭터, 캐릭터, 스타일 (두 캐릭터) */
fun referenceLabel(modes: List<Msg>, twoCharacters: Boolean): Msg =
    modes.join(", ").let { if (twoCharacters) msg(R.string.references_two, it) else it }

/** [label]은 판의 이름 */
fun importTitle(state: ImportState.Running, label: Msg? = null) =
    if (label == null) msg(if (state.downloading) R.string.downloading_model else R.string.adding_model)
    else msg(if (state.downloading) R.string.downloading_named else R.string.adding_named, label)

fun importLabel(state: ImportState.Running) = when {
    state.cancelling -> msg(R.string.cancelling)
    state.totalBytes == 0L -> msg(R.string.preparing)
    else -> Msg.Raw("${fileSize(state.doneBytes)} / ${fileSize(state.totalBytes)}")
}

/** 받는 속도와 남은 시간. 폴더에서 넣을 때는 금방 끝나서 없다. */
fun paceLabel(state: ImportState.Running): Msg? {
    if (!state.downloading || state.cancelling || state.totalBytes == 0L) return null
    val speed = state.bytesPerSecond ?: return msg(R.string.download_connecting)
    val left = state.secondsLeft ?: return msg(R.string.download_waiting)
    val size = if (speed >= 10_000_000) "${speed / 1_000_000}MB" else "%.1fMB".format(speed / 1e6)
    return listOf(msg(R.string.download_rate, size), timeLeft(left)).join(", ")
}

private fun timeLeft(seconds: Long): Msg {
    val minutes = ((seconds + 59) / 60).toInt()
    return if (minutes <= 1) msg(R.string.download_almost) else msg(R.string.time_left, minutesText(minutes))
}

val ImportState.Failed.title get() = msg(if (downloading) R.string.download_failed else R.string.add_failed)

fun fileSize(bytes: Long) = if (bytes in 1..<100_000_000) "${(bytes / 1_000_000).coerceAtLeast(1)}MB" else "%.1fGB".format(bytes / 1e9)

/** 이름 둘까지만 적고 나머지는 세어서 적는다. */
fun fileSummary(names: List<String>): Msg =
    names.take(2).joinToString(", ").let { if (names.size > 2) msg(R.string.and_more, it, names.size - 2) else Msg.Raw(it) }

fun seconds(millis: Long) = msg(R.string.time_seconds_exact, "%.1f".format(millis / 1000f))

/** 0.05 단위라 끝자리 0은 떼고 1.0, 0.85처럼 쓴다. */
fun strengthText(value: Float) = "%.2f".format(value).let { if (it.endsWith("0")) it.dropLast(1) else it }
