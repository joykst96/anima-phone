package app.anima.phone.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.anima.phone.data.HistoryEntry
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun HistoryScreen(vm: MainViewModel, onBack: () -> Unit, onOpen: (HistoryEntry) -> Unit) {
    val entries by vm.history.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        TopBar("이전 결과", onBack)
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text("만든 그림이 여기에 모입니다", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return
        }
        LazyVerticalGrid(
            GridCells.Adaptive(150.dp),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(entries, key = { it.id }) { entry ->
                val image by rememberImage(vm.thumbFile(entry))
                Column(Modifier.clickable(onClickLabel = "크게 보기") { onOpen(entry) }.testTag("thumb")) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                    ) {
                        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    }
                    Text(
                        entry.info.prompt, Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun DetailScreen(vm: MainViewModel, entry: HistoryEntry, onBack: () -> Unit, onReuse: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    val danger = MaterialTheme.colorScheme.error
    Column(Modifier.fillMaxSize()) {
        TopBar(
            DATE.format(Instant.ofEpochMilli(entry.createdAt).atZone(ZoneId.systemDefault())), onBack,
            action = { TextAction("삭제", { confirming = true }, Modifier.padding(end = 12.dp), danger) },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            // 세로로 긴 그림은 폭을 다 채우면 한눈에 안 들어온다. 자리는 폭을 다 쓰게 두어 확대했을 때 넓게 본다.
            val screen = LocalConfiguration.current
            val ratio = maxOf(entry.width.toFloat() / entry.height, screen.screenWidthDp / maxPictureHeight().value)
            Box(Modifier.fillMaxWidth().aspectRatio(ratio)) { ZoomableImage(vm, entry) }
            Column(Modifier.padding(horizontal = 16.dp)) {
                ResultActions(vm, entry)
                Details(entry)
            }
        }
        BottomBar { PrimaryButton("이 설정으로 만들기", { vm.reuse(entry); onReuse() }) }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("이 그림을 삭제할까요?") },
            text = { Text("앱 안의 원본이 지워지고 되돌릴 수 없습니다. 갤러리에 저장한 그림은 남습니다.") },
            confirmButton = { TextButton({ confirming = false; onBack(); vm.delete(entry) }) { Text("삭제", color = danger) } },
            dismissButton = { TextButton({ confirming = false }) { Text("그대로 두기") } },
        )
    }
}

/** 두 손가락으로 확대하고, 두 번 두드리면 원래 크기로 */
@Composable
private fun ZoomableImage(vm: MainViewModel, entry: HistoryEntry) {
    val image by rememberImage(vm.imageFile(entry))
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var width by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableFloatStateOf(0f) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        val x = width * (scale - 1) / 2
        val y = height * (scale - 1) / 2
        offset = (offset + pan).let { Offset(it.x.coerceIn(-x, x), it.y.coerceIn(-y, y)) }
    }
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .transformable(transform, canPan = { scale > 1f }) // 확대 전에는 화면 스크롤을 막지 않는다
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = 1f; offset = Offset.Zero }) },
    ) {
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

@Composable
private fun Details(entry: HistoryEntry) {
    val info = entry.info
    Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Fact("프롬프트", info.prompt)
        if (info.negativePrompt.isNotEmpty()) Fact("부정 프롬프트", info.negativePrompt)
        if (info.promptCut) Fact("", "글이 너무 길어 뒤쪽은 반영되지 않음", muted = true)
        if (info.modelLabel.isNotEmpty()) Fact("모델", info.modelLabel)
        Fact("속도", info.planLabel)
        Fact("시드", info.seed.toString())
        if (info.refModes.isNotEmpty()) Fact("참조 그림", referenceLabel(info.refModes, info.twoCharacters))
        info.loras.forEach { Fact("LoRA", "${it.name}, 강도 ${strengthText(it.strength)}") }
        Fact("크기", "${entry.width} × ${entry.height}")
        Fact("걸린 시간", seconds(info.timings.values.sum()))
        // 단계별 시간은 백엔드를 다듬을 때 쓴다.
        info.timings.forEach { (stage, ms) -> Fact("", "${stage.label} ${seconds(ms)}", muted = true) }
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

private val DATE = DateTimeFormatter.ofPattern("M월 d일 HH:mm")
