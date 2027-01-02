package app.anima.phone.ui

import app.anima.phone.backend.isPose
import android.Manifest
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.backend.Capabilities
import app.anima.phone.backend.ModelChoice
import app.anima.phone.backend.ErrorCode
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.LoraProblem
import app.anima.phone.backend.Names
import app.anima.phone.backend.Plan
import app.anima.phone.backend.RefMode
import app.anima.phone.backend.Reference
import app.anima.phone.backend.SizeOption
import app.anima.phone.counted
import app.anima.phone.data.UpdateCheck
import app.anima.phone.data.Draft
import app.anima.phone.data.HistoryEntry
import app.anima.phone.data.InpaintItem
import app.anima.phone.data.LoraItem
import app.anima.phone.data.ResultInfo
import app.anima.phone.data.UsedControl
import app.anima.phone.gen.Connection
import app.anima.phone.gen.GenJob
import app.anima.phone.gen.GenQueue
import app.anima.phone.gen.GenState
import app.anima.phone.gen.ImportState
import app.anima.phone.join
import app.anima.phone.msg
import app.anima.phone.sentences
import app.anima.phone.text
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(vm: MainViewModel, onHistory: () -> Unit, onSettings: () -> Unit, onLicenses: () -> Unit, onOpen: (HistoryEntry) -> Unit) {
    val capsState by vm.caps.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val generation by vm.generation.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val caps = (capsState as? CapsState.Ready)?.caps
    val running = generation as? GenState.Running
    val failed = generation is GenState.Failed || generation is GenState.Interrupted
    val models by vm.models.collectAsStateWithLifecycle()
    val importing = models as? ImportState.Running
    val askNotification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val pickModels = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            vm.importModels(folder)
            askNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val unfinished by vm.unfinished.collectAsStateWithLifecycle()
    val askMetered by vm.askMetered.collectAsStateWithLifecycle()
    // 폴더에서 넣을 때처럼, 권한을 묻는 동안에도 받기는 이어진다.
    val download = { allowMetered: Boolean ->
        if (vm.download(allowMetered)) askNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val model = caps?.chosen(draft)
    val resumable = model?.leftOf(unfinished)
    val left = resumable ?: model?.missingBytes ?: 0
    val offer = DownloadOffer(
        msg(if (resumable != null) R.string.download_resume else R.string.download_model, fileSize(left)), { download(false) }, onLicenses,
    )
    val porting = portingOpener(vm)
    val problem = problemOf(vm, capsState, draft, generation, models, offer, resumable != null) { pickModels.launch(null) }
    askMetered?.let { MeteredDialog(it, left, onAccept = { download(true) }, onDecline = vm::declineMetered) }
    val latest = history.firstOrNull()
    val typing = WindowInsets.isImeVisible

    // 완성된 파일을 읽는 잠깐 동안만 쓴다. 다 읽거나 완성이 아니면 놓는다.
    var lastPreview by remember { mutableStateOf<Bitmap?>(null) }
    val preview = running?.progress?.preview
    val done = generation is GenState.Done
    val queue by vm.queue.collectAsStateWithLifecycle()
    val adding by vm.adding.collectAsStateWithLifecycle()
    LaunchedEffect(preview, done) { if (!done) lastPreview = preview }
    val scroll = rememberScrollState()
    val sideBySide by rememberUpdatedState(isWide())

    // 아래쪽 설정을 만지다 생성을 눌러도 진행 상황이 보이게 위로 올린다.
    LaunchedEffect(running != null, failed) {
        if (generation !is GenState.Idle && !sideBySide) scroll.animateScrollTo(0)
    }

    val wide = isWide()
    // 넓은 창에서는 지난 그림 띠에서 고른 것을 크게 본다. 새로 그리기 시작하면 다시 최근 것을 따른다.
    var pickedId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(running != null) { if (running != null) pickedId = null }
    val shown = (if (wide) history.find { it.id == pickedId } else null) ?: latest
    val editor by vm.editor.collectAsStateWithLifecycle()
    val posing by vm.posing.collectAsStateWithLifecycle()
    var before by remember(shown?.id) { mutableStateOf(false) }

    /** 그림 자리. 넓은 창에서는 남는 자리에 맞춘다. */
    val canvas: @Composable () -> Unit = {
        when {
            running != null -> {
                val size = running.job.request.size
                CanvasFrame(size.width.toFloat() / size.height, fit = wide) { ProgressCanvas(running) }
            }
            importing != null -> {
                val label = caps?.choices?.find { it.id == importing.modelId }?.takeIf { it.id.isNotEmpty() }?.label
                CanvasFrame(1f, fit = wide) { ImportCanvas(importing, label, vm::cancelImport) }
            }
            problem != null -> {
                // 아무 판도 없으면 아래 설정의 '모델' 대신 여기서 고른다.
                val picker: (@Composable () -> Unit)? =
                    if (problem.forModel && caps != null && !caps.modelReady && caps.choices.size > 1) ({
                        Column {
                            ModelPicker(vm, caps, draft)
                            if (model != null) DeleteModel(vm, model, resumable != null)
                        }
                    }) else null
                CanvasFrame(if (problem.download == null && picker == null) 1f else null, outlined = true, fit = wide) {
                    ProblemCanvas(
                        problem.title.text(), problem.advice.text(), problem.detail?.text(), problem.download, problem.onPickModels, problem.onRecheck,
                        picker, problem.optional, porting.takeIf { problem.porting },
                    )
                }
            }
            models is ImportState.Done ->
                CanvasFrame(1f, outlined = true, fit = wide) { ImportedCanvas((models as ImportState.Done).downloaded, vm::dismissImport) }
            shown != null -> CanvasFrame(shown.width.toFloat() / shown.height, fit = wide) {
                val fresh = done && shown == latest
                val original by rememberImage(vm.beforeFile(shown))
                ResultCanvas(vm.imageFile(shown), shown.info.prompt, lastPreview.takeIf { fresh }, { if (fresh) lastPreview = null }) { onOpen(shown) }
                original?.takeIf { before }?.let { Image(it, stringResource(R.string.before), Modifier.fillMaxSize().testTag("before"), contentScale = ContentScale.Fit) }
            }
            // 고른 비율을 따르면 비율을 누를 때마다 아래 설정이 밀린다.
            else -> CanvasFrame(1f, outlined = true, fit = wide) { EmptyCanvas() }
        }
    }

    /** 그림 바로 아래에 딸린 것 */
    val caption: @Composable () -> Unit = {
        when {
            running != null -> {
                Text(
                    stringResource(R.string.keep_screen_on), Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RowDivider()
            }
            importing != null -> {
                Text(
                    stringResource(if (importing.downloading) R.string.downloading_note else R.string.adding_note),
                    Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RowDivider()
            }
            problem != null || models is ImportState.Done -> Unit
            shown != null -> {
                ResultActions(vm, shown) {
                    TextAction(stringResource(R.string.fix_seed), { vm.fixSeed(shown.info.seed) })
                    RowValue(stringResource(R.string.time_seconds, shown.info.timings.values.sum() / 1000))
                }
                vm.beforeFile(shown)?.let { BeforeButton { before = it } }
                if (shown.info.promptCut) CutNotice(shown.info)
            }
        }
    }
    val form: @Composable () -> Unit = {
        if (caps != null) Form(vm, caps, draft, typing, onSettings) {
            // 그리는 동안에는 모델을 받거나 지울 수 없어 고르기만 한다
            if (running != null && caps.choices.size > 1) {
                SettingTitle(stringResource(R.string.model), Modifier.padding(top = 14.dp, bottom = 8.dp))
                ModelPicker(vm, caps, draft)
                Spacer(Modifier.height(12.dp))
                RowDivider()
            } else if (caps.modelReady && caps.choices.size > 1) ModelSection(vm, caps, draft, importing, resumable != null, offer)
        }
    }

    Column(Modifier.imePadding()) {
        TopBar(
            "Anima",
            tag = {
                if (caps?.compatible == true) CompatibleTag(vm)
                if (vm.isFake) FakeTag(vm)
            },
            action = {
                TextAction(stringResource(R.string.history), onHistory)
                IconButton(onSettings, Modifier.testTag("openSettings")) {
                    Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings), tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onLicenses, Modifier.testTag("openLicenses")) {
                    Icon(painterResource(R.drawable.ic_info), stringResource(R.string.licenses), tint = MaterialTheme.colorScheme.primary)
                }
            },
        )
        if (wide) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.weight(1f)) {
                // 그리는 동안에도 설정을 그대로 두어, 고쳐서 바로 대기열에 더할 수 있다.
                Column(Modifier.width(SIDE_WIDTH).fillMaxHeight()) {
                    Column(Modifier.weight(1f).verticalScroll(scroll).testTag("form").padding(horizontal = 16.dp)) {
                        form()
                        Spacer(Modifier.height(24.dp))
                    }
                    GenerateBar(vm, caps, draft, running, importing, failed, queue, adding = true, wide = true)
                }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.weight(1f).fillMaxHeight().testTag("stage").navigationBarsPadding().padding(16.dp)) {
                    val painting = editor
                    val item = draft.inpaint
                    if (painting != null && item != null) {
                        InpaintStage(vm, painting, item, Modifier.weight(1f))
                        return@Column
                    }
                    posing?.let { pose ->
                        LaunchedEffect(pose, draft.size) { draft.size?.let(pose::resize) }
                        PoseStage(vm, pose, Modifier.weight(1f))
                        return@Column
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { canvas() }
                    caption()
                    if (running != null) Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                        QueueSection(vm, running, queue, addMore = false)
                    }
                    if (history.isNotEmpty()) {
                        val showing = running == null && importing == null && problem == null && models !is ImportState.Done
                        HistoryStrip(vm, history, shown.takeIf { showing }) { if (showing) pickedId = it.id else onOpen(it) }
                    }
                }
            }
            return@Column
        }
        Column(Modifier.weight(1f).verticalScroll(scroll).testTag("form").padding(horizontal = 16.dp).pageWidth()) {
            when {
                !typing -> {
                    canvas()
                    caption()
                }
                running != null -> CollapsedCanvas(null, queueTitle(progressLabel(running), queue).text())
                importing != null -> CollapsedCanvas(null, sentences(importTitle(importing), importLabel(importing)).text())
                problem != null -> CollapsedCanvas(
                    null, problem.title.text(), if (problem.optional) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                latest != null -> CollapsedCanvas(vm.thumbFile(latest), stringResource(R.string.latest_result))
            }
            if (running != null && !(adding && caps != null)) {
                QueueSection(vm, running, queue)
                RunningSummary(vm, running.job)
            } else form()
            Spacer(Modifier.height(24.dp))
        }
        if (typing && (running == null || adding) && vm.suggestions.open) TagList(vm.suggestions, onSettings)
        GenerateBar(vm, caps, draft, running, importing, failed, queue, adding)
    }
}

