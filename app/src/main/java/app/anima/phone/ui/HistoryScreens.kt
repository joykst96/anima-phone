package app.anima.phone.ui

import android.util.Size
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.anima.phone.R
import app.anima.phone.backend.Names
import app.anima.phone.data.HistoryEntry
import app.anima.phone.join
import app.anima.phone.text
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.pow
import kotlinx.coroutines.launch

@Composable
fun HistoryScreen(vm: MainViewModel, grid: LazyGridState, onBack: () -> Unit, onOpen: (HistoryEntry) -> Unit) {
    val entries by vm.history.collectAsStateWithLifecycle()
    /** 고른 그림의 id. 고르는 중이 아니면 null */
    var picked by rememberSaveable { mutableStateOf<Set<String>?>(null) }
    var confirming by remember { mutableStateOf(false) }
    val chosen = entries.filter { it.id in picked.orEmpty() }
    BackHandler(picked != null) { picked = null }
    Column(Modifier.fillMaxSize()) {
        if (picked == null) {
            TopBar(stringResource(R.string.history), onBack, action = {
                if (entries.isNotEmpty()) TextAction(stringResource(R.string.select), { picked = emptySet() }, Modifier.padding(end = 12.dp))
            })
        } else {
            val all = chosen.size == entries.size
            TopBar(if (chosen.isEmpty()) stringResource(R.string.select_images) else stringResource(R.string.select_count, chosen.size), { picked = null }, closes = true, action = {
                TextAction(
                    stringResource(if (all) R.string.select_none else R.string.select_all),
                    { picked = if (all) emptySet() else entries.map { it.id }.toSet() }, Modifier.padding(end = 12.dp),
                )
            })
        }
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(stringResource(R.string.history_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return
        }
        LazyVerticalGrid(
            GridCells.Adaptive(150.dp),
            Modifier.weight(1f),
            grid,
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                // 고르는 중에는 아래 단추 자리가 내비게이션 바만큼을 이미 비운다.
                bottom = 16.dp + if (picked == null) WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() else 0.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(entries, key = { it.id }) { entry ->
                val image by rememberImage(vm.thumbFile(entry))
                val picking = picked != null
                val on = entry.id in picked.orEmpty()
                val toggle = { picked = picked.orEmpty().let { if (entry.id in it) it - entry.id else it + entry.id } }
                Column(
                    Modifier.combinedClickable(
                        onClickLabel = stringResource(if (!picking) R.string.view_large else if (on) R.string.select_off else R.string.select),
                        onLongClickLabel = if (picking) null else stringResource(R.string.select_many),
                        onLongClick = if (picking) null else toggle,
                        onClick = { if (picking) toggle() else onOpen(entry) },
                    ).semantics { if (picking) selected = on }.testTag("thumb"),
                ) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                    ) {
                        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        if (picking) PickMark(on)
                    }
                    Text(
                        entry.info.prompt, Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (picked != null) {
            BottomBar {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val any = chosen.isNotEmpty()
                    OutlinedButton(
                        { confirming = true }, Modifier.weight(1f).heightIn(min = 52.dp).testTag("deletePicked"), any,
                        shape = MaterialTheme.shapes.medium, border = buttonBorder(any),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.delete)) }
                    PrimaryButton(stringResource(R.string.save), { vm.saveToGallery(chosen); picked = null }, Modifier.weight(1f).testTag("savePicked"), any)
                }
            }
        }
    }
    if (confirming) {
        DeleteDialog(chosen.size, onDelete = { confirming = false; vm.delete(chosen); picked = null }, onDismiss = { confirming = false })
    }
}

/** 고르는 중인 섬네일 위에 덮는 표시. 그림 색과 상관없이 보이게 동그라미 안을 채운다. */
@Composable
private fun PickMark(on: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxSize().then(
            if (on) Modifier.background(colors.primary.copy(alpha = 0.25f)).border(3.dp, colors.primary, MaterialTheme.shapes.small) else Modifier,
        ),
    ) {
        Box(
            Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).clip(CircleShape)
                .background(if (on) colors.primary else colors.surface.copy(alpha = 0.7f))
                .border(1.5.dp, if (on) colors.primary else colors.outline, CircleShape),
            Alignment.Center,
        ) {
            if (on) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), colors.onPrimary)
        }
    }
}

