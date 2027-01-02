package app.anima.phone.ui

import android.util.Size
import app.anima.phone.Msg
import app.anima.phone.backend.Capabilities
import app.anima.phone.backend.ModelChoice
import app.anima.phone.backend.Plan
import app.anima.phone.backend.SizeGroup
import app.anima.phone.data.Draft
import kotlin.math.abs
import kotlin.math.ln

/** 고를 수 있는 판. 판이 하나뿐인 백엔드도 같은 모양으로 다룬다. */
val Capabilities.choices: List<ModelChoice>
    get() = models.ifEmpty { listOf(ModelChoice("", Msg.NONE, modelReady, missingBytes, ownBytes = 0)) }

/** 그릴 판. 고른 적이 없으면 바로 쓸 수 있는 첫 판이고, 고른 판이 아직 없으면 없는 그대로 돌려준다. */
fun Capabilities.chosen(d: Draft): ModelChoice =
    choices.let { all -> all.find { it.id == d.modelId } ?: all.find { it.ready } ?: all.first() }

/** 받다가 만 판이면 더 받을 바이트, 아니면 null. 적어 둔 양보다 모자란 양이 더 적으면 그 사이 다른 판과 함께 채워진 것이다. */
fun ModelChoice.leftOf(unfinished: Map<String, Long>): Long? = unfinished[id]?.takeIf { it < missingBytes }

fun Capabilities.groupOf(size: Size?): SizeGroup? = sizeGroups.find { g -> g.options.any { it.size == size } }

/** 이 입력에서 고를 수 있는 속도 모드. 512급은 작은 그래프 하나로만 그려서 고를 것이 없고, 구도 제어와 인페인트는 그것을 넣을 수 있는 모드만 된다. */
fun Capabilities.plansFor(d: Draft): List<Plan> = when {
    groupOf(d.size)?.fixedPlan == true -> plans.take(1)
    controls(d) || inpaints(d) -> plans.filter { it.guided || chosen(d).guidedFull }.ifEmpty { plans }
    else -> plans
}

/** 지금 고른 판과 크기에서 희소 어텐션을 고를 수 있는가. 512급은 토큰이 적어 이득이 없다 */
fun Capabilities.hasSparse(d: Draft) = chosen(d).sparse && groupOf(d.size)?.fixedPlan != true

/** LLLite를 받는 1024급 그래프에는 희소 어텐션판이 없어 그동안은 쉰다. 스케치에는 LLLite를 쓰지 않는다 */
fun Capabilities.sparseRests(d: Draft) = (controls(d) || inpaints(d) && !d.inpaint!!.sketch) && plansFor(d).find { it.id == d.planId }?.speed == false

fun Capabilities.sparses(d: Draft) = hasSparse(d) && !sparseRests(d)

fun Capabilities.inpaints(d: Draft) = inpaint && d.inpaint != null

/** 구도 제어를 실제로 쓰는가. 인페인트를 하는 동안에는 쉰다. */
fun Capabilities.controls(d: Draft) = controlKinds.isNotEmpty() && d.control?.enabled == true && !inpaints(d)

/** [ratio]에 가장 가까운 비율의 크기. 묶음은 지금 고른 것을 지킨다. */
fun Capabilities.nearest(width: Int, height: Int, now: Size?): Size {
    val options = (groupOf(now) ?: sizeGroups.firstOrNull())?.options?.map { it.size } ?: sizes
    val ratio = ln(width.toFloat() / height)
    return options.minBy { abs(ln(it.width.toFloat() / it.height) - ratio) }
}

/** 묶음을 [to]로 바꾼 크기. 비율은 지킨다. */
fun Capabilities.moveTo(to: SizeGroup, from: Size?): Size {
    val ratio = groupOf(from)?.options?.find { it.size == from }?.ratio
    return (to.options.find { it.ratio == ratio } ?: to.options.first()).size
}