/** 지난 그림을 한 줄로 늘어놓는다. [on]은 지금 크게 보이는 것. */
@Composable
private fun HistoryStrip(vm: MainViewModel, entries: List<HistoryEntry>, on: HistoryEntry?, onPick: (HistoryEntry) -> Unit) {
    val state = rememberLazyListState()
    val newest = entries.first().id
    LaunchedEffect(newest) { state.scrollToItem(0) }
    LazyRow(
        Modifier.fillMaxWidth().padding(top = 12.dp).testTag("strip").onWheel { event, delta ->
            // 세로로 굴리는 휠로 옆으로 움직인다
            if (delta.x == 0f) state.dispatchRawDelta(delta.y * 64.dp.toPx())
            delta.x == 0f && !event.keyboardModifiers.isCtrlPressed
        },
        state, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(entries, key = { it.id }) { entry ->
            val image by rememberImage(vm.thumbFile(entry), target = 192)
            val shape = MaterialTheme.shapes.small
            val colors = MaterialTheme.colorScheme
            Box(
                Modifier.size(80.dp).clip(shape).background(colors.surfaceContainerLowest)
                    .then(if (entry == on) Modifier.border(3.dp, colors.primary, shape) else Modifier)
                    .selectable(entry == on, onClick = { onPick(entry) }).testTag("stripItem"),
            ) { image?.let { Image(it, entry.info.prompt, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
        }
    }
}

private class Problem(
    val title: Msg,
    val advice: Msg,
    val detail: Msg? = null,
    val download: DownloadOffer? = null,
    val onPickModels: (() -> Unit)? = null,
    val onRecheck: (() -> Unit)? = null,
    /** 고른 판이 아직 없다 */
    val forModel: Boolean = false,
    /** 다른 판으로는 그릴 수 있다 */
    val optional: Boolean = false,
    /** 시험하지 않은 칩이라 난 오류일 수 있다 */
    val porting: Boolean = false,
)

/** [offer]는 백엔드가 모델 받기를 지원할 때만 보인다. [resumable]이면 받다가 만 것이 남아 있다. */
private fun problemOf(
    vm: MainViewModel, caps: CapsState, draft: Draft, generation: GenState, models: ImportState,
    offer: DownloadOffer, resumable: Boolean, pickModels: () -> Unit,
): Problem? {
    val failed = generation as? GenState.Failed
    val ready = (caps as? CapsState.Ready)?.caps
    val model = ready?.chosen(draft)
    fun of(code: ErrorCode, detail: Msg?) = Problem(code.title, code.advice, detail)
    return when {
        ready?.deviceSupported == false -> of(ErrorCode.UNSUPPORTED_DEVICE, failed?.message)
        ready != null && model?.ready == false -> {
            val first = model.id == ready.choices.first().id // 빠진 파일의 이름은 첫 판 것만 안다
            val recheck = { vm.dismissError(); vm.dismissImport(); vm.refreshCapabilities() }
            val download = offer.takeIf { ready.modelPage != null }
            val resuming = resumable && download != null
            if (models is ImportState.Failed && models.modelId == model.id) {
                val advice = sentences(models.message, if (resuming && models.downloading) msg(R.string.download_kept) else null)
                Problem(models.title, advice, null, download, pickModels, recheck, forModel = true)
            } else Problem(
                when {
                    ready.modelReady -> msg(R.string.model_absent, model.label)
                    first && ready.missingBytes < ready.modelBytes -> msg(R.string.model_partial)
                    else -> ErrorCode.MODEL_MISSING.title
                },
                sentences(
                    when {
                        resuming -> msg(R.string.advice_resume)
                        download != null -> msg(R.string.advice_download, fileSize(model.missingBytes))
                        model.missingBytes > 0 -> msg(R.string.advice_folder_size, fileSize(model.missingBytes))
                        else -> msg(R.string.advice_folder)
                    },
                    if (ready.modelReady) msg(R.string.advice_other_model) else null,
                    if (ready.compatible) msg(R.string.compatible_untested) else null,
                ),
                listOfNotNull(
                    msg(R.string.missing_files, fileSummary(ready.missingFiles)).takeIf { first },
                    ready.modelPage?.let { msg(R.string.download_page, it.substringAfter("://")) },
                ).join("\n"),
                download, pickModels, recheck, forModel = true, optional = ready.modelReady,
            )
        }
        failed != null && failed.code == ErrorCode.INTERNAL && ready?.compatible == true ->
            Problem(failed.code.title, sentences(failed.code.advice, msg(R.string.compatible_failed)), failed.message, porting = true)
        failed != null -> of(failed.code, failed.message)
        generation is GenState.Interrupted -> Problem(
            msg(R.string.interrupted),
            sentences(msg(R.string.interrupted_advice), if (vm.lost > 0) counted(R.plurals.interrupted_lost, vm.lost) else null),
        )
        caps is CapsState.Error ->
            Problem(msg(R.string.caps_failed), msg(R.string.caps_failed_advice), caps.message, onRecheck = vm::refreshCapabilities)
        else -> null
    }
}

/** 쓴 만큼 요금이 나올 수 있는 연결에서만 묻는다. */
@Composable
private fun MeteredDialog(connection: Connection, bytes: Long, onAccept: () -> Unit, onDecline: () -> Unit) {
    val title = if (connection == Connection.MOBILE) R.string.metered_mobile else R.string.metered_wifi
    AlertDialog(
        onDismissRequest = onDecline,
        confirmButton = { TextButton(onAccept) { Text(stringResource(R.string.download)) } },
        dismissButton = { TextButton(onDecline) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(title, fileSize(bytes))) },
        text = { Text(stringResource(R.string.metered_text)) },
    )
}

@Composable
fun ResultActions(vm: MainViewModel, entry: HistoryEntry, onInpaint: () -> Unit = {}, more: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {}) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        TextAction(stringResource(R.string.save), { vm.saveToGallery(entry) })
        TextAction(stringResource(R.string.share), { vm.shareIntent(entry)?.let(context::startActivity) })
        val caps = (vm.caps.collectAsStateWithLifecycle().value as? CapsState.Ready)?.caps
        if (caps?.inpaint == true) TextAction(stringResource(R.string.inpaint), { if (vm.inpaint(MainViewModel.InpaintStart.Result(entry))) onInpaint() }, Modifier.testTag("inpaint"))
        more()
    }
    RowDivider()
}