@Composable
private fun DeleteDialog(count: Int, onDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) stringResource(R.string.delete_image_ask) else pluralStringResource(R.plurals.delete_images_ask, count, count)) },
        text = { Text(stringResource(R.string.delete_images_text)) },
        confirmButton = { TextButton(onDelete) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.keep)) } },
    )
}

/** [entries] 가운데 [entry]를 크게 본다. 옆으로 밀면 이웃한 것으로 넘어가고 [onShow]로 알린다. */
@Composable
fun DetailScreen(
    vm: MainViewModel, entries: List<HistoryEntry>, entry: HistoryEntry,
    onShow: (HistoryEntry) -> Unit, onBack: () -> Unit, onLeave: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    var before by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(entries)
    val show by rememberUpdatedState(onShow)
    // 저장해 두지 않는다. 다시 만들어질 때는 쪽 번호가 아니라 보던 그림에서 시작해야 그 사이 늘어난 결과에 밀리지 않는다.
    val pager = remember { PagerState(entries.indexOf(entry)) { latest.size } }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { page -> latest.getOrNull(page)?.let(show) } }
    val scope = rememberCoroutineScope()
    // 누르는 대로 바로 넘긴다. 움직임을 넣으면 키를 누르고 있을 때 밀린다.
    fun turn(by: Int) {
        val page = pager.currentPage + by
        if (page in entries.indices) scope.launch { pager.scrollToPage(page) }
    }
    OnKey {
        val by = when (it.keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
        if (by != 0 && it.action == KeyEvent.ACTION_DOWN) turn(by)
        by != 0
    }
    // 초점이 어디에도 없으면 안드로이드가 첫 방향키를 초점을 옮기는 데 써 버려 그림이 넘어가지 않는다(폰에서 확인)
    val keyed = isWide() || hasKeyboard()
    val focus = remember { FocusRequester() }
    LaunchedEffect(keyed) { if (keyed) focus.requestFocus() }
    val danger = MaterialTheme.colorScheme.error
    Column(Modifier.fillMaxSize().then(if (keyed) Modifier.focusRequester(focus).focusable().testTag("detailKeys") else Modifier)) {
        TopBar(
            dateFormat().format(Instant.ofEpochMilli(entry.createdAt).atZone(ZoneId.systemDefault())), onBack,
            action = { TextAction(stringResource(R.string.delete), { confirming = true }, Modifier.padding(end = 12.dp), danger) },
        )
        if (isWide()) {
            // 그림이 만들기 화면과 같은 자리에 오게 설명을 왼쪽에 둔다
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.weight(1f)) {
                Column(Modifier.width(SIDE_WIDTH).fillMaxHeight()) {
                    key(entry.id) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                            ResultActions(vm, entry, onLeave)
                            vm.beforeFile(entry)?.let { BeforeButton { before = it } }
                            Details(vm, entry) { vm.reuse(entry, original = true); onLeave() }
                        }
                    }
                    BottomBar { PrimaryButton(stringResource(R.string.reuse), { vm.reuse(entry); onLeave() }) }
                }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.weight(1f).fillMaxHeight().navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
                    PageButton(R.drawable.ic_prev, R.string.image_previous, pager.currentPage > 0) { turn(-1) }
                    HorizontalPager(pager, Modifier.weight(1f).fillMaxHeight(), key = { entries[it].id }) { page -> ZoomableImage(vm, entries[page], wheel = true, before = before && entries[page] == entry) }
                    PageButton(R.drawable.ic_next, R.string.image_next, pager.currentPage < entries.lastIndex) { turn(1) }
                }
            }
            return@Column
        }
        // 보는 동안 새 결과가 앞에 들어와도 key 덕분에 보던 그림에 머문다.
        HorizontalPager(pager, Modifier.weight(1f), key = { entries[it].id }) { page ->
            DetailPage(vm, entries[page], onLeave) { vm.reuse(entries[page], original = true); onLeave() }
        }
        BottomBar { PrimaryButton(stringResource(R.string.reuse), { vm.reuse(entry); onLeave() }) }
    }
    if (confirming) {
        DeleteDialog(1, onDelete = { confirming = false; onBack(); vm.delete(listOf(entry)) }, onDismiss = { confirming = false })
    }
}

