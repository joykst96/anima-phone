package app.anima.phone.ui

import android.util.Size
import app.anima.phone.Msg
import app.anima.phone.backend.Capabilities
import app.anima.phone.backend.ModelChoice
import app.anima.phone.backend.SizeGroup
import app.anima.phone.data.Draft

/** 고를 수 있는 판. 판이 하나뿐인 백엔드도 같은 모양으로 다룬다. */
val Capabilities.choices: List<ModelChoice>
    get() = models.ifEmpty { listOf(ModelChoice("", Msg.NONE, modelReady, missingBytes, ownBytes = 0)) }

/** 그릴 판. 고른 적이 없으면 바로 쓸 수 있는 첫 판이고, 고른 판이 아직 없으면 없는 그대로 돌려준다. */
fun Capabilities.chosen(d: Draft): ModelChoice =
    choices.let { all -> all.find { it.id == d.modelId } ?: all.find { it.ready } ?: all.first() }

/** 받다가 만 판이면 더 받을 바이트, 아니면 null. 적어 둔 양보다 모자란 양이 더 적으면 그 사이 다른 판과 함께 채워진 것이다. */
fun ModelChoice.leftOf(unfinished: Map<String, Long>): Long? = unfinished[id]?.takeIf { it < missingBytes }

fun Capabilities.groupOf(size: Size?): SizeGroup? = sizeGroups.find { g -> g.options.any { it.size == size } }

/** 묶음을 [to]로 바꾼 크기. 비율은 지킨다. */
fun Capabilities.moveTo(to: SizeGroup, from: Size?): Size {
    val ratio = groupOf(from)?.options?.find { it.size == from }?.ratio
    return (to.options.find { it.ratio == ratio } ?: to.options.first()).size
}
