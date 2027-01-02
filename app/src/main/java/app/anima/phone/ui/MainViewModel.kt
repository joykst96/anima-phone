package app.anima.phone.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.anima.phone.backend.OpenPose
import app.anima.phone.backend.POSE_FILE
import app.anima.phone.backend.PoseAssets
import app.anima.phone.backend.PoseLift
import app.anima.phone.backend.PoseLiftException
import app.anima.phone.backend.isPose
import java.io.File
import org.json.JSONObject
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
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
import app.anima.phone.backend.ControlUse
import app.anima.phone.backend.Placement
import app.anima.phone.backend.ErrorCode
import app.anima.phone.backend.FakeBackend
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.InpaintUse
import app.anima.phone.backend.Inpainting
import app.anima.phone.backend.LoraUse
import app.anima.phone.backend.MAX_SEED
import app.anima.phone.backend.ModelChoice
import app.anima.phone.backend.RefMode
import app.anima.phone.backend.Reference
import app.anima.phone.backend.cropTo
import app.anima.phone.backend.readPicture
import app.anima.phone.counted
import app.anima.phone.data.ControlItem
import app.anima.phone.data.Draft
import app.anima.phone.data.HistoryEntry
import app.anima.phone.data.ImageExporter
import app.anima.phone.data.InpaintItem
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    /** 포즈 편집 화면이 열려 있으면 그 상태 */
    private val _posing = MutableStateFlow<PoseEditor?>(null)
    val posing = _posing.asStateFlow()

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
                else _editor.value?.objects?.stop() // 그림을 만들 메모리를 비운다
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
        control = control?.let { c -> if (caps.controlKinds.isEmpty() || caps.controlKinds.any { it.id == c.kind }) c else c.copy(kind = caps.controlKinds.first().id) },
        inpaint = inpaint?.takeIf { !caps.inpaint || it.size in caps.sizes },
    )

    private fun edit(change: (Draft) -> Draft) {
        val next = change(_draft.value)
        if (next == _draft.value) return
        cancelFilling() // 받는 동안 고치면 고친 것과 다른 그림이 나온다
        _draft.value = next
        app.drafts.save(next)
        next.size?.let { _posing.value?.resize(it) } // 열어 둔 포즈 편집기도 만들 크기를 따른다
    }

    fun setPrompt(text: String) = edit { it.copy(prompt = text) }
    fun setNegativePrompt(text: String) = edit { it.copy(negativePrompt = text) }
    /** 이 크기의 그림에 SPEED를 켜고 끌 수 있는가 */
    fun usesSpeed(size: Size) = readyCaps()?.groupOf(size)?.fixedPlan != true
    fun setSparse(on: Boolean) = edit { it.copy(sparse = on) }
    fun setPlan(id: String) = edit { it.copy(planId = id) }
    fun setSize(size: Size) = edit { if (it.inpaint != null && readyCaps()?.inpaint == true) it else it.copy(size = size) } // 고치는 그림의 크기를 따른다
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
        val waiting = queue.value.batches.flatMap { it.jobs }.map { it.request }
        val d = _draft.value
        app.references.deleteExcept(
            (d.references + waiting.flatMap { it.references }).map { it.image } + listOfNotNull(d.control?.image) + d.inpaint?.files.orEmpty() +
                waiting.flatMap { r -> listOfNotNull(r.control?.image, r.inpaint?.image, r.inpaint?.region, r.inpaint?.pen) },
        )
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

    // ───── 구도 제어 ─────

    /** 구도 제어 그림의 크기를 정하는 창이 열려 있는가. 그림을 불러오면 바로 연다 */
    var resizing by mutableStateOf(false)

    fun setControl(source: Uri) {
        viewModelScope.launch {
            try {
                val copy = app.references.import(source)
                val kinds = readyCaps()?.controlKinds.orEmpty()
                edit { d -> d.copy(control = d.control?.copy(image = copy, enabled = true, place = Placement()) ?: ControlItem(copy, kinds.firstOrNull()?.id ?: return@edit d)) }
                resizing = true
                dropOldReferences()
            } catch (e: IOException) {
                Log.w("AnimaUi", "구도 그림 읽기 실패", e)
                say(msg(R.string.said_bad_image))
            }
        }
    }
    fun clearControl() {
        edit { it.copy(control = null) }
        viewModelScope.launch { dropOldReferences() }
    }
    fun setControlKind(id: String) = edit { it.copy(control = it.control?.copy(kind = id)) }
    fun setControlStrength(strength: Float) = edit { it.copy(control = it.control?.copy(strength = strength)) }
    fun setControlEnabled(on: Boolean) = edit { it.copy(control = it.control?.copy(enabled = on)) }

    fun setControlPlace(place: Placement) = edit { it.copy(control = it.control?.copy(place = place)) }

    /** 모델이 실제로 보고 그릴 그림. 미리 보일 수 없으면 null */
    suspend fun controlMap(image: Uri, kind: String, size: Size, place: Placement) = try {
        app.backend.controlMap(image, kind, size, place)
    } catch (e: IOException) {
        Log.w("AnimaUi", "구도 그림 미리 보기 실패", e)
        null
    }

    // ───── 포즈 편집 ─────

    /** 고치던 포즈를 버릴지 묻는 중 */
    var leavingPose by mutableStateOf(false)
        private set
    /** 고치다 앱이 종료되면 여기서 이어 간다 */
    private val poseBackup = File(app.filesDir, "pose_editing.json")

    /** 구도 제어에 쓰고 있는 포즈를 열고, 없으면 서 있는 몸에서 시작한다. */
    fun openPose() {
        if (_posing.value != null) return
        if (controller.active) return say(msg(R.string.said_busy_pose))
        val d = _draft.value
        val size = d.size ?: return
        viewModelScope.launch {
            _posing.value = withContext(Dispatchers.Default) {
                val saved = listOfNotNull(poseBackup, d.control?.image?.takeIf { it.isPose }?.path?.let(::File)).filter { it.exists() }.firstNotNullOfOrNull { file ->
                    try {
                        PoseEditor(size, PoseAssets.rigs(app), JSONObject(file.readText()))
                    } catch (e: Exception) { // 쓰다 만 파일이어도 새로 시작할 수는 있어야 한다
                        Log.w("AnimaUi", "포즈 읽기 실패", e)
                        null
                    }
                }
                saved ?: PoseEditor(size, PoseAssets.rigs(app), null)
            }
        }
    }
    fun leavePose() {
        val e = _posing.value ?: return
        if (e.changed) leavingPose = true else closePose()
    }
    fun answerLeavePose(yes: Boolean) {
        leavingPose = false
        if (yes) closePose()
    }
    private fun closePose() {
        _posing.value = null
        poseBackup.delete()
    }
    fun usePose() {
        viewModelScope.launch { applyPose() }
    }

    /** 고치던 포즈를 구도 제어에 넣고 화면을 닫는다. 쓸 수 없는 포즈면 까닭을 알리고 false */
    private suspend fun applyPose(): Boolean {
        val e = _posing.value ?: return true
        if (e.busy) return false
        // 2D 관절을 고치고 바로 누르면 그 관절을 쓴다. 고친 것이 없으면 3D 자세 그대로
        if (e.onFlat && e.flatChanged && !lift(e)) return false
        if (e.body.people.isEmpty()) {
            say(msg(R.string.said_pose_empty))
            return false
        }
        try {
            val file = app.references.save(e.toJson().toString(), POSE_FILE)
            edit { d -> d.copy(control = (d.control ?: ControlItem(file, "pose")).copy(image = file, kind = "pose", enabled = true)) }
        } catch (error: IOException) {
            Log.e("AnimaUi", "포즈 저장 실패", error)
            say(msg(R.string.said_save_failed))
            return false
        }
        closePose()
        dropOldReferences()
        return true
    }
    fun liftPose() {
        val e = _posing.value ?: return
        if (!e.busy) viewModelScope.launch { lift(e) }
    }

    /** 2D 관절의 깊이를 어림해 3D 몸으로 세운다 */
    private suspend fun lift(e: PoseEditor): Boolean {
        val from = e.flat.people
        e.busy = true
        try {
            val scene = withContext(Dispatchers.Default) { PoseLift.scene(e.flat.keypoints(), e.flat.width, e.flat.height, e.rigs, e.flat.body) }
            e.lifted(scene, from)
            return true
        } catch (error: PoseLiftException) {
            say(msg(R.string.said_pose_unreadable))
            return false
        } finally {
            e.busy = false
        }
    }

    /** OpenPose(DWPose) 그림에서 관절을 읽는다. */
    fun openOpenPose(source: Uri) = readForPose(source) { e, picture ->
        val (w, h) = picture.width to picture.height
        val people = withContext(Dispatchers.Default) { OpenPose.decode(IntArray(w * h).also { picture.getPixels(it, 0, w, 0, 0, w, h) }, w, h) }
        if (people.isEmpty()) say(msg(R.string.said_no_openpose)) else e.flat.load(people, w, h)
    }
    fun setUnder(source: Uri) = readForPose(source) { e, picture -> e.under = picture }

    private fun readForPose(source: Uri, use: suspend (PoseEditor, Bitmap) -> Unit) {
        val e = _posing.value ?: return
        viewModelScope.launch {
            try {
                use(e, withContext(Dispatchers.IO) { readPicture(app, source, maxSide = 2048) })
            } catch (error: IOException) {
                Log.w("AnimaUi", "포즈 그림 읽기 실패", error)
                say(msg(R.string.said_bad_image))
            }
        }
    }

    // ───── 인페인트 ─────

    /** 칠하는 화면이 열려 있으면 그 상태 */
    private val _editor = MutableStateFlow<InpaintEditor?>(null)
    val editor = _editor.asStateFlow()
    private val saving = Mutex()

    private fun show(next: InpaintEditor?, item: InpaintItem? = null) {
        _editor.value?.objects?.stop()
        if (next != null) _posing.value = null
        if (next != null && item?.sketch == false && readyCaps()?.objects == true) {
            next.objects = ObjectPicker(viewModelScope, app.backend, next, item.image.lastPathSegment.orEmpty()) { !controller.active }
        }
        _editor.value = next
    }

    /** 칠한 것을 버리게 되는 일. 물어보고 나서 한다 */
    sealed interface InpaintStart {
        data class Result(val entry: HistoryEntry) : InpaintStart
        data class Picture(val file: Uri) : InpaintStart
        data object Sketch : InpaintStart
        data object Leave : InpaintStart
    }
    private val _discarding = MutableStateFlow<InpaintStart?>(null)
    val discarding = _discarding.asStateFlow()

    /** 시작했으면(또는 물어보는 중이면) true. */
    fun inpaint(start: InpaintStart): Boolean {
        if (start != InpaintStart.Leave && !mayPaint()) return false
        if (_draft.value.inpaint?.painted == true) _discarding.value = start else begin(start)
        return true
    }
    fun answerDiscard(yes: Boolean) {
        val start = _discarding.value ?: return
        _discarding.value = null
        if (yes) begin(start)
    }

    /** 그리는 동안에는 그림 자리에 진행 상황이 보이고 메모리도 빠듯하다. */
    private fun mayPaint(): Boolean {
        if (controller.active) say(msg(R.string.said_busy_paint))
        return !controller.active
    }

    private fun begin(start: InpaintStart) {
        if (start == InpaintStart.Leave) {
            show(null)
            edit { it.copy(inpaint = null) }
            viewModelScope.launch { dropOldReferences() }
            return
        }
        val caps = readyCaps() ?: return
        viewModelScope.launch {
            try {
                val now = _draft.value.size
                var resized: Pair<Size, Size>? = null
                val base = withContext(Dispatchers.Default) {
                    val picture = when (start) {
                        is InpaintStart.Result -> readPicture(app, Uri.fromFile(imageFile(start.entry)))
                        is InpaintStart.Picture -> readPicture(app, start.file)
                        else -> (now ?: caps.sizes.first()).let { Bitmap.createBitmap(it.width, it.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) } }
                    }
                    val old = Size(picture.width, picture.height)
                    val size = old.takeIf { it in caps.sizes } ?: caps.nearest(picture.width, picture.height, now)
                    if (size != old) resized = old to size
                    picture.cropTo(size)
                }
                val sketch = start == InpaintStart.Sketch
                val item = InpaintItem(app.references.save(base), Size(base.width, base.height), sketch)
                edit { it.copy(inpaint = item, size = item.size) }
                show(InpaintEditor(base, null, null, sketch), item)
                resized?.let { (from, to) -> say(msg(R.string.said_picture_resized, from.width, from.height, to.width, to.height)) }
                dropOldReferences()
            } catch (e: IOException) {
                Log.w("AnimaUi", "고칠 그림 읽기 실패", e)
                say(msg(R.string.said_bad_image))
            }
        }
    }

    /** 칠하던 그림을 다시 연다. */
    fun openEditor() {
        val item = _draft.value.inpaint ?: return
        if (_editor.value != null || !mayPaint()) return
        viewModelScope.launch {
            try {
                val editor = withContext(Dispatchers.IO) {
                    InpaintEditor(readPicture(app, item.image), Inpainting.layer(item.region), Inpainting.layer(item.pen), item.sketch)
                }
                show(editor, item)
            } catch (e: IOException) {
                Log.w("AnimaUi", "칠하던 그림 읽기 실패", e)
                say(msg(R.string.said_bad_image))
            }
        }
    }

    /** 칠한 것이 있는지를 바로 입력값에 옮겨, 생성 단추와 디노이즈 기본값이 따라오게 한다. */
    fun painted(editor: InpaintEditor) {
        if (_editor.value === editor) edit { it.copy(inpaint = it.inpaint?.copy(hasRegion = editor.hasRegion, hasPen = editor.hasPen)) }
    }

    fun closeEditor() {
        viewModelScope.launch { if (savePainted()) show(null) }
    }

    /** 앱이 뒤로 가면 언제 종료될지 모른다. */
    fun keepPainted() {
        viewModelScope.launch { savePainted() }
        val pose = _posing.value?.takeIf { it.changed }?.toJson()?.toString() ?: return
        viewModelScope.launch(Dispatchers.IO) { poseBackup.writeText(pose) }
    }

    private suspend fun savePainted(): Boolean = saving.withLock {
        val e = _editor.value ?: return true
        e.end()
        val edits = e.edits
        if (e.savedEdits == edits) return true
        try {
            // 적는 동안에도 칠할 수 있으니 지금 모습을 떠 둔다
            val region = if (e.hasRegion) e.region.copy(Bitmap.Config.ARGB_8888, false) else null // ALPHA_8은 png로 적을 수 없다
            val pen = if (e.hasPen) e.pen.copy(Bitmap.Config.ARGB_8888, false) else null
            val files = region?.let { app.references.save(it) } to pen?.let { app.references.save(it) }
            if (_editor.value !== e) return true
            edit { it.copy(inpaint = it.inpaint?.copy(region = files.first, pen = files.second, hasRegion = e.hasRegion, hasPen = e.hasPen)) }
            e.savedEdits = edits
            dropOldReferences()
            true
        } catch (error: IOException) {
            Log.e("AnimaUi", "칠한 것 저장 실패", error)
            say(msg(R.string.said_save_failed))
            false
        }
    }

    fun setDenoise(value: Float) = edit { it.copy(inpaint = it.inpaint?.copy(denoise = value)) }
    fun setGrow(value: Int) = edit { it.copy(inpaint = it.inpaint?.copy(grow = value)) }
    fun beforeFile(entry: HistoryEntry) = app.history.beforeFile(entry.id).takeIf { entry.info.inpaint?.sketch == false }

    /** 지금 입력으로 [Draft.count]장을 만든다. 그리는 중이면 대기열에 넣는다. */
    fun generate() {
        val caps = readyCaps() ?: return
        if (fillJob?.isActive == true) return
        edit { it.copy(prompt = tidyCommas(it.prompt), negativePrompt = tidyCommas(it.negativePrompt)) }
        val d = _draft.value
        if (blockedReason(d, caps) != null) return
        if (_editor.value != null) {
            viewModelScope.launch {
                if (!savePainted()) return@launch
                show(null)
                generate()
            }
            return
        }
        if (_posing.value != null) {
            viewModelScope.launch { if (applyPose()) generate() }
            return
        }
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
        val plan = caps.plansFor(d).let { plans -> plans.find { it.id == d.planId } ?: plans.first() }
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
            sparse = d.sparse && caps.sparses(d),
            control = d.control?.takeIf { caps.controls(d) }?.let { ControlUse(it.image, it.kind, it.strength, it.place) },
            inpaint = d.inpaint?.takeIf { caps.inpaints(d) }?.let {
                InpaintUse(it.image, it.region.takeIf { _ -> it.hasRegion && !it.sketch }, it.pen.takeIf { _ -> it.hasPen }, if (it.sketch) 0 else it.grow, it.strength, it.sketch)
            },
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
        show(null)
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
                sparse = entry.info.sparse,
                size = size ?: d.size,
                control = d.control?.copy(enabled = false), // 다른 구도를 따라 그리면 다른 그림이 나온다
                inpaint = null,
                modelId = model?.id ?: d.modelId, // 아직 없는 판이어도 고른다. 다른 판으로 그리면 다른 그림이 나온다
            )
        }
        val again = listOfNotNull(
            msg(R.string.reference_images).takeIf { entry.info.refModes.isNotEmpty() }, Msg.Raw("LoRA").takeIf { entry.info.loras.isNotEmpty() },
            msg(R.string.control).takeIf { entry.info.control != null }, entry.info.inpaint?.let { msg(if (it.sketch) R.string.sketch else R.string.inpaint) },
        )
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
            caps.inpaints(d) && !d.inpaint!!.painted -> msg(if (d.inpaint.sketch) R.string.blocked_sketch else R.string.blocked_inpaint)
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
