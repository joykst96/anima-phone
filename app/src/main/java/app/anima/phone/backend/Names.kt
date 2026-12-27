package app.anima.phone.backend

import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.msg

/** 백엔드가 쓰는 id의 이름. 이전 결과에도 id를 적어 두고 보일 때 여기서 찾는다. */
object Names {
    val MODELS = listOf("0.2", "1.1", "1.2", "1.2b").associate { "turbo-v$it" to msg(R.string.model_turbo, it) }
    val PLANS = mapOf("sp8" to msg(R.string.plan_default))
    val MODES = mapOf("char" to msg(R.string.mode_char), "char_style" to msg(R.string.mode_char_style), "style" to msg(R.string.mode_style))

    fun model(id: String, saved: String = "") = MODELS[id] ?: other(id, saved)
    fun plan(id: String, saved: String = "") = PLANS[id] ?: other(id, saved)
    fun mode(id: String) = MODES[id] ?: Msg.Raw(id)

    /** 이제 없는 것이면 그때 적어 둔 이름, 그것도 없으면 id */
    private fun other(id: String, saved: String): Msg = Msg.Raw(saved.ifEmpty { id })
}
