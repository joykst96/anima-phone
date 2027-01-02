package app.anima.phone.ui

import android.content.res.Configuration
import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.anima.phone.MainActivity
import kotlinx.coroutines.delay

// DeX처럼 큰 창에서 쓸 때. 배치와 단축키는 웹 아니마(anima-webgpu-next)를 따른다.

/** 설정과 그림을 나란히 놓을 만큼 넓은지. 창 크기를 바꾸면 따라 바뀐다. */
@Composable
fun isWide() = LocalConfiguration.current.screenWidthDp >= 900

/** DeX 창이 작업 표시줄 밑으로 들어간 만큼. 알려 주는 것이 없어 보이는 동안 1초마다 묻는다. 폰 화면에서는 묻지 않는다. */
@Composable
fun coveredBelow(): Dp {
    val activity = LocalActivity.current as? MainActivity ?: return 0.dp
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalConfiguration.current // 창의 크기나 방식이 바뀌면 다시 정한다
    val px by produceState(0, activity, lifecycle, window) {
        if (activity.onPhoneScreen()) value = 0
        else lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = activity.coveredBelow()
                delay(1000)
            }
        }
    }
    return with(LocalDensity.current) { px.toDp() }
}

/** 넓은 창에서 설정이 놓이는 왼쪽 열의 폭 */
val SIDE_WIDTH = 420.dp

/** 글만 있는 화면은 창이 넓어도 이만큼만 쓴다 */
val PAGE_WIDTH = 720.dp

/** 물리 키보드가 붙어 있는지. 폰의 화면 키보드는 아니다. */
@Composable
fun hasKeyboard() = LocalConfiguration.current.run {
    keyboard == Configuration.KEYBOARD_QWERTY && hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
}

/** 창 어디에 초점이 있든 받는 단축키. 나중에 놓인 것이 먼저 받고, 대화상자나 펼친 목록이 떠 있으면 그쪽이 받는다. */
@Composable
fun OnKey(handle: (KeyEvent) -> Boolean) {
    val keys = (LocalActivity.current as? MainActivity)?.keys ?: return
    val latest by rememberUpdatedState(handle)
    DisposableEffect(keys) {
        val mine = { event: KeyEvent -> latest(event) }
        keys += mine
        onDispose { keys -= mine }
    }
}

/** 누르고 있는 동안 되풀이되는 것은 뺀 첫 누름 */
val KeyEvent.first get() = action == KeyEvent.ACTION_DOWN && repeatCount == 0
val KeyEvent.isEnter get() = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

/** 마우스 휠. [handle]이 true면 바깥의 스크롤로 넘기지 않는다. 위로 굴리면 y가 음수다. */
fun Modifier.onWheel(handle: PointerInputScope.(event: PointerEvent, delta: Offset) -> Boolean) = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            if (event.type != PointerEventType.Scroll) continue
            val change = event.changes.first()
            if (!change.isConsumed && handle(event, change.scrollDelta)) event.changes.forEach { it.consume() }
        }
    }
}