/** 마우스로는 밀어서 넘길 수 없어 단추를 둔다. */
@Composable
private fun PageButton(@DrawableRes icon: Int, @StringRes name: Int, enabled: Boolean, onClick: () -> Unit) =
    IconButton(onClick, Modifier.padding(horizontal = 4.dp), enabled) { Icon(painterResource(icon), stringResource(name)) }

@Composable
private fun DetailPage(vm: MainViewModel, entry: HistoryEntry, onLeave: () -> Unit, onOriginal: () -> Unit) {
    var before by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // 세로로 긴 그림은 폭을 다 채우면 한눈에 안 들어온다. 자리는 폭을 다 쓰게 두어 확대했을 때 넓게 본다.
        val screen = LocalConfiguration.current
        val ratio = maxOf(entry.width.toFloat() / entry.height, screen.screenWidthDp / maxPictureHeight().value)
        Box(Modifier.fillMaxWidth().aspectRatio(ratio)) { ZoomableImage(vm, entry, before = before) }
        Column(Modifier.padding(horizontal = 16.dp)) {
            ResultActions(vm, entry, onLeave)
            vm.beforeFile(entry)?.let { BeforeButton { before = it } }
            Details(vm, entry, onOriginal)
        }
    }
}

/**
 * 두 손가락이나 마우스 휠로 확대하고, 두 번 두드리면 원래 크기로.
 * 휠은 [wheel]이 아니면 화면을 스크롤하는 데 쓰므로 Ctrl을 누른 채 굴려야 한다.
 */
