package app.anima.phone.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import app.anima.phone.Msg
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.ImportEvent
import app.anima.phone.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

sealed interface ObjectState {
    /** 아직 아무것도 안 했다 */
    data object Idle : ObjectState

    /** 모델을 받아야 한다 */
    data class Missing(val bytes: Long) : ObjectState
    data class Downloading(val fraction: Float) : ObjectState

    /** 그림을 읽는 중. 그림마다 한 번 */
    data object Reading : ObjectState
    data object Ready : ObjectState
    data object Finding : ObjectState
    data class Failed(val message: Msg, val downloading: Boolean) : ObjectState
}

/**
 * 칠하는 그림 하나에서 물건을 찾는다. 물건 도구를 고를 때 그림을 읽어 두고, 읽는 중에 누른 것은 다 읽은 뒤에 찾는다.
 * [key] = 그림마다 다른 이름. 같은 이름이면 다시 읽지 않는다. [allowed]가 false면(그리는 중) 아무것도 하지 않는다.
 */
class ObjectPicker(
    private val scope: CoroutineScope, private val backend: AnimaBackend, private val editor: InpaintEditor, private val key: String, private val allowed: () -> Boolean,
) {
    var state by mutableStateOf<ObjectState>(ObjectState.Idle)
        private set

    /** 찾고 있는 자리 */
    var target by mutableStateOf<Offset?>(null)
        private set
    private var work: Job? = null

    fun prepare() {
        if (work?.isActive != true && state != ObjectState.Ready) start { look() }
    }

    fun download() {
        if (work?.isActive == true) return
        start(downloading = true) {
            state = ObjectState.Downloading(0f)
            var failed: Msg? = null
            backend.downloadObjects().collect {
                when (it) {
                    is ImportEvent.Progress -> state = ObjectState.Downloading(if (it.totalBytes > 0) it.doneBytes.toFloat() / it.totalBytes else 0f)
                    is ImportEvent.Failed -> failed = it.message
                    ImportEvent.Done -> Unit
                }
            }
            failed?.let { state = ObjectState.Failed(it, true) } ?: look()
        }
    }

    fun pick(at: Offset) {
        if (!allowed() || state is ObjectState.Missing || state is ObjectState.Downloading || (state as? ObjectState.Failed)?.downloading == true) return
        target = at
        if (work?.isActive != true) start { look() }
    }

    /** 다른 도구로 바꾸면 늦게 찾은 것을 칠하지 않는다. 그림 읽기는 이어 둔다. */
    fun forget() { target = null }

    /** 하던 것을 멈춘다. 받던 것은 남아 다음에 이어 받는다. */
    fun stop() {
        target = null
        work?.cancel()
        state = ObjectState.Idle
    }

    private suspend fun look() {
        val missing = backend.objectBytes()
        if (missing > 0) {
            target = null
            state = ObjectState.Missing(missing)
            return
        }
        state = ObjectState.Reading
        backend.readObjects(editor.base, key)
        while (true) {
            val at = target ?: break
            state = ObjectState.Finding
            val found = backend.findObjects(key, at.x, at.y, editor.size)
            if (target != at) continue // 그새 다른 곳을 눌렀거나 그만두었다
            target = null
            editor.put(at.x, at.y, found)
        }
        state = ObjectState.Ready
    }

    private fun start(downloading: Boolean = false, block: suspend () -> Unit) {
        if (!allowed()) return
        work = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("AnimaObjects", "물건 찾기 실패", e)
                target = null
                state = ObjectState.Failed(e.said(), downloading)
            }
        }
    }
}
