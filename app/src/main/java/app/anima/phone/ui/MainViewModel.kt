package app.anima.phone.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.Size
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.anima.phone.AnimaApplication
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.backend.Capabilities
import app.anima.phone.backend.ErrorCode
import app.anima.phone.backend.FakeBackend
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.LoraUse
import app.anima.phone.backend.MAX_SEED
import app.anima.phone.backend.ModelChoice
import app.anima.phone.backend.RefMode
import app.anima.phone.backend.Reference
import app.anima.phone.counted
import app.anima.phone.data.Draft
import app.anima.phone.data.HistoryEntry
import app.anima.phone.data.ImageExporter
import app.anima.phone.data.LoraItem
import app.anima.phone.data.PromptSource
import app.anima.phone.data.UsedLora
import app.anima.phone.data.UpdateCheck
import app.anima.phone.gen.Connection
import app.anima.phone.gen.GenJob
import app.anima.phone.gen.GenQueue
import app.anima.phone.gen.GenState
import app.anima.phone.gen.ImportState
import app.anima.phone.join
import app.anima.phone.msg
import app.anima.phone.said
import app.anima.phone.sentences
import app.anima.phone.wildcard.Filled
import app.anima.phone.wildcard.Template
import app.anima.phone.wildcard.WildcardException
import app.anima.phone.wildcard.WildcardName
import app.anima.phone.wildcard.escape
import app.anima.phone.wildcard.stripCommentLines
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

sealed interface CapsState {
    data object Loading : CapsState
    data class Ready(val caps: Capabilities) : CapsState
    data class Error(val message: Msg) : CapsState
}

