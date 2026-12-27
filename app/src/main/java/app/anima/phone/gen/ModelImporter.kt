package app.anima.phone.gen

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.SaidException
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.ImportEvent
import app.anima.phone.msg
import app.anima.phone.said
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** [Running.downloading]처럼 이름에 download가 든 값은 인터넷에서 받는 일이었는지, 아니면 폴더에서 넣는 일이었는지를 가른다. */
sealed interface ImportState {
    data object Idle : ImportState

    /** [modelId] = 어느 판인가(ModelChoice.id). [bytesPerSecond]는 받을 때만 있다. 아직 모르면 null, 연결을 기다리는 중이면 0 */
    data class Running(
        val modelId: String,
        val downloading: Boolean,
        val doneBytes: Long = 0,
        val totalBytes: Long = 0,
        val cancelling: Boolean = false,
        val bytesPerSecond: Long? = null,
    ) : ImportState {
        val fraction get() = if (totalBytes > 0) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
        val secondsLeft get() = bytesPerSecond?.takeIf { it > 0 }?.let { (totalBytes - doneBytes) / it }
    }

    data class Done(val modelId: String, val downloaded: Boolean) : ImportState
    data class Failed(val modelId: String, val message: Msg, val downloading: Boolean) : ImportState
    data class Cancelled(val downloading: Boolean) : ImportState
}

/**
 * 모델을 인터넷에서 받거나, 고른 폴더에서 앱 안으로 옮긴다. [GenerationController]처럼 앱 전체에 하나이고, 화면이 사라져도 이어진다.
 * 받던 것은 앱이 종료돼도 남으므로, 판마다 얼마나 남았는지를 [mark] 파일에 적어 두었다가 [unfinished]로 알린다.
 */
class ModelImporter(
    private val scope: CoroutineScope,
    private val backend: AnimaBackend,
    private val resolver: ContentResolver,
    private val mark: File,
    private val connection: () -> Connection,
    private val holdProcess: () -> Unit,
) {
    private val _state = MutableStateFlow<ImportState>(ImportState.Idle)
    val state: StateFlow<ImportState> = _state.asStateFlow()
    private val active get() = _state.value is ImportState.Running

    private val _unfinished = MutableStateFlow(readMark())

    /** 받다가 만 판(ModelChoice.id)마다 더 받을 바이트. 그 뒤에 함께 쓰는 파일이 다른 판과 함께 들어왔으면 실제보다 클 수 있다 */
    val unfinished: StateFlow<Map<String, Long>> = _unfinished.asStateFlow()

    private var running: Job? = null

    /** 고른 폴더에서 넣는다. 메인 스레드에서만 부른다. */
    fun start(folder: Uri, modelId: String) =
        launch(modelId, downloading = false) { holdingFolder(folder) { collect(backend.importModels(folder, modelId)) } }

    /** 인터넷에서 받는다. [allowMetered]가 아니면 도중에 모바일 데이터로 넘어갔을 때 멈춘다. 메인 스레드에서만 부른다. */
    fun download(modelId: String, allowMetered: Boolean) = launch(modelId, downloading = true) {
        val speed = Speed()
        coroutineScope {
            val watch = launch {
                while (true) {
                    delay(1000)
                    if (!allowMetered && connection().metered) throw SaidException(msg(R.string.import_metered))
                    update { it.copy(bytesPerSecond = speed.at(SystemClock.elapsedRealtime())) }
                }
            }
            collect(backend.downloadModels(modelId)) { speed.add(SystemClock.elapsedRealtime(), it.doneBytes) }
            watch.cancel()
        }
    }

    fun cancel() {
        if (!active) return
        update { it.copy(cancelling = true) }
        running?.cancel()
    }

    /** 끝난 상태를 화면이 확인했을 때 */
    fun acknowledge() {
        if (!active) _state.value = ImportState.Idle
    }

    /** [modelId] 판을 지웠을 때 */
    fun forget(modelId: String) = write(_unfinished.value - modelId)

    private inline fun update(change: (ImportState.Running) -> ImportState.Running) {
        (_state.value as? ImportState.Running)?.let { _state.value = change(it) }
    }

    private fun launch(modelId: String, downloading: Boolean, work: suspend () -> Unit) {
        if (active) return
        _state.value = ImportState.Running(modelId, downloading)
        holdProcess()
        running = scope.launch {
            try {
                work()
                if (active) _state.value = ImportState.Failed(modelId, msg(R.string.import_no_result), downloading)
            } catch (e: CancellationException) {
                if (active) _state.value = ImportState.Cancelled(downloading)
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "모델 준비 실패", e)
                _state.value = ImportState.Failed(modelId, e.said(), downloading)
            }
        }
    }

    private suspend fun collect(events: Flow<ImportEvent>, onProgress: (ImportEvent.Progress) -> Unit = {}) = events.collect { event ->
        when (event) {
            is ImportEvent.Progress -> {
                onProgress(event)
                update { it.copy(doneBytes = event.doneBytes, totalBytes = event.totalBytes).also(::remember) }
            }
            is ImportEvent.Failed -> finish { ImportState.Failed(it.modelId, event.message, it.downloading) }
            ImportEvent.Done -> finish {
                forget(it.modelId)
                ImportState.Done(it.modelId, it.downloading)
            }
        }
    }

    private inline fun finish(result: (ImportState.Running) -> ImportState) {
        (_state.value as? ImportState.Running)?.let { _state.value = result(it) }
    }

    /** 파일에는 1%마다만 쓴다. */
    private fun remember(now: ImportState.Running) {
        if (now.doneBytes == 0L) {
            if (now.downloading) forget(now.modelId)
            return
        }
        if (!now.downloading) return write(emptyMap()) // 폴더에서 넣기 시작하면 백엔드가 받다 만 조각을 모두 지운다
        val before = _unfinished.value[now.modelId]
        val left = now.totalBytes - now.doneBytes
        val next = _unfinished.value + (now.modelId to left)
        if (before != null && left * 100 / now.totalBytes == before * 100 / now.totalBytes) _unfinished.value = next else write(next)
    }

    private fun write(next: Map<String, Long>) {
        if (next == _unfinished.value) return
        _unfinished.value = next
        try {
            if (next.isEmpty()) mark.delete() else mark.writeText(next.entries.joinToString("\n") { "${it.key}\t${it.value}" })
        } catch (e: IOException) {
            Log.w(TAG, "받던 양을 적지 못함", e)
        }
    }

    private fun readMark(): Map<String, Long> = if (!mark.exists()) emptyMap() else buildMap {
        for (line in mark.readLines()) put(line.substringBefore('\t'), line.substringAfter('\t', "").toLongOrNull() ?: continue)
    }

    /** 그냥 두면 화면이 닫힐 때 읽기 권한도 사라진다. 복사하는 동안만 붙잡는다. */
    private suspend fun holdingFolder(folder: Uri, work: suspend () -> Unit) {
        val held = try {
            resolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "폴더 권한을 유지할 수 없음", e)
            false
        }
        try {
            work()
        } finally {
            if (held) resolver.releasePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private companion object {
        const val TAG = "AnimaImport"
    }
}