/** 누르고 있는 동안 고치기 전 그림을 보인다. */
@Composable
fun BeforeButton(onHold: (Boolean) -> Unit) {
    Text(
        stringResource(R.string.before_hold),
        Modifier.minimumInteractiveComponentSize().testTag("holdBefore").pointerInput(Unit) {
            detectTapGestures(onPress = {
                onHold(true)
                tryAwaitRelease()
                onHold(false)
            })
        },
        color = MaterialTheme.colorScheme.primary,
    )
    RowDivider()
}

@Composable
fun usedControl(used: UsedControl) = stringResource(R.string.lora_with_strength, Names.control(used.kind).text(), strengthText(used.strength))

@Composable
fun CutNotice(info: ResultInfo) {
    Text(
        sentences(msg(R.string.cut_notice), if (info.negativePrompt.isEmpty()) null else msg(R.string.cut_notice_negative)).text(),
        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 몇 번째를 그리는지와 기다리는 것들. 한 장만 만들 때는 더하는 단추만 있다. */
@Composable
private fun QueueSection(vm: MainViewModel, running: GenState.Running, queue: GenQueue, addMore: Boolean = true) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    if (queue.total > 1) {
        val jobs = queue.batches.flatMap { it.jobs }
        val now = running.job.seconds * (1 - (running.progress?.fraction ?: 0f))
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            SettingTitle(stringResource(R.string.queue_position, queue.total, queue.started), Modifier.testTag("queue"))
            if (running.job.seconds > 0) RowValue(msg(R.string.time_left, roughTime((now + jobs.sumOf { it.seconds }).roundToInt())).text())
        }
    }
    for (batch in queue.batches) {
        val job = batch.jobs.first()
        val prompt = job.source?.prompt ?: job.request.prompt
        Row(Modifier.fillMaxWidth().testTag("batch"), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Text(prompt.replace('\n', ' '), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = muted)
            Text(stringResource(R.string.count_short, batch.jobs.size), color = muted)
            IconButton({ vm.removeBatch(batch.id) }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.queue_remove), tint = muted) }
        }
    }
    if (!addMore) return
    TextAction(stringResource(R.string.queue_add_more), { vm.setAdding(true) }, Modifier.testTag("addMore"))
    RowDivider()
}

/** 만드는 동안에는 지금 그리는 그림의 설정을 읽기만 한다. */
@Composable
private fun RunningSummary(vm: MainViewModel, job: GenJob) {
    WrittenText(stringResource(R.string.prompt), job.request.prompt)
    if (job.request.negativePrompt.isNotEmpty()) WrittenText(stringResource(R.string.negative_prompt), job.request.negativePrompt)
    Spacer(Modifier.height(6.dp))
    SettingRow(stringResource(R.string.size)) { RowValue(sizeText(job.request.size)) }
    if (job.request.modelId.isNotEmpty()) SettingRow(stringResource(R.string.model)) { RowValue(Names.model(job.request.modelId, job.modelLabel).text()) }
    if (job.plan.speed == null) SettingRow(stringResource(R.string.speed)) { RowValue(job.plan.label.text()) }
    else if (vm.usesSpeed(job.request.size)) SettingRow(SPEED) { RowValue(job.plan.label.text()) }
    if (job.request.sparse) SettingRow(stringResource(R.string.sparse)) { RowValue(stringResource(R.string.speed_on)) }
    if (job.refModes.isNotEmpty()) {
        SettingRow(stringResource(R.string.reference_images)) { RowValue(referenceLabel(job.refModes.map { it.label }, job.request.twoCharacters).text()) }
    }
    job.request.control?.let { SettingRow(stringResource(R.string.control)) { RowValue(usedControl(UsedControl(it.kind, it.strength))) } }
    job.request.inpaint?.let {
        SettingRow(stringResource(if (it.sketch) R.string.sketch else R.string.inpaint)) { RowValue(stringResource(R.string.denoise_value, strengthText(it.denoise))) }
    }
    job.loras.forEach { SettingRow("LoRA") { RowValue(stringResource(R.string.lora_with_strength, it.name, strengthText(it.strength))) } }
    SettingRow(stringResource(R.string.seed)) { RowValue(job.request.seed.toString()) }
}