/** 생성하기 전에 와일드카드를 받아 펼치는 중. [error]가 있으면 그러다 실패한 것 */
data class Filling(val error: Msg? = null)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AnimaApplication
    private val controller = app.controller
    private val importer = app.importer
    private val fake = app.backend as? FakeBackend

    val isFake get() = fake != null
    val history = app.history.entries
    val generation: StateFlow<GenState> = controller.state
    val queue: StateFlow<GenQueue> = controller.queue

    /** 지난번에 앱이 종료되며 사라진, 기다리던 그림 수 */
    val lost get() = controller.lost

    /** 그리는 동안 다음에 그릴 것을 적는 중 */
    private val _adding = MutableStateFlow(false)
    val adding = _adding.asStateFlow()
    val models: StateFlow<ImportState> = importer.state

    /** 받다가 만 판마다 더 받을 바이트 */
    val unfinished: StateFlow<Map<String, Long>> = importer.unfinished

    /** 쓴 만큼 요금이 나올 수 있는 연결이라 받을지 물어보는 중 */
    private val _askMetered = MutableStateFlow<Connection?>(null)
    val askMetered = _askMetered.asStateFlow()

    private val _caps = MutableStateFlow<CapsState>(CapsState.Loading)
    val caps = _caps.asStateFlow()

    private val _draft = MutableStateFlow(app.drafts.load())
    val draft = _draft.asStateFlow()

    /** 태그와 와일드카드 이름 자동완성 */
    val suggestions = TagSuggestions(app.tags, app.wildcards, viewModelScope, ::rememberWildcard)

    private val _filling = MutableStateFlow<Filling?>(null)
    val filling = _filling.asStateFlow()
    private var fillJob: Job? = null

    var wakaakaUser by app.settings::wakaakaUser
    suspend fun wildcardList(fresh: Boolean) = app.wildcards.list(fresh)

    val version get() = app.updates.current
    private val _update = MutableStateFlow<UpdateCheck.State?>(null)
    /** 이번에 앱을 켜고 확인한 결과. 아직 안 눌렀으면 null */
    val update = _update.asStateFlow()
    fun checkUpdate() {
        if (_update.value == UpdateCheck.State.Checking) return
        _update.value = UpdateCheck.State.Checking
        viewModelScope.launch { _update.value = app.updates.check() }
    }

    private val _scenario = MutableStateFlow(fake?.scenario ?: FakeScenario.NORMAL)
    val scenario = _scenario.asStateFlow()

    private val _messages = Channel<Msg>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init {
        refreshCapabilities()
        viewModelScope.launch { dropOldReferences() }
        viewModelScope.launch { recheckLoras() }
        viewModelScope.launch {
            controller.state.collect {
                if (it !is GenState.Running) _adding.value = false // 적던 것은 그대로 생성 화면에 남는다
                when (it) {
                    is GenState.Cancelled -> {
                        say(msg(R.string.said_cancelled))
                        controller.acknowledge()
                    }
                    is GenState.Failed -> {
                        if (it.code == ErrorCode.MODEL_MISSING || it.code == ErrorCode.UNSUPPORTED_DEVICE) refreshCapabilities()
                    }
                    is GenState.Done -> queue.value.failed.let { n -> if (n > 0) say(counted(R.plurals.said_failed_some, n)) }
                    else -> Unit
                }
            }
        }
        viewModelScope.launch {
            importer.state.collect {
                when (it) {
                    is ImportState.Cancelled -> {
                        say(
                            if (!it.downloading) msg(R.string.said_add_stopped)
                            else msg(R.string.said_download_stopped),
                        )
                        importer.acknowledge()
                        refreshCapabilities()
                    }
                    is ImportState.Done -> refreshCapabilities()
                    is ImportState.Failed -> {
                        // 받는 동안 다른 판을 골랐으면 그림 자리에는 이 실패가 나오지 않는다.
                        if (readyCaps()?.chosen(_draft.value)?.id != it.modelId) say(listOf(it.title, it.message).join(". "))
                        refreshCapabilities()
                    }
                    else -> Unit
                }
            }
        }
    }

    /** 고른 판을 넣는다. */
    fun importModels(folder: Uri) {
        val model = readyCaps()?.chosen(_draft.value) ?: return
        controller.acknowledge()
        importer.start(folder, model.id)
    }

    /** 고른 판 받기를 시작했으면 true. 연결이 없으면 알리고, 쓴 만큼 요금이 나올 수 있으면 [askMetered]로 먼저 묻는다. */
    fun download(allowMetered: Boolean = false): Boolean {
        _askMetered.value = null
        val model = readyCaps()?.chosen(_draft.value) ?: return false
        val connection = Connection.now(app)
        when {
            connection == Connection.NONE -> say(msg(R.string.said_offline))
            connection.metered && !allowMetered -> _askMetered.value = connection
            else -> {
                controller.acknowledge()
                importer.download(model.id, allowMetered)
                return true
            }
        }
        return false
    }
    fun declineMetered() { _askMetered.value = null }
    fun cancelImport() = importer.cancel()
    fun dismissImport() = importer.acknowledge()

    fun deleteModel(model: ModelChoice) {
        viewModelScope.launch {
            if (!app.backend.deleteModel(model.id)) return@launch say(msg(R.string.said_delete_busy))
            importer.forget(model.id)
            importer.acknowledge()
            edit { if (it.modelId == model.id) it.copy(modelId = null) else it } // 남은 판이 있으면 그것을 쓴다
            say(msg(R.string.said_model_deleted, model.label))
            refreshCapabilities()
        }
    }

    fun refreshCapabilities() {
        viewModelScope.launch {
            _caps.value = try {
                val caps = app.backend.capabilities()
                edit { it.fitTo(caps) }
                CapsState.Ready(caps)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("AnimaUi", "capabilities 실패", e)
                CapsState.Error(e.said())
            }
        }
    }

    /** 저장해 둔 입력이 지금 백엔드가 되는 범위를 벗어나면 맞춘다. */
    private fun Draft.fitTo(caps: Capabilities) = copy(
        size = size.takeIf { it in caps.sizes } ?: caps.sizes.firstOrNull(),
        planId = planId.takeIf { id -> caps.plans.any { it.id == id } } ?: caps.plans.firstOrNull()?.id,
        modelId = modelId.takeIf { id -> caps.choices.any { it.id == id } },
        references = references.map { r ->
            if (caps.refModes.isEmpty() || caps.refModes.any { it.id == r.mode }) r else r.copy(mode = caps.refModes.first().id)
        },
    )

    private fun edit(change: (Draft) -> Draft) {
        val next = change(_draft.value)
        if (next == _draft.value) return
        cancelFilling() // 받는 동안 고치면 고친 것과 다른 그림이 나온다
        _draft.value = next
        app.drafts.save(next)
    }

    fun setPrompt(text: String) = edit { it.copy(prompt = text) }
    fun setNegativePrompt(text: String) = edit { it.copy(negativePrompt = text) }
    fun setPlan(id: String) = edit { it.copy(planId = id) }
    fun setSize(size: Size) = edit { it.copy(size = size) }
    fun setModel(id: String) = edit { it.copy(modelId = id) }
    fun setRefMode(slot: Int, id: String) = edit { d ->
        d.copy(references = d.references.mapIndexed { i, r -> if (i == slot) r.copy(mode = id) else r })
    }
    fun setTwoCharacters(on: Boolean) = edit { it.copy(twoCharacters = on) }
    fun setSeedFixed(fixed: Boolean) = edit {
        it.copy(seedFixed = fixed, seedText = if (fixed && it.seedText.isEmpty()) randomSeed().toString() else it.seedText)
    }
    fun setCount(count: Int) = edit { it.copy(count = count) }
    fun setSeedText(text: String) = edit { it.copy(seedText = text.filter(Char::isDigit).take(SEED_DIGITS)) }
    fun fixSeed(seed: Long) {
        edit { it.copy(seedFixed = true, seedText = seed.toString()) }
        say(msg(R.string.said_seed_fixed, seed))
    }

    /** [slot]번째(0부터) 그림을 바꾼다(따라 할 것은 그대로). 빈칸이면 맨 뒤에 넣는다. */
    fun setReference(slot: Int, source: Uri) {
        viewModelScope.launch {
            try {
                val copy = app.references.import(source)
                val caps = readyCaps()
                edit { d ->
                    val mode = d.references.getOrNull(slot)?.mode ?: newMode(d, caps ?: return@edit d)
                    d.copy(references = d.references.take(slot) + Reference(copy, mode) + d.references.drop(slot + 1))
                }
                dropOldReferences()
            } catch (e: IOException) {
                Log.w("AnimaUi", "참조 그림 읽기 실패", e)
                say(msg(R.string.said_bad_image))
            }
        }
    }

    fun clearReference(slot: Int) {
        edit { d -> d.copy(references = d.references.filterIndexed { i, _ -> i != slot }) }
        viewModelScope.launch { dropOldReferences() }
    }

    private suspend fun dropOldReferences() {
        if (controller.active) return
        val waiting = queue.value.batches.flatMap { it.jobs }.flatMap { it.request.references }
        app.references.deleteExcept((_draft.value.references + waiting).map { it.image })
    }

    fun addLora(file: Uri) {
        if (_draft.value.loras.any { it.file == file }) return say(msg(R.string.lora_duplicate))
        viewModelScope.launch {
            try {
                // 앱을 다시 켜도 읽을 수 있게 권한을 붙잡아 둔다.
                app.contentResolver.takePersistableUriPermission(file, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: SecurityException) {
                Log.w("AnimaUi", "LoRA 파일 권한을 유지할 수 없음", e)
            }
            val info = try {
                app.backend.inspectLora(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AnimaUi", "LoRA 확인 실패", e)
                return@launch say(msg(R.string.lora_unreadable))
            }
            val item = LoraItem(file, info.name, info.rank, info.supported, info.reason?.name)
            edit { it.copy(loras = it.loras + item) }
            if (info.supported) setLoraEnabled(file, true)
        }
    }

    /** 0.3까지는 adaln 층이 든 LoRA를 거절했다. 그렇게 적힌 것이 목록에 남아 있으면 다시 확인한다 */
    private suspend fun recheckLoras() {
        for (old in _draft.value.loras.filter { !it.supported && it.reason.orEmpty().contains("adaln", ignoreCase = true) }) {
            val info = try {
                app.backend.inspectLora(old.file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AnimaUi", "LoRA 확인 실패", e)
                continue
            }
            edit { d -> d.copy(loras = d.loras.map { if (it.file == old.file) it.copy(rank = info.rank, supported = info.supported, reason = info.reason?.name) else it }) }
        }
    }

    /** 랭크 상한을 넘기면 켜지 않는다. 이유는 화면이 그 LoRA 아래에 적는다. */
    fun setLoraEnabled(file: Uri, enabled: Boolean) {
        val item = _draft.value.loras.find { it.file == file } ?: return
        val limit = rankLimit(_draft.value, readyCaps() ?: return)
        if (enabled && _draft.value.enabledRank + item.rank > limit) return
        editLora(file) { it.copy(enabled = enabled) }
    }

    fun setLoraStrength(file: Uri, strength: Float) = editLora(file) { it.copy(strength = strength) }
    fun removeLora(file: Uri) = edit { d -> d.copy(loras = d.loras.filterNot { it.file == file }) }

    private fun editLora(file: Uri, change: (LoraItem) -> LoraItem) =
        edit { d -> d.copy(loras = d.loras.map { if (it.file == file) change(it) else it }) }

    /** 지금 입력으로 [Draft.count]장을 만든다. 그리는 중이면 대기열에 넣는다. */
    fun generate() {
        val caps = readyCaps() ?: return
        val d = _draft.value
        if (blockedReason(d, caps) != null) return
        if (fillJob?.isActive == true) return
        // 고정한 시드를 그대로 쓰면 똑같은 그림만 나오므로 장마다 1씩 늘린다
        val seeds = List(d.count) { i -> if (d.seedFixed) (d.seedText.toLong() + i) % (MAX_SEED + 1) else randomSeed() }
        val templates = listOf(Template(d.prompt), Template(d.negativePrompt))
        val names = templates.flatMap { it.refs }.mapNotNull { it.name?.lowercase() }
        edit { it.copy(wildcards = it.wildcards.filterKeys { name -> name.lowercase() in names }) }
        _filling.value = null
        if (templates.all { it.refs.isEmpty() }) {
            return start(d, caps, seeds, seeds.map { Filled(templates[0].expand(it), templates[1].expand(it)) })
        }
        _filling.value = Filling()
        fillJob = viewModelScope.launch {
            try {
                val filled = app.wildcards.fill(d.prompt, d.negativePrompt, seeds, d.wildcards)
                // 앱이 뒤에 있으면 시스템이 그리기를 막거나 앱을 종료한다
                if (!app.inForeground && !controller.active) throw WildcardException(msg(R.string.said_left_app))
                _filling.value = null
                start(d, caps, seeds, filled)
            } catch (e: WildcardException) {
                _filling.value = Filling(e.text)
            }
        }
    }

    fun cancelFilling() {
        fillJob?.cancel()
        _filling.value = null
    }

    private fun rememberWildcard(picked: WildcardName) =
        edit { d -> d.copy(wildcards = d.wildcards.filterKeys { !it.equals(picked.name, ignoreCase = true) } + (picked.name to picked.id)) }

    private fun start(d: Draft, caps: Capabilities, seeds: List<Long>, filled: List<Filled>) {
        val jobs = seeds.zip(filled).filter { (_, text) -> text.prompt.isNotBlank() }.map { (seed, text) -> jobOf(d, caps, seed, text) }
        if (jobs.isEmpty()) {
            _filling.value = Filling(msg(R.string.said_empty_prompt))
            return
        }
        importer.acknowledge()
        suggestions.release() // 그리는 동안에는 메모리가 빠듯하다
        val dropped = seeds.size - jobs.size
        val notes = listOfNotNull(
            if (controller.active) counted(R.plurals.queue_added, jobs.size) else null,
            if (dropped > 0) counted(R.plurals.queue_dropped, dropped) else null,
        )
        if (notes.isNotEmpty()) say(notes.join(". "))
        setAdding(false)
        controller.start(jobs)
    }

    private fun jobOf(d: Draft, caps: Capabilities, seed: Long, text: Filled): GenJob {
        val source = PromptSource(d.prompt.trim(), d.negativePrompt.trim(), text.ids)
        val changed = source.prompt != text.prompt || source.negativePrompt != text.negativePrompt
        val job = jobOf(d.copy(prompt = text.prompt, negativePrompt = text.negativePrompt), caps, seed)
        return job.copy(source = source.takeIf { changed }, seconds = app.backend.estimateSeconds(job.request))
    }

    fun setAdding(on: Boolean) {
        if (_adding.value == on) return
        _adding.value = on
        if (!on) suggestions.release()
    }

    /** 지금 입력으로 만들면 걸릴 시간. 0이면 모른다. 크기와 속도가 정해져 있을 때만 부른다. */
    fun estimateSeconds(d: Draft, caps: Capabilities) = app.backend.estimateSeconds(jobOf(d, caps, seed = 0).request)

    private fun jobOf(d: Draft, caps: Capabilities, seed: Long): GenJob {
        val plan = caps.plans.first { it.id == d.planId }
        val model = caps.chosen(d)
        val loras = if (caps.loraRankLimit > 0) d.loras.filter { it.enabled } else emptyList()
        val request = GenRequest(
            prompt = d.prompt.trim(),
            seed = seed,
            size = d.size!!,
            planId = plan.id,
            references = if (caps.refModes.isEmpty()) emptyList() else d.references.take(caps.maxReferences),
            loras = loras.map { LoraUse(it.file, it.strength) },
            negativePrompt = d.negativePrompt.trim(),
            twoCharacters = usesTwo(d, caps),
            modelId = model.id,
        )
        return GenJob(request, plan, modesOf(d, caps), loras.map { UsedLora(it.name, it.strength) }, seconds = 0, model.label.get(app.resources), planLabel = plan.label.get(app.resources))
    }

    fun cancel() = controller.cancel()
    fun skip() = controller.skip()
    fun removeBatch(id: Int) = controller.remove(id)
    fun resumeQueue() {
        importer.acknowledge()
        suggestions.release()
        controller.resume()
    }
    fun clearQueue() {
        controller.clearWaiting()
        viewModelScope.launch { dropOldReferences() }
    }

    /** 다른 창을 열어도 되면 true. 그리는 중에 다른 창이 앱을 가리면 시스템이 앱을 종료할 수 있다. */
    fun mayPick(): Boolean {
        if (controller.active) say(msg(R.string.said_busy_pick))
        return !controller.active
    }
    fun warnLeaving() = say(msg(R.string.said_leaving))
    fun dismissError() = controller.acknowledge()

    fun saveToGallery(entry: HistoryEntry) = saveToGallery(listOf(entry))

    /** 하나가 안 돼도 나머지는 저장한다. 갤러리에서도 최근 것이 앞에 오게 오래된 것부터 넣는다. */
    fun saveToGallery(entries: List<HistoryEntry>) {
        viewModelScope.launch {
            var saved = 0
            for (entry in entries.sortedBy { it.createdAt }) {
                try {
                    app.exporter.saveToGallery(entry)
                    saved++
                } catch (e: IOException) {
                    Log.e("AnimaUi", "갤러리 저장 실패", e)
                }
            }
            say(
                when {
                    saved == 0 -> msg(R.string.said_save_failed)
                    saved < entries.size -> msg(R.string.said_saved_some, entries.size, saved)
                    saved == 1 -> msg(R.string.said_saved, ImageExporter.ALBUM)
                    else -> counted(R.plurals.said_saved_many, saved, ImageExporter.ALBUM)
                },
            )
        }
    }

    /** 그리는 중에는 null. 공유 창이 앱을 가리면 시스템이 앱을 종료할 수 있다. */
    fun shareIntent(entry: HistoryEntry): Intent? {
        if (!controller.active) return app.exporter.shareIntent(entry)
        say(msg(R.string.said_busy_share))
        return null
    }

    /** 출처를 브라우저로 연다. 공유와 같은 이유로 그리는 중에는 null */
    fun linkIntent(url: String): Intent? {
        if (!controller.active) return Intent(Intent.ACTION_VIEW, Uri.parse(url))
        say(msg(R.string.said_busy_link))
        return null
    }

    /** 이 앱의 언어를 고르는 시스템 화면. 고르면 화면이 새로 만들어지므로 역시 그리는 중에는 null */
    fun languageIntent(): Intent? {
        if (!controller.active) return Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", app.packageName, null))
        say(msg(R.string.said_busy_language))
        return null
    }
    fun linkFailed(url: String) = say(msg(R.string.said_no_browser, url))
    val licenses get() = app.licenses

    fun imageFile(entry: HistoryEntry) = app.history.imageFile(entry.id)
    fun thumbFile(entry: HistoryEntry) = app.history.thumbFile(entry.id)

    fun delete(entries: List<HistoryEntry>) {
        viewModelScope.launch {
            entries.forEach { app.history.delete(it.id) }
            say(if (entries.size == 1) msg(R.string.said_deleted) else counted(R.plurals.said_deleted_many, entries.size))
        }
    }

    /** 같은 그림이 나오게 그림에 쓴 글을 불러온다. [original]이면 펼치기 전의 글을 불러와 새 조합을 뽑는다. */
    fun reuse(entry: HistoryEntry, original: Boolean = false) {
        val source = entry.info.source.takeIf { original }
        val caps = readyCaps()
        val size = Size(entry.width, entry.height).takeIf { it in caps?.sizes.orEmpty() }
        val model = caps?.choices?.find { it.id == entry.info.modelId }
        edit { d ->
            val plans = caps?.plans.orEmpty()
            d.copy(
                prompt = source?.prompt ?: escape(entry.info.prompt), // 그림에 쓴 글은 다시 펼쳐지지 않게 한다
                negativePrompt = source?.negativePrompt ?: escape(entry.info.negativePrompt), // 안 쓴 결과면 지금 칸을 비운다
                wildcards = source?.wildcards.orEmpty(),
                seedFixed = source == null,
                count = if (source == null) 1 else d.count,
                seedText = entry.info.seed.toString(),
                planId = entry.info.planId.takeIf { id -> plans.any { it.id == id } } ?: d.planId,
                size = size ?: d.size,
                modelId = model?.id ?: d.modelId, // 아직 없는 판이어도 고른다. 다른 판으로 그리면 다른 그림이 나온다
            )
        }
        val again = listOfNotNull(msg(R.string.reference_images).takeIf { entry.info.refModes.isNotEmpty() }, Msg.Raw("LoRA").takeIf { entry.info.loras.isNotEmpty() })
        val lost = listOfNotNull(msg(R.string.size).takeIf { size == null }, msg(R.string.model).takeIf { model == null })
        say(
            sentences(
                msg(if (source == null) R.string.said_reused else R.string.said_reused_written),
                if (lost.isEmpty()) null else msg(R.string.said_reused_lost, lost.join(", ")),
                if (model?.ready == false) msg(R.string.said_reused_model, model.label) else null,
                if (again.isEmpty()) null else msg(R.string.said_reused_again, again.join(", ")),
            ),
        )
    }

    fun setScenario(scenario: FakeScenario) {
        fake?.scenario = scenario
        _scenario.value = scenario
        controller.acknowledge()
        importer.acknowledge()
        refreshCapabilities()
    }

    private fun readyCaps() = (_caps.value as? CapsState.Ready)?.caps
    private fun say(text: Msg) {
        _messages.trySend(text)
    }

    companion object {
        private const val SEED_DIGITS = 18 // Long 범위 안
        private fun randomSeed() = Random.nextLong(MAX_SEED + 1)

        /** 넣은 그림마다의 모드(칸 순서) */
        fun modesOf(d: Draft, caps: Capabilities): List<RefMode> =
            d.references.take(caps.maxReferences).mapNotNull { r -> caps.refModes.find { it.id == r.mode } }

        /** '두 캐릭터'가 실제로 쓰이는가. 캐릭터를 따라 하는 그림이 없으면 켜 두어도 뜻이 없다. */
        fun usesTwo(d: Draft, caps: Capabilities) =
            d.twoCharacters && caps.twoCharacters != null && modesOf(d, caps).any { it.character }

        /** '두 캐릭터'를 켰는데 캐릭터 그림이 너무 많을 때의 안내. 괜찮으면 null */
        fun tooManyCharacters(d: Draft, caps: Capabilities): Msg? {
            val max = caps.twoCharacters?.maxImages ?: return null
            if (!usesTwo(d, caps) || modesOf(d, caps).count { it.character } <= max) return null
            val other = caps.refModes.find { !it.character }
            return sentences(
                msg(R.string.two_limit, max),
                if (other != null) msg(R.string.two_limit_follow, other.label) else msg(R.string.two_limit_remove),
            )
        }

        /** 새로 넣는 그림의 모드. 두 캐릭터의 자리가 다 찼으면 바로 막히지 않게 캐릭터가 아닌 것으로 한다. */
        private fun newMode(d: Draft, caps: Capabilities): String {
            val full = usesTwo(d, caps) && modesOf(d, caps).count { it.character } >= caps.twoCharacters!!.maxImages
            return (caps.refModes.find { !it.character }.takeIf { full } ?: caps.refModes.first()).id
        }

        /** 지금 넣은 참조 그림들과 함께 쓸 때, 켠 LoRA들의 랭크 합 상한 */
        fun rankLimit(d: Draft, caps: Capabilities): Int {
            val modes = modesOf(d, caps)
            if (modes.isEmpty()) return caps.loraRankLimit
            val limit = modes.minOf { it.loraRankLimit }
            return if (usesTwo(d, caps)) minOf(limit, caps.twoCharacters!!.loraRankLimit) else limit
        }

        /** 생성할 수 없는 이유. 없으면 null */
        fun blockedReason(d: Draft, caps: Capabilities): Msg? = when {
            !caps.deviceSupported -> msg(R.string.blocked_device)
            !caps.modelReady -> msg(R.string.blocked_model)
            !caps.chosen(d).ready -> msg(R.string.blocked_chosen_model, caps.chosen(d).label)
            d.size == null || caps.plans.none { it.id == d.planId } -> msg(R.string.blocked_size)
            stripCommentLines(d.prompt).isBlank() -> msg(R.string.blocked_prompt)
            Template.problem(d.prompt) != null -> msg(R.string.blocked_prompt_syntax, Template.problem(d.prompt)!!)
            Template.problem(d.negativePrompt) != null -> msg(R.string.blocked_negative_syntax, Template.problem(d.negativePrompt)!!)
            d.seedFixed && d.seedText.isEmpty() -> msg(R.string.blocked_seed)
            d.seedFixed && d.seedText.toLong() > MAX_SEED -> msg(R.string.blocked_seed_max, MAX_SEED)
            tooManyCharacters(d, caps) != null -> tooManyCharacters(d, caps)
            caps.loraRankLimit > 0 && d.enabledRank > rankLimit(d, caps) ->
                sentences(
                    msg(R.string.blocked_rank),
                    when {
                        d.enabledRank <= rankLimit(d.copy(twoCharacters = false), caps) -> msg(R.string.blocked_rank_two)
                        d.enabledRank <= caps.loraRankLimit -> msg(R.string.blocked_rank_references)
                        else -> msg(R.string.blocked_rank_loras)
                    },
                )
            else -> null
        }
    }
}