@Composable
private fun ZoomableImage(vm: MainViewModel, entry: HistoryEntry, wheel: Boolean = false, before: Boolean = false) {
    val made by rememberImage(vm.imageFile(entry))
    val original by rememberImage(vm.beforeFile(entry))
    val image = original.takeIf { before } ?: made
    val thumb by rememberImage(vm.thumbFile(entry))
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var width by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .pointerInput(Unit) {
                // 확대 전에는 한 손가락으로 화면을 스크롤하고 옆으로 넘긴다.
                detectZoom(canPan = { scale > 1f }) { zoom, pan ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    val x = width * (scale - 1) / 2
                    val y = height * (scale - 1) / 2
                    offset = (offset + pan).let { Offset(it.x.coerceIn(-x, x), it.y.coerceIn(-y, y)) }
                }
            }
            .onWheel { event, delta ->
                val mine = wheel || event.keyboardModifiers.isCtrlPressed
                if (mine) {
                    // 가리킨 곳이 제자리에 있게 확대한다
                    val next = (scale * 1.2f.pow(-delta.y)).coerceIn(1f, 6f)
                    val at = event.changes.first().position - Offset(size.width / 2f, size.height / 2f)
                    val x = size.width * (next - 1) / 2
                    val y = size.height * (next - 1) / 2
                    offset = (at - (at - offset) * (next / scale)).let { Offset(it.x.coerceIn(-x, x), it.y.coerceIn(-y, y)) }
                    scale = next
                }
                mine
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = 1f; offset = Offset.Zero }) },
    ) {
        // 넘기는 동안 비어 보이지 않게, 원본을 다 읽을 때까지 섬네일을 늘려 보인다.
        if (image == null) thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        image?.let {
            Image(
                it, entry.info.prompt,
                Modifier.fillMaxSize().testTag("detail").graphicsLayer {
                    width = size.width
                    height = size.height
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

/**
 * 두 손가락이 닿으면 바로 움직임을 가져간다. `transformable`은 조금 움직인 뒤에야 가져가서, 한 손가락만 움직여 벌리면
 * 바깥의 스크롤이나 넘기기가 먼저 채 가고 확대가 안 된다.
 */
private suspend fun PointerInputScope.detectZoom(canPan: () -> Boolean, onMove: (zoom: Float, pan: Offset) -> Unit) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false)
    var moving = false
    var waited = Offset.Zero // 한 손가락은 조금 움직일 때까지 기다린다. 두 번 두드리기의 떨림을 움직임으로 보지 않는다
    do {
        val event = awaitPointerEvent()
        if (event.changes.any { it.isConsumed }) continue // 바깥에서 이미 스크롤하는 중
        val pan = event.calculatePan()
        if (event.changes.count { it.pressed } > 1) moving = true
        else if (canPan()) {
            waited += pan
            if (waited.getDistance() > viewConfiguration.touchSlop) moving = true
        } else moving = false
        if (moving) {
            onMove(event.calculateZoom(), pan)
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }
    } while (event.changes.any { it.pressed })
}

@Composable
private fun Details(vm: MainViewModel, entry: HistoryEntry, onOriginal: () -> Unit) {
    val info = entry.info
    Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Fact(stringResource(R.string.prompt), info.prompt)
        if (info.negativePrompt.isNotEmpty()) Fact(stringResource(R.string.negative_prompt), info.negativePrompt)
        info.source?.let {
            Fact(stringResource(R.string.written), it.prompt)
            if (it.negativePrompt != info.negativePrompt) Fact(stringResource(R.string.written_negative), it.negativePrompt)
            TextAction(stringResource(R.string.reuse_written), onOriginal, Modifier.testTag("original"))
        }
        if (info.promptCut) Fact("", stringResource(R.string.cut_short), muted = true)
        if (info.modelId.isNotEmpty()) Fact(stringResource(R.string.model), Names.model(info.modelId, info.modelLabel).text())
        if (info.planId !in Names.PLANS) Fact(stringResource(R.string.speed), info.planLabel.ifEmpty { info.planId })
        else if (vm.usesSpeed(Size(entry.width, entry.height))) Fact(SPEED, Names.plan(info.planId).text())
        if (info.sparse) Fact(stringResource(R.string.sparse), stringResource(R.string.speed_on))
        Fact(stringResource(R.string.seed), info.seed.toString())
        if (info.refModes.isNotEmpty()) Fact(stringResource(R.string.reference_images), referenceLabel(info.refModes.map(Names::mode), info.twoCharacters).text())
        info.loras.forEach { Fact("LoRA", stringResource(R.string.lora_with_strength, it.name, strengthText(it.strength))) }
        info.control?.let { Fact(stringResource(R.string.control), usedControl(it)) }
        info.inpaint?.let { Fact(stringResource(if (it.sketch) R.string.sketch else R.string.inpaint), stringResource(R.string.denoise_value, strengthText(it.denoise))) }
        Fact(stringResource(R.string.size), "${entry.width} × ${entry.height}")
        Fact(stringResource(R.string.time_taken), seconds(info.timings.values.sum()).text())
        // 단계별 시간은 백엔드를 다듬을 때 쓴다.
        info.timings.forEach { (stage, ms) -> Fact("", listOf(stage.label, seconds(ms)).join(" ").text(), muted = true) }
    }
}

@Composable
private fun Fact(name: String, value: String, muted: Boolean = false) {
    val gray = MaterialTheme.colorScheme.onSurfaceVariant
    Row {
        Text(name, Modifier.width(104.dp), color = gray)
        SelectionContainer { Text(value, Modifier.fillMaxWidth(), color = if (muted) gray else MaterialTheme.colorScheme.onSurface) }
    }
}

@Composable
private fun dateFormat() =
    DateTimeFormatter.ofPattern(stringResource(R.string.date_pattern), Locale.forLanguageTag(stringResource(R.string.language)))