@Composable
private fun WrittenText(title: String, text: String) {
    val colors = MaterialTheme.colorScheme
    SettingTitle(title, Modifier.padding(top = 12.dp, bottom = 6.dp))
    Text(
        text,
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(colors.surfaceContainerLowest)
            .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.small).padding(12.dp, 11.dp),
        color = colors.onSurfaceVariant,
    )
}

@Composable
private fun Form(
    vm: MainViewModel, caps: Capabilities, draft: Draft, typing: Boolean, onSettings: () -> Unit, modelSection: @Composable () -> Unit,
) {
    val wide = isWide()
    if (caps.inpaints(draft)) InpaintCard(vm, draft.inpaint!!)
    // 화면 키보드가 없으면 생성 단추 위가 아니라 쓰는 칸 바로 아래에 후보를 띄운다
    val tags: (@Composable () -> Unit)? = if (hasKeyboard() && (wide || !typing) || wide && typing) ({ TagList(vm.suggestions, onSettings, popup = true) }) else null
    SettingTitle(stringResource(R.string.prompt), Modifier.padding(top = 12.dp, bottom = 6.dp))
    PromptField(draft.prompt, { vm.draft.value.prompt }, vm::setPrompt, vm.suggestions, "prompt", stringResource(R.string.prompt), typing, lines = if (wide) 6 else 1, popup = tags)
    SettingTitle(stringResource(R.string.negative_prompt), Modifier.padding(top = 12.dp, bottom = 6.dp))
    PromptField(
        draft.negativePrompt, { vm.draft.value.negativePrompt }, vm::setNegativePrompt, vm.suggestions, "negative",
        stringResource(R.string.negative_prompt), typing, hint = stringResource(R.string.negative_hint), lines = if (wide) 3 else 1, popup = tags,
    )
    Spacer(Modifier.height(10.dp))

    // 속도나 크기는 고를 것이 하나뿐이면 자리를 차지하지 않는다.
    val plans = caps.plansFor(draft)
    val fast = caps.plans.find { it.speed == true }
    val full = caps.plans.find { it.speed == false }
    if (fast != null && full != null) {
        if (caps.groupOf(draft.size)?.fixedPlan != true) SpeedRow(vm, draft, fast, full, locked = plans.size == 1)
    } else if (plans.size > 1) {
        ChoiceRow(stringResource(R.string.speed), plans, plans.find { it.id == draft.planId }, { it.label.text() }) { vm.setPlan(it.id) }
    }
    if (caps.hasSparse(draft)) {
        val rests = caps.sparseRests(draft)
        SwitchRow(stringResource(R.string.sparse), stringResource(if (rests) R.string.sparse_resting else R.string.sparse_hint), draft.sparse && !rests, stringResource(R.string.sparse_switch), "sparse", enabled = !rests, onChange = vm::setSparse)
    }
    if (caps.inpaints(draft)) SettingRow(stringResource(R.string.size)) { RowValue(stringResource(R.string.size_of_picture, draft.size?.let(::sizeText).orEmpty()), Modifier.testTag("size")) }
    else if (caps.sizeGroups.isNotEmpty()) SizeSection(vm, caps, draft)
    else if (caps.sizes.size > 1) ChoiceRow(stringResource(R.string.size), caps.sizes, draft.size, { sizeText(it) }, vm::setSize)
    if (caps.refModes.isNotEmpty()) ReferenceSection(vm, caps, draft)
    if (caps.controlKinds.isNotEmpty()) ControlSection(vm, caps, draft)
    if (caps.inpaint && !caps.inpaints(draft)) InpaintEntry(vm)
    if (caps.loraRankLimit > 0) LoraSection(vm, caps, draft)
    modelSection()
    SeedSection(vm, draft)
    if (caps.refModes.isEmpty() || caps.loraRankLimit == 0) {
        val none = listOfNotNull(stringResource(R.string.reference_images).takeIf { caps.refModes.isEmpty() }, "LoRA".takeIf { caps.loraRankLimit == 0 })
        Text(
            stringResource(R.string.not_on_device, none.joinToString(", ")), Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 기술 이름이라 옮기지 않는다 */
const val SPEED = "SPEED"

/** [locked]면 LLLite를 받는 1024급 그래프가 없는 판이라 구도 제어나 인페인트를 쓰는 동안 끌 수 없다. 고른 것은 그대로 두어 그것을 끝내면 돌아온다. */
@Composable
private fun SpeedRow(vm: MainViewModel, draft: Draft, fast: Plan, full: Plan, locked: Boolean) {
    val on = locked || draft.planId != full.id
    SwitchRow(
        SPEED, stringResource(if (locked) R.string.speed_locked else if (on) R.string.speed_on_hint else R.string.speed_off_hint),
        on, stringResource(R.string.speed_switch), "speed", enabled = !locked,
    ) { vm.setPlan(if (it) fast.id else full.id) }
}

@Composable
private fun SwitchRow(title: String, hint: String, on: Boolean, turnOn: String, tag: String, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SettingTitle(title)
            Hint(hint)
        }
        Switch(on, onChange, Modifier.testTag(tag).semantics { contentDescription = turnOn }, enabled = enabled)
    }
    RowDivider()
}

@Composable
fun fieldColors() = MaterialTheme.colorScheme.surfaceContainerLowest.let {
    OutlinedTextFieldDefaults.colors(focusedContainerColor = it, unfocusedContainerColor = it)
}

/** 셋까지는 이름 옆에, 넷부터는 이름 아래에 펼친다. */
@Composable
private fun <T> ChoiceRow(title: String, items: List<T>, selected: T?, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    if (items.size <= SEGMENTS_PER_ROW) {
        SettingRow(title) { Segments(items, selected, label, Modifier.weight(1f), onSelect) }
        return
    }
    SettingTitle(title, Modifier.padding(top = 12.dp, bottom = 8.dp))
    Segments(items, selected, label, Modifier.fillMaxWidth(), onSelect)
    Spacer(Modifier.height(12.dp))
    RowDivider()
}

private fun sizeText(size: Size) = "${size.width} × ${size.height}"

/** 묶음(그림의 크기)을 고르고 비율을 고른다. 묶음을 바꿔도 비율은 그대로다. */
@Composable
private fun SizeSection(vm: MainViewModel, caps: Capabilities, draft: Draft) {
    val group = caps.groupOf(draft.size)
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
        Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        SettingTitle(stringResource(R.string.size))
        RowValue(draft.size?.let(::sizeText).orEmpty(), Modifier.testTag("size"))
    }
    if (caps.sizeGroups.size > 1) {
        // 시간은 지금 입력(참조 그림, LoRA)대로 만들 때의 것이라 생성 단추에 적힌 것과 같다.
        val seconds = remember(draft, caps) {
            caps.sizeGroups.associateWith { vm.estimateSeconds(draft.copy(size = caps.moveTo(it, draft.size)), caps).takeIf { s -> s > 0 } ?: if (caps.compatible) 0 else it.approxSeconds }
        }
        Segments(caps.sizeGroups, group, { (seconds.getValue(it).takeIf { s -> s > 0 }?.let { s -> msg(R.string.size_group_time, it.label, s) } ?: it.label).text() }, Modifier.fillMaxWidth()) { vm.setSize(caps.moveTo(it, draft.size)) }
        Spacer(Modifier.height(8.dp))
    }
    for (row in (group ?: caps.sizeGroups.first()).options.chunked(RATIOS_PER_ROW)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(6.dp)) {
            for (option in row) RatioTile(option, option.size == draft.size) { vm.setSize(option.size) }
            repeat(RATIOS_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    Spacer(Modifier.height(12.dp))
    RowDivider()
}

/** 비율을 글자보다 먼저 모양으로 알아보게 한다. */
@Composable
private fun RowScope.RatioTile(option: SizeOption, on: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val ink = if (on) colors.primary else colors.onSurface
    Column(
        Modifier.weight(1f).clip(shape).background(if (on) colors.primaryContainer else Color.Transparent)
            .border(1.dp, if (on) colors.primary else colors.outline, shape)
            .selectable(on, role = Role.RadioButton, onClick = onSelect).testTag("ratio:${option.ratio}").padding(vertical = 9.dp),
        Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(24.dp), Alignment.Center) {
            val long = maxOf(option.size.width, option.size.height)
            Box(Modifier.size(24.dp * option.size.width / long, 24.dp * option.size.height / long).border(1.5.dp, ink, MaterialTheme.shapes.extraSmall))
        }
        Text(option.ratio, color = ink, fontWeight = if (on) FontWeight.Bold else null, maxLines = 1)
    }
}

private const val RATIOS_PER_ROW = 5

@Composable
private fun ModelPicker(vm: MainViewModel, caps: Capabilities, draft: Draft, importingId: String? = null) =
    Segments(
        caps.choices, caps.chosen(draft),
        {
            when {
                it.id == importingId -> msg(R.string.model_downloading, it.label)
                it.ready || !caps.modelReady -> it.label
                else -> msg(R.string.model_missing, it.label)
            }.text()
        },
        Modifier.fillMaxWidth().testTag("models"),
    ) { vm.setModel(it.id) }

/** 쓸 수 있는 판이 하나라도 있을 때. 고른 판을 여기서 받거나 지운다. */
@Composable
private fun ModelSection(
    vm: MainViewModel, caps: Capabilities, draft: Draft, importing: ImportState.Running?, resumable: Boolean, offer: DownloadOffer,
) {
    val model = caps.chosen(draft)
    SettingTitle(stringResource(R.string.model), Modifier.padding(top = 14.dp, bottom = 8.dp))
    ModelPicker(vm, caps, draft, importing?.modelId)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(22.dp), Alignment.CenterVertically) {
        if (importing != null) {
            Hint(stringResource(if (importing.downloading) R.string.busy_downloading else R.string.busy_adding))
            return@Row
        }
        if (!model.ready && caps.modelPage != null) TextAction(offer.text.text(), offer.onStart, Modifier.testTag("downloadChosen"))
        DeleteModel(vm, model, resumable)
    }
    RowDivider()
}

