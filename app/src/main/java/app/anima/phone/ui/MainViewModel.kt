package app.anima.phone.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.util.Size
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.anima.phone.AnimaApplication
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
import app.anima.phone.data.Draft
import app.anima.phone.data.HistoryEntry
import app.anima.phone.data.ImageExporter
import app.anima.phone.data.LoraItem
import app.anima.phone.data.UsedLora
import app.anima.phone.gen.Connection
import app.anima.phone.gen.GenJob
import app.anima.phone.gen.GenState
import app.anima.phone.gen.ImportState
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

sealed interface CapsState {
    data object Loading : CapsState
    data class Ready(val caps: Capabilities) : CapsState
    data class Error(val message: String) : CapsState
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AnimaApplication
    private val controller = app.controller
    private val importer = app.importer
    private val fake = app.backend as? FakeBackend

    val isFake get() = fake != null
    val history = app.history.entries
    val generation: StateFlow<GenState> = controller.state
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

    /** 태그 자동완성 */
    val suggestions = TagSuggestions(app.tags, viewModelScope)

    private val _scenario = MutableStateFlow(fake?.scenario ?: FakeScenario.NORMAL)
    val scenario = _scenario.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init {
        refreshCapabilities()
        if (!controller.active) viewModelScope.launch { app.references.deleteExcept(_draft.value.references.map { it.image }) }
        viewModelScope.launch {
            controller.state.collect {
                when (it) {
                    is GenState.Cancelled -> {
                        say("생성을 취소했습니다")
                        controller.acknowledge()
                    }
                    is GenState.Failed -> {
                        if (it.code == ErrorCode.MODEL_MISSING || it.code == ErrorCode.UNSUPPORTED_DEVICE) refreshCapabilities()
                    }
                    else -> Unit
                }
            }
        }
        viewModelScope.launch {
            importer.state.collect {
                when (it) {
                    is ImportState.Cancelled -> {
                        say(
                            if (!it.downloading) "모델 넣기를 멈췄습니다. 다음에 남은 것부터 이어집니다."
                            else "모델 받기를 멈췄습니다. 받은 만큼은 남아 있습니다.",
                        )
                        importer.acknowledge()
                        refreshCapabilities()
                    }
                    is ImportState.Done -> refreshCapabilities()
                    is ImportState.Failed -> {
                        // 받는 동안 다른 판을 골랐으면 그림 자리에는 이 실패가 나오지 않는다.
                        if (readyCaps()?.chosen(_draft.value)?.id != it.modelId) say("${it.title}. ${it.message}")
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
            connection == Connection.NONE -> say("인터넷에 연결돼 있지 않습니다. 연결한 뒤 다시 누르세요.")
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
            if (!app.backend.deleteModel(model.id)) return@launch say("그림을 그리거나 모델을 받는 중에는 지울 수 없습니다")
            importer.forget(model.id)
            importer.acknowledge()
            edit { if (it.modelId == model.id) it.copy(modelId = null) else it } // 남은 판이 있으면 그것을 쓴다
            say("${model.label} 모델을 지웠습니다")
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
                CapsState.Error(e.message ?: e.javaClass.simpleName)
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
    fun setSeedText(text: String) = edit { it.copy(seedText = text.filter(Char::isDigit).take(SEED_DIGITS)) }
    fun fixSeed(seed: Long) {
        edit { it.copy(seedFixed = true, seedText = seed.toString()) }
        say("시드를 $seed(으)로 고정했습니다")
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
                say("이 파일은 그림으로 읽을 수 없습니다. 다른 그림을 고르세요.")
            }
        }
    }

    fun clearReference(slot: Int) {
        edit { d -> d.copy(references = d.references.filterIndexed { i, _ -> i != slot }) }
        viewModelScope.launch { dropOldReferences() }
    }

    private suspend fun dropOldReferences() {
        if (!controller.active) app.references.deleteExcept(_draft.value.references.map { it.image })
    }

    fun addLora(file: Uri) {
        if (_draft.value.loras.any { it.file == file }) return say("이미 목록에 있는 LoRA입니다")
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
                return@launch say("LoRA 파일을 읽지 못했습니다")
            }
            val item = LoraItem(file, info.name, info.rank, info.supported, info.reason)
            edit { it.copy(loras = it.loras + item) }
            if (info.supported) setLoraEnabled(file, true)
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

    fun generate() {
        val caps = readyCaps() ?: return
        val d = _draft.value
        if (blockedReason(d, caps) != null) return
        val job = jobOf(d, caps, if (d.seedFixed) d.seedText.toLong() else randomSeed())
        importer.acknowledge()
        suggestions.release() // 그리는 동안에는 메모리가 빠듯하다
        controller.start(job.copy(seconds = app.backend.estimateSeconds(job.request)))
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
        return GenJob(request, plan, modesOf(d, caps), loras.map { UsedLora(it.name, it.strength) }, seconds = 0, model.label)
    }

    fun cancel() = controller.cancel()
    fun warnLeaving() = say(LEAVE_WARNING)
    fun dismissError() = controller.acknowledge()

    fun saveToGallery(entry: HistoryEntry) {
        viewModelScope.launch {
            try {
                app.exporter.saveToGallery(entry)
                say("갤러리의 ${ImageExporter.ALBUM} 앨범에 저장했습니다")
            } catch (e: IOException) {
                Log.e("AnimaUi", "갤러리 저장 실패", e)
                say("저장하지 못했습니다. 저장 공간을 확인하세요.")
            }
        }
    }

    /** 그리는 중에는 null. 공유 창이 앱을 가리면 시스템이 앱을 종료할 수 있다. */
    fun shareIntent(entry: HistoryEntry): Intent? {
        if (!controller.active) return app.exporter.shareIntent(entry)
        say("그리는 중에는 공유할 수 없습니다. 다 그린 뒤에 공유하세요.")
        return null
    }

    /** 출처를 브라우저로 연다. 공유와 같은 이유로 그리는 중에는 null */
    fun linkIntent(url: String): Intent? {
        if (!controller.active) return Intent(Intent.ACTION_VIEW, Uri.parse(url))
        say("그리는 중에는 링크를 열 수 없습니다. 다 그린 뒤에 여세요.")
        return null
    }
    fun linkFailed(url: String) = say("링크를 열 앱이 없습니다. 주소: $url")
    val licenses get() = app.licenses

    fun imageFile(entry: HistoryEntry) = app.history.imageFile(entry.id)
    fun thumbFile(entry: HistoryEntry) = app.history.thumbFile(entry.id)

    fun delete(entry: HistoryEntry) {
        viewModelScope.launch {
            app.history.delete(entry.id)
            say("삭제했습니다")
        }
    }

    fun reuse(entry: HistoryEntry) {
        val caps = readyCaps()
        val size = Size(entry.width, entry.height).takeIf { it in caps?.sizes.orEmpty() }
        val model = caps?.choices?.find { it.id == entry.info.modelId }
        edit { d ->
            val plans = caps?.plans.orEmpty()
            d.copy(
                prompt = entry.info.prompt,
                negativePrompt = entry.info.negativePrompt, // 안 쓴 결과면 지금 칸을 비운다
                seedFixed = true,
                seedText = entry.info.seed.toString(),
                planId = entry.info.planId.takeIf { id -> plans.any { it.id == id } } ?: d.planId,
                size = size ?: d.size,
                modelId = model?.id ?: d.modelId, // 아직 없는 판이어도 고른다. 다른 판으로 그리면 다른 그림이 나온다
            )
        }
        val again = listOfNotNull("참조 그림".takeIf { entry.info.refModes.isNotEmpty() }, "LoRA".takeIf { entry.info.loras.isNotEmpty() })
        val lost = listOfNotNull("크기".takeIf { size == null }, "모델".takeIf { model == null })
        say(
            "프롬프트와 설정을 불러왔습니다." +
                (if (lost.isEmpty()) "" else " 이제 쓸 수 없는 ${lost.joinToString(", ")}: 지금 값을 그대로 씁니다.") +
                (if (model?.ready == false) " ${model.label} 모델은 받아야 그릴 수 있습니다." else "") +
                if (again.isEmpty()) "" else " 따로 고를 것: ${again.joinToString(", ")}",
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
    private fun say(text: String) {
        _messages.trySend(text)
    }

    companion object {
        const val LEAVE_WARNING = "지금 나가면 그림이 중단될 수 있습니다. 나가려면 한 번 더 누르세요."
        private const val SEED_DIGITS = 18 // Long 범위 안
        private fun randomSeed() = Random.nextLong(MAX_SEED + 1)

        /** 넣은 그림마다의 모드(칸 순서) */
        fun modesOf(d: Draft, caps: Capabilities): List<RefMode> =
            d.references.take(caps.maxReferences).mapNotNull { r -> caps.refModes.find { it.id == r.mode } }

        /** '두 캐릭터'가 실제로 쓰이는가. 캐릭터를 따라 하는 그림이 없으면 켜 두어도 뜻이 없다. */
        fun usesTwo(d: Draft, caps: Capabilities) =
            d.twoCharacters && caps.twoCharacters != null && modesOf(d, caps).any { it.character }

        /** '두 캐릭터'를 켰는데 캐릭터 그림이 너무 많을 때의 안내. 괜찮으면 null */
        fun tooManyCharacters(d: Draft, caps: Capabilities): String? {
            val max = caps.twoCharacters?.maxImages ?: return null
            if (!usesTwo(d, caps) || modesOf(d, caps).count { it.character } <= max) return null
            val other = caps.refModes.find { !it.character }
            return "두 캐릭터를 켜면 캐릭터 그림은 ${max}장까지입니다. " +
                if (other != null) "남는 그림은 ${other.label}만 따라 하게 바꾸세요." else "남는 그림을 지우세요."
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
        fun blockedReason(d: Draft, caps: Capabilities): String? = when {
            !caps.deviceSupported -> "이 기기에서는 생성할 수 없습니다."
            !caps.modelReady -> "모델 파일이 있어야 생성할 수 있습니다."
            !caps.chosen(d).ready -> "${caps.chosen(d).label} 모델을 받거나 다른 모델을 고르세요."
            d.size == null || caps.plans.none { it.id == d.planId } -> "크기나 속도를 고를 수 없습니다."
            d.prompt.isBlank() -> "프롬프트를 입력하세요."
            d.seedFixed && d.seedText.isEmpty() -> "고정할 시드를 입력하세요."
            d.seedFixed && d.seedText.toLong() > MAX_SEED -> "시드는 0부터 ${MAX_SEED}까지 쓸 수 있습니다."
            tooManyCharacters(d, caps) != null -> tooManyCharacters(d, caps)
            caps.loraRankLimit > 0 && d.enabledRank > rankLimit(d, caps) ->
                "켠 LoRA의 랭크 합이 상한을 넘습니다. " + when {
                    d.enabledRank <= rankLimit(d.copy(twoCharacters = false), caps) -> "LoRA나 두 캐릭터를 끄세요."
                    d.enabledRank <= caps.loraRankLimit -> "LoRA를 끄거나 참조 그림을 바꾸세요."
                    else -> "LoRA를 끄세요."
                }
            else -> null
        }
    }
}
