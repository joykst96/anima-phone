package app.anima.phone

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import java.io.IOException

/**
 * 화면에 보일 글. 만든 때가 아니라 보일 때의 언어로 바뀐다. 화면 밖(백엔드, 대기열)에서 만들어 오래 들고 있을 수 있어서 글자로 바꿔 두지 않는다.
 * 문구는 res/values(영어)와 res/values-ko(한국어)에 있다.
 */
sealed interface Msg {
    /** [args]에 [Msg]가 있으면 그것도 보일 때 바뀐다 */
    data class Res(@param:StringRes val id: Int, val args: List<Any>) : Msg

    /** 수에 따라 달라지는 글. 첫 인자는 늘 [count]다 */
    data class Count(@param:PluralsRes val id: Int, val count: Int, val args: List<Any>) : Msg

    /** 옮길 수 없는 글: 파일 이름, 시스템이 준 오류 */
    data class Raw(val text: String) : Msg
    data class Joined(val parts: List<Msg>, val separator: String) : Msg

    fun get(res: Resources): String = when (this) {
        is Res -> if (args.isEmpty()) res.getString(id) else res.getString(id, *args.filled(res))
        is Count -> res.getQuantityString(id, count, count, *args.filled(res))
        is Raw -> text
        is Joined -> parts.joinToString(separator) { it.get(res) }
    }

    companion object {
        val NONE: Msg = Raw("")
        private fun List<Any>.filled(res: Resources) = Array(size) { i -> this[i].let { if (it is Msg) it.get(res) else it } }
    }
}

fun msg(@StringRes id: Int, vararg args: Any): Msg = Msg.Res(id, args.toList())
fun counted(@PluralsRes id: Int, count: Int, vararg args: Any): Msg = Msg.Count(id, count, args.toList())

fun List<Msg>.join(separator: String): Msg = singleOrNull() ?: Msg.Joined(this, separator)

/** 문장들을 띄어 잇는다. */
fun sentences(vararg parts: Msg?): Msg = parts.filterNotNull().join(" ")

@Composable
fun Msg.text(): String = get(LocalResources.current)

/** 까닭을 그대로 보여 줄 수 있는 실패 */
class SaidException(val text: Msg) : IOException(text.toString())

/** 화면에 보일 까닭 */
fun Throwable.said(): Msg = (this as? SaidException)?.text ?: Msg.Raw(message ?: javaClass.simpleName)