/** 고른 판이 폰에 남긴 것이 있을 때만 보인다. 앱을 갱신해 모델 파일이 바뀌면, 다시 받지 않은 판에는 못 쓰는 옛 파일이 남는다. */
@Composable
private fun DeleteModel(vm: MainViewModel, model: ModelChoice, resumable: Boolean) {
    if (!model.ready && !resumable && model.keptBytes == 0L) return
    var deleting by remember { mutableStateOf(false) }
    val danger = MaterialTheme.colorScheme.error
    val name = when {
        model.ready -> stringResource(R.string.delete_model_size, fileSize(model.keptBytes))
        resumable -> stringResource(R.string.delete_partial)
        else -> stringResource(R.string.delete_leftover, fileSize(model.keptBytes))
    }
    TextAction(name, { deleting = true }, Modifier.testTag("deleteModel"), danger)
    if (!deleting) return
    val title = when {
        model.ready -> R.string.delete_model_ask
        resumable -> R.string.delete_partial_ask
        else -> R.string.delete_leftover_ask
    }
    AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(msg(title, model.label).text()) },
        text = {
            Text(
                sentences(
                    if (resumable && !model.ready) msg(R.string.delete_partial_text) else msg(R.string.delete_model_frees, fileSize(model.keptBytes)),
                    msg(R.string.delete_model_again),
                ).text(),
            )
        },
        confirmButton = { TextButton({ deleting = false; vm.deleteModel(model) }) { Text(stringResource(R.string.delete_model), color = danger) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.keep)) } },
    )
}

@Composable
private fun SeedSection(vm: MainViewModel, draft: Draft) {
    ChoiceRow(stringResource(R.string.seed), listOf(false, true), draft.seedFixed, { stringResource(if (it) R.string.seed_fixed_choice else R.string.seed_random_choice) }, vm::setSeedFixed)
    if (draft.seedFixed) {
        val name = stringResource(R.string.seed_number)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            draft.seedText, vm::setSeedText, Modifier.fillMaxWidth().testTag("seed").semantics { contentDescription = name },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = MaterialTheme.shapes.small, colors = fieldColors(),
        )
        if (draft.count > 1) Hint(stringResource(R.string.seed_step))
        Spacer(Modifier.height(8.dp))
    }
}

