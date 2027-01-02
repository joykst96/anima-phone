package app.anima.phone.gen

import android.os.SystemClock
import android.util.Log
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.ErrorCode
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.Plan
import app.anima.phone.backend.RefMode
import app.anima.phone.data.HistoryEntry
import app.anima.phone.data.HistoryStore
import app.anima.phone.data.PromptSource
import app.anima.phone.data.ResultInfo
import app.anima.phone.data.UsedControl
import app.anima.phone.data.UsedInpaint
import app.anima.phone.data.UsedLora
import app.anima.phone.msg
import app.anima.phone.said
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 요청과, 결과에 함께 적어 둘 표시용 정보. [seconds]는 전체 예상 시간이고 0이면 모른다.
 * [refModes] = 참조 그림마다의 모드([GenRequest.references]와 같은 순서), [modelLabel]과 [planLabel] = 판과 속도의 지금 이름(판이 하나뿐이면 ""),
 * [source] = 와일드카드를 펼치기 전의 글(펼칠 것이 없었으면 null)
 */
data class GenJob(
    val request: GenRequest, val plan: Plan, val refModes: List<RefMode>, val loras: List<UsedLora>, val seconds: Int,
    val modelLabel: String = "", val source: PromptSource? = null, val planLabel: String = "",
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
    data class Failed(val code: ErrorCode, val message: Msg) : GenState
    data object Cancelled : GenState

    /** 지난번에 그리던 중에 앱이 종료됐다. 앱이 새로 떴을 때만 나온다. */
    data object Interrupted : GenState
}

/** 한 번에 넣은 그림들 가운데 아직 시작하지 않은 것 */
data class Batch(val id: Int, val jobs: List<GenJob>)

/** 차례를 기다리는 그림들. [started]·[done]·[failed]는 이번에 쉬지 않고 이어 그리는 동안 센 수다. */
data class GenQueue(val batches: List<Batch> = emptyList(), val started: Int = 0, val done: Int = 0, val failed: Int = 0) {
    val waiting get() = batches.sumOf { it.jobs.size }
    val total get() = started + waiting
}

/**
 * 앱 전체에 하나. 화면이 다시 만들어져도 이어지고, 그동안 [GenerationService]가 프로세스를 붙잡는다.
 * NPU가 한 번에 한 장만 그리므로 나머지는 [queue]에서 기다린다. 다음 장이 있으면 [GenState.Running]에서 [GenState.Running]으로 바로 넘어가고,
 * 끝난 상태(완료·실패·취소)는 멈출 때만 나온다.
 * 화면이 꺼지거나 앱이 뒤로 가면 시스템이 앱을 종료할 수 있다(모델이 램 3.7GB를 쓴다, 실측).
 * 그래서 그리는 동안 [mark] 파일에 기다리는 장수를 적어 두고, 새로 떴는데 그 파일이 남아 있으면 [GenState.Interrupted]로 알린다.
 * 모두 메인 스레드에서만 부른다.
 */
