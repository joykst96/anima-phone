package app.anima.phone.gen

import android.os.SystemClock
import android.util.Log
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.ErrorCode
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.Plan
import app.anima.phone.backend.RefMode
import app.anima.phone.data.HistoryEntry
import app.anima.phone.data.HistoryStore
import app.anima.phone.data.ResultInfo
import app.anima.phone.data.UsedLora
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 요청과, 결과에 함께 적어 둘 표시용 정보. [seconds]는 전체 예상 시간이고 0이면 모른다.
 * [refModes] = 참조 그림마다의 모드([GenRequest.references]와 같은 순서), [modelLabel] = 판의 이름(하나뿐이면 "")
 */
data class GenJob(
    val request: GenRequest, val plan: Plan, val refModes: List<RefMode>, val loras: List<UsedLora>, val seconds: Int,
    val modelLabel: String = "",
)

sealed interface GenState {
    data object Idle : GenState

    /** [startedAt]은 SystemClock.elapsedRealtime 기준 */
    data class Running(
        val job: GenJob,
        val startedAt: Long,
        val progress: GenEvent.Progress? = null,
        val cancelling: Boolean = false,
    ) : GenState

    data class Done(val entry: HistoryEntry) : GenState
    data class Failed(val code: ErrorCode, val message: String) : GenState
    data object Cancelled : GenState

    /** 지난번에 그리던 중에 앱이 종료됐다. 앱이 새로 떴을 때만 나온다. */
    data object Interrupted : GenState
}

/**
 * 앱 전체에 하나. 화면이 다시 만들어져도 이어지고, 그동안 [GenerationService]가 프로세스를 붙잡는다.
 * 그래도 화면이 꺼지거나 앱이 뒤로 가면 시스템이 앱을 종료할 수 있다(모델이 램 3.7GB를 쓴다, 실측).
 * 그래서 그리는 동안 [mark] 파일을 두고, 새로 떴는데 그 파일이 남아 있으면 [GenState.Interrupted]로 알린다.
 */
class GenerationController(
    private val scope: CoroutineScope,
    private val backend: AnimaBackend,
    private val history: HistoryStore,
    private val mark: File,
    private val holdProcess: () -> Unit,
) {
    private val _state = MutableStateFlow<GenState>(if (mark.delete()) GenState.Interrupted else GenState.Idle)
    val state: StateFlow<GenState> = _state.asStateFlow()
    val active get() = _state.value is GenState.Running

    private var running: Job? = null

    /** 메인 스레드에서만 부른다. 이미 도는 중이면 false. */
    fun start(job: GenJob): Boolean {
        if (active) return false
        try {
            mark.createNewFile()
        } catch (e: IOException) {
            Log.w(TAG, "그리는 중 표시를 남기지 못함", e)
        }
        _state.value = GenState.Running(job, SystemClock.elapsedRealtime())
        holdProcess()
        running = scope.launch { run(job) }
        return true
    }

    /** 백엔드가 실제로 멈출 때까지는 '취소하는 중'으로 남는다. NPU는 스텝 중간에 못 멈출 수 있다. */
    fun cancel() {
        val now = _state.value as? GenState.Running ?: return
        _state.value = now.copy(cancelling = true)
        running?.cancel()
    }

    /** 끝난 상태(완료·실패·취소)를 화면이 확인했을 때 */
    fun acknowledge() {
        if (!active) _state.value = GenState.Idle
    }

    private suspend fun run(job: GenJob) {
        try {
            backend.generate(job.request).collect { event ->
                when (event) {
                    is GenEvent.Progress -> updateRunning { it.copy(progress = event) }
                    is GenEvent.Failed -> _state.value = GenState.Failed(event.code, event.message)
                    is GenEvent.Done -> withContext(NonCancellable) { finish(job, event) }
                }
            }
            if (active) fail(ErrorCode.INTERNAL, "백엔드가 결과 없이 끝났습니다.")
        } catch (e: CancellationException) {
            if (active) _state.value = GenState.Cancelled
            throw e
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "생성 실패", e)
            fail(ErrorCode.LOW_MEMORY, "앱에 남은 메모리가 없습니다.")
        } catch (e: Exception) {
            Log.e(TAG, "생성 실패", e)
            fail(ErrorCode.INTERNAL, e.message ?: e.javaClass.simpleName)
        } finally {
            mark.delete()
        }
    }

    private suspend fun finish(job: GenJob, done: GenEvent.Done) {
        val info = ResultInfo(
            prompt = job.request.prompt,
            negativePrompt = job.request.negativePrompt,
            seed = done.seed,
            planId = job.plan.id,
            planLabel = job.plan.label,
            refModes = job.refModes.map { it.label },
            twoCharacters = job.request.twoCharacters,
            loras = job.loras,
            timings = done.timings,
            promptCut = done.promptCut,
            modelId = job.request.modelId,
            modelLabel = job.modelLabel,
        )
        _state.value = try {
            GenState.Done(history.add(done.image, info))
        } catch (e: IOException) {
            Log.e(TAG, "결과 저장 실패", e)
            GenState.Failed(ErrorCode.INTERNAL, "그림은 완성됐지만 기기에 저장하지 못했습니다. 저장 공간을 확인하세요.")
        }
    }

    private fun fail(code: ErrorCode, message: String) {
        _state.value = GenState.Failed(code, message)
    }

    private inline fun updateRunning(change: (GenState.Running) -> GenState.Running) {
        (_state.value as? GenState.Running)?.let { _state.value = change(it) }
    }

    private companion object {
        const val TAG = "AnimaGeneration"
    }
}