/** 몇 장까지 되는지 처음부터 보이게 칸을 모두 늘어놓는다. 넣은 그림마다 바로 아래에서 따라 할 것을 고른다. */
@Composable
private fun ReferenceSection(vm: MainViewModel, caps: Capabilities, draft: Draft) {
    val modes = MainViewModel.modesOf(draft, caps)
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp),
        Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        SettingTitle(stringResource(R.string.reference_images))
        RowValue("${modes.size} / ${caps.maxReferences}")
    }
    Hint(if (modes.isEmpty()) stringResource(R.string.references_empty, caps.maxReferences) else stringResource(R.string.references_choose))
    for (row in (0 until caps.maxReferences).chunked(SEGMENTS_PER_ROW)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
            for (slot in row) ReferenceTile(vm, caps, slot, draft.references.getOrNull(slot), if (modes.isEmpty()) 64.dp else 104.dp)
            repeat(SEGMENTS_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    if (caps.twoCharacters != null && modes.any { it.character }) TwoCharactersRow(vm, caps, draft, modes.count { it.character })
    Spacer(Modifier.height(10.dp))
    RowDivider()
}

@Composable
private fun RowScope.ReferenceTile(vm: MainViewModel, caps: Capabilities, slot: Int, reference: Reference?, height: Dp) {
    val colors = MaterialTheme.colorScheme
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.setReference(slot, it) }
    }
    val pick = { if (vm.mayPick()) picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val frame = Modifier.fillMaxWidth().height(height).clip(MaterialTheme.shapes.small).background(colors.surfaceContainerLowest)
    Column(Modifier.weight(1f)) {
        if (reference == null) {
            Box(
                frame.border(1.dp, colors.outline, MaterialTheme.shapes.small)
                    .clickable(onClickLabel = stringResource(R.string.reference_pick), role = Role.Button, onClick = pick).testTag("pick$slot"),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.reference_add, slot + 1), tint = colors.primary) }
            return@Column
        }
        Box {
            val image by rememberImage(reference.image.path?.let(::File), target = 384)
            Box(frame.clickable(onClickLabel = stringResource(R.string.reference_pick_other), onClick = pick).testTag("reference$slot")) {
                image?.let { Image(it, stringResource(R.string.reference_chosen, slot + 1), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
            IconButton({ vm.clearReference(slot) }, Modifier.align(Alignment.TopEnd).testTag("clear$slot")) {
                Icon(
                    painterResource(R.drawable.ic_close), stringResource(R.string.reference_remove, slot + 1),
                    Modifier.size(26.dp).background(colors.surface.copy(alpha = 0.88f), CircleShape).padding(5.dp), tint = colors.onSurface,
                )
            }
        }
        ModePicker(caps.refModes, caps.refModes.find { it.id == reference.mode }, slot, Modifier.testTag("mode$slot")) { vm.setRefMode(slot, it.id) }
    }
}

/** 칸이 좁아 이름 셋을 늘어놓을 수 없어 눌러서 펼친다. */
@Composable
private fun ModePicker(modes: List<RefMode>, selected: RefMode?, slot: Int, modifier: Modifier, onSelect: (RefMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    Box {
        Row(
            modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                .clickable(enabled = modes.size > 1, onClickLabel = stringResource(R.string.reference_mode, slot + 1), role = Role.DropdownList) { open = true }
                .heightIn(min = 48.dp),
            Arrangement.Center, Alignment.CenterVertically,
        ) {
            Text(
                selected?.label?.text().orEmpty(), Modifier.weight(1f, fill = false),
                color = accent, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
            )
            if (modes.size > 1) Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(18.dp), tint = accent)
        }
        DropdownMenu(open, { open = false }) {
            modes.forEach {
                DropdownMenuItem(
                    { Text(it.label.text()) }, { open = false; onSelect(it) },
                    leadingIcon = { RadioButton(it == selected, onClick = null) },
                )
            }
        }
    }
}

/** 끄면 여러 장을 한 사람으로 읽는다는 것이 이름만으로는 안 보여서, 지금 어떻게 읽는지를 늘 적는다. */
@Composable
private fun TwoCharactersRow(vm: MainViewModel, caps: Capabilities, draft: Draft, characters: Int) {
    val problem = MainViewModel.tooManyCharacters(draft, caps)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SettingTitle(stringResource(R.string.two_characters))
            Hint(
                problem?.text() ?: when {
                    draft.twoCharacters && characters > 1 -> stringResource(R.string.two_apart)
                    draft.twoCharacters -> stringResource(R.string.two_with_prompt)
                    characters > 1 -> stringResource(R.string.two_same, characters)
                    else -> stringResource(R.string.two_hint)
                },
                if (problem != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val turnOn = stringResource(R.string.two_switch)
        Switch(draft.twoCharacters, vm::setTwoCharacters, Modifier.testTag("two").semantics { contentDescription = turnOn })
    }
}

@Composable
private fun Hint(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)

/** 그림 한 장의 구도를 따라 그린다. 모델의 자리가 하나라 한 번에 한 가지만 쓴다. */
@Composable
private fun ControlSection(vm: MainViewModel, caps: Capabilities, draft: Draft) {
    val control = draft.control
    val colors = MaterialTheme.colorScheme
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::setControl) }
    val pick = { if (vm.mayPick()) picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val resting = caps.inpaints(draft)
    val canPose = caps.controlKinds.any { it.id == "pose" }
    val made = control?.image?.isPose == true
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(top = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SettingTitle(stringResource(R.string.control))
            Hint(stringResource(if (resting) R.string.control_resting else R.string.control_about))
        }
        if (control != null && !resting) {
            val turnOn = stringResource(R.string.control_switch)
            Switch(control.enabled, vm::setControlEnabled, Modifier.testTag("controlOn").semantics { contentDescription = turnOn })
        }
    }
    if (!resting) Column {
        val frame = Modifier.clip(MaterialTheme.shapes.small).background(colors.surfaceContainerLowest)
        if (control == null) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                @Composable
                fun Start(name: Int, tag: String, onClick: () -> Unit) = Box(
                    frame.weight(1f).heightIn(min = 64.dp).border(1.dp, colors.outline, MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).padding(8.dp).testTag(tag),
                    Alignment.Center,
                ) { Text(stringResource(name), color = colors.primary, textAlign = TextAlign.Center) }
                Start(R.string.reference_pick, "pickControl", pick)
                if (canPose) Start(R.string.pose_make, "makePose", vm::openPose)
            }
        } else if (control.enabled) {
            Spacer(Modifier.height(6.dp))
            Segments(caps.controlKinds, caps.controlKinds.find { it.id == control.kind }, { it.label.text() }, Modifier.fillMaxWidth().testTag("controlKinds")) { vm.setControlKind(it.id) }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(12.dp)) {
                Box(frame.size(128.dp)) {
                    // 고른 크기로 잘린 모습과, 모델이 실제로 따라 그릴 것을 보인다
                    val source by rememberImage(control.image.path?.let(::File), target = 384)
                    val size = draft.size
                    val map by produceState<ImageBitmap?>(null, control.image, control.kind, control.place, size) {
                        value = null
                        if (size != null) value = vm.controlMap(control.image, control.kind, Size(size.width / 2, size.height / 2), control.place)?.asImageBitmap()
                    }
                    (map ?: source)?.let {
                        Image(
                            it, stringResource(R.string.control_chosen),
                            Modifier.fillMaxSize().clickable(onClickLabel = stringResource(if (made) R.string.pose_edit else R.string.reference_pick_other), onClick = if (made) vm::openPose else pick).testTag(if (map != null) "controlMap" else "control"),
                            contentScale = ContentScale.Fit,
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Hint(if (made && control.kind == "pose") stringResource(R.string.pose_made_hint) else caps.controlKinds.find { it.id == control.kind }?.hint?.text().orEmpty())
                    if (canPose && (made || control.kind == "pose")) TextAction(stringResource(if (made) R.string.pose_edit else R.string.pose_make), vm::openPose, Modifier.testTag("makePose"))
                    if (made) TextAction(stringResource(R.string.reference_pick_other), pick, Modifier.testTag("pickControl"))
                    if (!made) ResizeAction(vm, control, draft.size) // 앱에서 만든 포즈는 늘 그림의 크기로 그려 맞출 것이 없다
                    TextAction(stringResource(R.string.control_remove), vm::clearControl, Modifier.testTag("clearControl"))
                }
            }
            StrengthSlider(control.strength, stringResource(R.string.control_strength), vm::setControlStrength)
        }
    }
    Spacer(Modifier.height(10.dp))
    RowDivider()
}