class GenerationController(
    private val scope: CoroutineScope,
    private val backend: AnimaBackend,
    private val history: HistoryStore,
    private val mark: File,
    private val holdProcess: () -> Unit,
) {
    /** 지난번에 앱이 종료되며 사라진, 기다리던 그림 수 */
    val lost: Int = if (mark.exists()) mark.readText().toIntOrNull() ?: 0 else 0

    private val _state = MutableStateFlow<GenState>(if (mark.delete()) GenState.Interrupted else GenState.Idle)
    val state: StateFlow<GenState> = _state.asStateFlow()
    val active get() = _state.value is GenState.Running

    private val _queue = MutableStateFlow(GenQueue())
    val queue: StateFlow<GenQueue> = _queue.asStateFlow()

    private var drawing: Job? = null
    private var batchId = 0

    fun start(job: GenJob) = start(listOf(job))

    /** 그리는 중이면 맨 뒤에 넣는다. 멈춰 있으면 남아 있던 것보다 먼저 그린다(그것 때문에 멈췄을 수 있다). */
    fun start(jobs: List<GenJob>) {
        if (jobs.isEmpty()) return
        val batch = Batch(++batchId, jobs)
        _queue.update { it.copy(batches = if (active) it.batches + batch else listOf(batch) + it.batches) }
        if (active) note() else resume()
    }

    /** 멈춘 뒤 남아 있는 것을 이어서 그린다. */
    fun resume() {
        if (active) return
        _queue.update { GenQueue(it.batches) }
        val first = take() ?: return
        holdProcess()
        scope.launch {
            var job = first
            var failures = 0
            while (true) {
                val end = draw(job)
                failures = if (end is GenState.Failed) failures + 1 else 0
                _queue.update { it.copy(done = it.done + if (end is GenState.Done) 1 else 0, failed = it.failed + if (end is GenState.Failed) 1 else 0) }
                // 한 번은 그때만의 일일 수 있어 다음 장으로 넘어가고, 거듭되면 나머지를 남긴 채 멈춘다
                val stop = failures >= MAX_FAILURES || end is GenState.Failed && end.code in HOPELESS
                job = (if (stop) null else take()) ?: return@launch stop(end)
            }
        }
    }

    /** 다음 그림을 꺼내 그리는 중으로 바꾼다. */
    private fun take(): GenJob? {
        val batch = _queue.value.batches.firstOrNull() ?: return null
        val rest = batch.jobs.drop(1)
        _queue.update { q -> q.copy(batches = (if (rest.isEmpty()) emptyList() else listOf(batch.copy(jobs = rest))) + q.batches.drop(1), started = q.started + 1) }
        note()
        _state.value = GenState.Running(batch.jobs[0], SystemClock.elapsedRealtime())
        return batch.jobs[0]
    }

    private fun stop(end: GenState) {
        mark.delete()
        _state.value = end
    }

    private fun note() {
        try {
            mark.writeText("${_queue.value.waiting}")
        } catch (e: IOException) {
            Log.w(TAG, "그리는 중 표시를 남기지 못함", e)
        }
    }

    /** 그리던 것과 기다리던 것을 모두 그만둔다. */
    fun cancel() {
        _queue.update { it.copy(batches = emptyList()) }
        skip()
    }

    /**
     * 그리던 것만 그만두고 다음 장으로 넘어간다.
     * 백엔드가 실제로 멈출 때까지는 '취소하는 중'으로 남는다. NPU는 스텝 중간에 못 멈출 수 있다.
     */
    fun skip() {
        val now = _state.value as? GenState.Running ?: return
        _state.value = now.copy(cancelling = true)
        drawing?.cancel()
    }

    /** 기다리는 것 가운데 [batch]를 뺀다. */
    fun remove(batch: Int) {
        _queue.update { q -> q.copy(batches = q.batches.filterNot { it.id == batch }) }
        if (active) note()
    }

    fun clearWaiting() = _queue.update { it.copy(batches = emptyList()) }

    /** 끝난 상태(완료·실패·취소)를 화면이 확인했을 때 */
    fun acknowledge() {
        if (!active) _state.value = GenState.Idle
    }

    /** 한 장을 그리고 끝난 상태를 돌려준다. [skip]은 이 한 장만 멈춘다. */
    private suspend fun draw(job: GenJob): GenState {
        var end: GenState? = null
        if ((_state.value as? GenState.Running)?.cancelling == true) return GenState.Cancelled // 시작하기도 전에 취소했다
        val work = scope.launch(start = CoroutineStart.LAZY) { run(job) { end = it } }
        drawing = work
        work.join()
        drawing = null
        return end ?: GenState.Cancelled
    }

    private suspend fun run(job: GenJob, end: (GenState) -> Unit) {
        var ended = false
        fun finish(state: GenState) {
            ended = true
            end(state)
        }
        try {
            backend.generate(job.request).collect { event ->
                when (event) {
                    is GenEvent.Progress -> updateRunning { it.copy(progress = event) }
                    is GenEvent.Failed -> finish(GenState.Failed(event.code, event.message))
                    is GenEvent.Done -> withContext(NonCancellable) { finish(save(job, event)) }
                }
            }
            if (!ended) finish(GenState.Failed(ErrorCode.INTERNAL, msg(R.string.fail_no_result)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "생성 실패", e)
            finish(GenState.Failed(ErrorCode.LOW_MEMORY, msg(R.string.fail_app_memory)))
        } catch (e: Exception) {
            Log.e(TAG, "생성 실패", e)
            finish(GenState.Failed(ErrorCode.INTERNAL, e.said()))
        }
    }

    private suspend fun save(job: GenJob, done: GenEvent.Done): GenState {
        val info = ResultInfo(
            prompt = job.request.prompt,
            negativePrompt = job.request.negativePrompt,
            seed = done.seed,
            planId = job.plan.id,
            planLabel = job.planLabel,
            sparse = job.request.sparse,
            refModes = job.refModes.map { it.id },
            twoCharacters = job.request.twoCharacters,
            loras = job.loras,
            timings = done.timings,
            promptCut = done.promptCut,
            modelId = job.request.modelId,
            modelLabel = job.modelLabel,
            source = job.source,
            control = job.request.control?.let { UsedControl(it.kind, it.strength) },
            inpaint = job.request.inpaint?.let { UsedInpaint(it.denoise, it.sketch) },
        )
        val before = job.request.inpaint?.takeIf { !it.sketch }?.image?.path?.let(::File)
        return try {
            GenState.Done(history.add(done.image, info, before))
        } catch (e: IOException) {
            Log.e(TAG, "결과 저장 실패", e)
            GenState.Failed(ErrorCode.INTERNAL, msg(R.string.fail_store))
        }
    }

    private inline fun updateRunning(change: (GenState.Running) -> GenState.Running) {
        (_state.value as? GenState.Running)?.let { _state.value = change(it) }
    }

    private companion object {
        const val TAG = "AnimaGeneration"
        const val MAX_FAILURES = 2

        /** 다음 장도 똑같이 실패한다 */
        val HOPELESS = setOf(ErrorCode.MODEL_MISSING, ErrorCode.UNSUPPORTED_DEVICE)
    }
}