/** 만든 그림을 고칠 때는 그림 아래의 '인페인트'로 시작하고, 여기서는 다른 그림이나 빈 캔버스로 시작한다. */
@Composable
private fun InpaintEntry(vm: MainViewModel) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { vm.inpaint(MainViewModel.InpaintStart.Picture(it)) } }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        SettingTitle(stringResource(R.string.inpaint))
        Hint(stringResource(R.string.inpaint_about))
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            TextAction(
                stringResource(R.string.reference_pick),
                { if (vm.mayPick()) picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.testTag("pickInpaint"),
            )
            TextAction(stringResource(R.string.sketch_start), { vm.inpaint(MainViewModel.InpaintStart.Sketch) }, Modifier.testTag("sketch"))
        }
    }
    RowDivider()
}

/** 고치는 중이면 무엇을 그리든 이것이 먼저라 맨 위에 둔다. */
@Composable
private fun InpaintCard(vm: MainViewModel, item: InpaintItem) {
    val colors = MaterialTheme.colorScheme
    val painting = vm.editor.collectAsStateWithLifecycle().value != null
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp).clip(MaterialTheme.shapes.medium).background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.medium).padding(12.dp).testTag("inpaintCard"),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val image by rememberImage(item.image.path?.let(::File), target = 192)
            Box(Modifier.size(64.dp).clip(MaterialTheme.shapes.small).background(colors.surfaceContainerLowest)) {
                image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                // 빈 캔버스는 바탕이 흰색뿐이라, 펜으로 그린 것을 겹쳐야 무엇인지 보인다
                item.pen?.path?.let { path ->
                    val pen by rememberImage(File(path), target = 192)
                    pen?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
            }
            Column(Modifier.weight(1f)) {
                SettingTitle(stringResource(if (item.sketch) R.string.sketch else R.string.inpaint))
                Hint(
                    stringResource(
                        when {
                            item.painted && item.sketch -> R.string.sketch_ready
                            item.painted -> R.string.inpaint_ready
                            item.sketch -> R.string.sketch_empty
                            else -> R.string.inpaint_empty
                        },
                    ),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            if (!painting) TextAction(stringResource(if (item.painted) R.string.inpaint_again else R.string.inpaint_open), vm::openEditor, Modifier.testTag("openEditor"))
            TextAction(stringResource(R.string.inpaint_leave), { vm.inpaint(MainViewModel.InpaintStart.Leave) }, Modifier.testTag("leaveInpaint"))
        }
        if (!painting) InpaintSettings(vm, item, item.sketch)
    }
}

@Composable
private fun LoraSection(vm: MainViewModel, caps: Capabilities, draft: Draft) {
    val limit = MainViewModel.rankLimit(draft, caps) // 참조 그림과 두 캐릭터에 따라 달라진다
    // 안드로이드에는 safetensors 형식 이름이 없어 모든 파일을 보여 주고, 고른 뒤 백엔드가 확인한다.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::addLora) }
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp),
        Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        SettingTitle("LoRA")
        RowValue(stringResource(R.string.lora_rank_sum, draft.enabledRank, limit))
    }
    draft.loras.forEach { LoraRow(vm, it, caps.loraRankLimit, fits = draft.enabledRank + it.rank <= limit) }
    TextAction(stringResource(R.string.lora_add), { if (vm.mayPick()) picker.launch(arrayOf("*/*")) })
    RowDivider()
}

@Composable
private fun LoraRow(vm: MainViewModel, item: LoraItem, rankLimit: Int, fits: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.testTag("lora:${item.name}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                color = if (item.enabled) colors.onSurface else colors.onSurfaceVariant,
            )
            if (item.rank > 0) {
                Text(
                    stringResource(R.string.lora_rank, item.rank), Modifier.padding(horizontal = 10.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
            val turnOn = stringResource(R.string.lora_switch, item.name)
            Switch(
                item.enabled, { vm.setLoraEnabled(item.file, it) },
                Modifier.semantics { contentDescription = turnOn },
                enabled = item.enabled || (item.supported && fits),
            )
            IconButton({ vm.removeLora(item.file) }) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.lora_remove, item.name), tint = colors.onSurfaceVariant)
            }
        }
        val warning = when {
            !item.supported -> (LoraProblem.entries.find { it.name == item.reason }?.msg(rankLimit) ?: item.reason?.let(Msg::Raw) ?: msg(R.string.lora_unusable)).text()
            !item.enabled && !fits -> stringResource(R.string.lora_over_limit)
            else -> null
        }
        if (warning != null) Text(warning, style = MaterialTheme.typography.bodySmall, color = colors.tertiary)
        if (item.enabled) StrengthSlider(item.strength, stringResource(R.string.lora_strength, item.name)) { vm.setLoraStrength(item.file, it) }
    }
}

@Composable
private fun StrengthSlider(strength: Float, name: String, onSet: (Float) -> Unit) =
    ValueSlider(stringResource(R.string.strength), strength, 0f..2f, 0.05f, ::strengthText, name, onSet = onSet)

@Composable
private fun GenerateBar(
    vm: MainViewModel, caps: Capabilities?, draft: Draft, running: GenState.Running?, importing: ImportState.Running?, failed: Boolean,
    queue: GenQueue, adding: Boolean, wide: Boolean = false,
) {
    val focus = LocalFocusManager.current
    // 권한 창이 앱을 가린 채로 그리면 시스템이 앱을 종료한다(실측). 그래서 대답을 받은 뒤에 시작한다.
    // 거절하거나 창을 닫아도 생성은 되고, 이미 정해졌으면 창 없이 곧바로 대답이 온다.
    val askThenGenerate = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.generate() }
    val filling by vm.filling.collectAsStateWithLifecycle()
    val reason = when {
        importing != null -> msg(if (importing.downloading) R.string.wait_download else R.string.wait_add)
        caps == null -> msg(R.string.wait_caps)
        else -> MainViewModel.blockedReason(draft, caps)
    }
    val start = { if (running != null) vm.generate() else askThenGenerate.launch(Manifest.permission.POST_NOTIFICATIONS) }
    val mayStart = reason == null && (running == null || adding) && (filling == null || filling?.error != null)
    OnKey {
        val mine = it.isEnter && it.isCtrlPressed
        if (mine && it.first && mayStart) {
            vm.suggestions.close()
            start()
        }
        mine
    }
    BottomBar {
        if (filling?.error == null && filling != null) {
            BarNote(stringResource(R.string.wait_filling))
            OutlinedButton(
                vm::cancelFilling, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("cancelFilling"), shape = MaterialTheme.shapes.medium,
                border = buttonBorder(),
            ) { Text(stringResource(R.string.cancel), color = MaterialTheme.colorScheme.onSurface) }
            return@BottomBar
        }
        if (running != null && (wide || !adding)) {
            Row(Modifier.padding(bottom = if (wide) 10.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (queue.waiting > 0) SideButton(stringResource(R.string.queue_skip), vm::skip, Modifier.weight(1f).testTag("skip"), enabled = !running.cancelling)
                SideButton(
                    stringResource(if (queue.waiting > 0) R.string.cancel_all else if (running.cancelling) R.string.cancelling else R.string.cancel),
                    vm::cancel, Modifier.weight(1f).testTag("cancel"), enabled = !running.cancelling || queue.waiting > 0,
                )
            }
            if (!wide) return@BottomBar
        }
        val error = filling?.error
        if (reason != null) BarNote(reason.text()) else if (error != null) BarNote(error.text(), MaterialTheme.colorScheme.error)
        if (running == null && importing == null && queue.waiting > 0) {
            Row(Modifier.fillMaxWidth().testTag("stopped"), Arrangement.spacedBy(18.dp), Alignment.CenterVertically) {
                Text(pluralStringResource(R.plurals.queue_stopped, queue.waiting, queue.waiting), Modifier.weight(1f))
                TextAction(stringResource(R.string.queue_clear), vm::clearQueue)
                TextAction(stringResource(R.string.queue_resume), vm::resumeQueue)
            }
        }
        val seconds = remember(draft, caps) { if (caps != null && reason == null) vm.estimateSeconds(draft, caps) else 0 }
        val text = if (draft.count > 1) msg(
            if (running != null) R.string.generate_queue_count else if (failed) R.string.generate_again_count else R.string.generate_count, draft.count,
        ) else msg(if (running != null) R.string.generate_queue else if (failed) R.string.generate_again else R.string.generate)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (running != null && !wide) SideButton(stringResource(R.string.close), { vm.setAdding(false) }, Modifier.testTag("closeAdding"))
            CountPicker(draft.count, vm::setCount)
            PrimaryButton(
                (if (reason == null && seconds > 0 && running == null) msg(R.string.generate_time, text, roughTime(seconds * draft.count)) else text).text(),
                {
                    focus.clearFocus()
                    start()
                },
                Modifier.weight(1f).testTag("generate"), enabled = reason == null, keys = if (hasKeyboard()) "Ctrl+Enter" else null,
            )
        }
    }
}

@Composable
private fun SideButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    OutlinedButton(
        onClick, modifier.heightIn(min = 52.dp), enabled, shape = MaterialTheme.shapes.medium, border = buttonBorder(enabled),
        contentPadding = PaddingValues(horizontal = 14.dp),
    ) {
        Text(text, color = MaterialTheme.colorScheme.onSurface)
    }

/** 한 번에 만들 장수. 늘 보이되 자리를 적게 차지하게 눌러서 펼친다. */
@Composable
private fun CountPicker(count: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val description = stringResource(R.string.count_description, count)
    Box {
        SideButton(stringResource(R.string.count_short, count), { open = true }, Modifier.testTag("count").semantics { contentDescription = description })
        DropdownMenu(open, { open = false }) {
            COUNTS.forEach {
                DropdownMenuItem({ Text(stringResource(R.string.count_short, it)) }, { open = false; onSelect(it) }, leadingIcon = { RadioButton(it == count, onClick = null) })
            }
        }
    }
}

private val COUNTS = listOf(1, 2, 3, 4, 6, 8, 10, 20)

@Composable
private fun BarNote(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Text(
    text, Modifier.fillMaxWidth().padding(bottom = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = color,
)

/** 시험하지 않은 새 칩에서 늘 보인다. 누르면 무슨 뜻인지 알려 준다. */
@Composable
private fun CompatibleTag(vm: MainViewModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.padding(start = 8.dp).minimumInteractiveComponentSize().clickable { open = true }.testTag("compatible"), Alignment.Center) {
        Text(
            stringResource(R.string.compatible_tag),
            Modifier.border(1.dp, color, MaterialTheme.shapes.extraSmall).padding(horizontal = 6.dp, vertical = 1.dp),
            color = color, style = MaterialTheme.typography.bodySmall, maxLines = 1,
        )
    }
    if (!open) return
    val porting = portingOpener(vm)
    AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton({ open = false }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton({ open = false; porting() }) { Text(stringResource(R.string.porting_open)) } },
        title = { Text(stringResource(R.string.compatible)) },
        text = { Text(stringResource(R.string.compatible_about)) },
    )
}

/** 다른 칩으로 옮기는 문서를 앱의 언어로 연다. */
@Composable
private fun portingOpener(vm: MainViewModel): () -> Unit {
    val context = LocalContext.current
    val page = UpdateCheck.PORTING + if (stringResource(R.string.language) == "ko") ".md" else ".en.md"
    return { openLink(context, vm, page) }
}

/** 가짜 백엔드일 때만 보인다. 개발할 때만 보는 글이라 옮기지 않는다. 진짜로 그린 그림으로 오해하지 않게 늘 표시하고, 누르면 상황을 고른다. */
@Composable
private fun FakeTag(vm: MainViewModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    val scenario by vm.scenario.collectAsStateWithLifecycle()
    val warning = MaterialTheme.colorScheme.tertiary
    Box(
        Modifier.padding(start = 8.dp).minimumInteractiveComponentSize()
            .clickable(onClickLabel = "시험할 상황 고르기") { open = true },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (scenario == FakeScenario.NORMAL || scenario.newChip) "시험용" else "시험용: ${scenario.label}",
            Modifier.border(1.dp, warning, MaterialTheme.shapes.extraSmall).padding(horizontal = 6.dp, vertical = 1.dp),
            color = warning, style = MaterialTheme.typography.bodySmall, maxLines = 1,
        )
    }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton({ open = false }) { Text("닫기") } },
        title = { Text("시험용 가짜 백엔드") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text("NPU를 쓰지 않고 미리 넣어 둔 그림을 돌려줍니다. 시험할 상황을 고르세요.", Modifier.padding(bottom = 8.dp))
                FakeScenario.entries.forEach {
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                            .selectable(it == scenario, role = Role.RadioButton) { vm.setScenario(it); open = false }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(it == scenario, onClick = null, Modifier.padding(horizontal = 8.dp))
                        Text(it.label)
                    }
                }
            }
        },
    )
}
