package app.anima.phone.ui

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.Stage
import app.anima.phone.gen.GenState
import app.anima.phone.gen.ImportState
import app.anima.phone.msg
import app.anima.phone.sentences
import app.anima.phone.text
import java.io.File
import kotlinx.coroutines.delay

/** 그림이 놓이는 자리. 비었을 때·만드는 중·오류·결과가 모두 같은 자리에서 바뀐다. [ratio]가 null이면 내용만큼 길어진다. [fit]이면 주어진 자리에 폭과 높이를 모두 맞춘다. */
@Composable
fun CanvasFrame(ratio: Float?, modifier: Modifier = Modifier, outlined: Boolean = false, fit: Boolean = false, content: @Composable () -> Unit) {
    val shape = MaterialTheme.shapes.small
    val colors = MaterialTheme.colorScheme
    // 세로로 긴 그림도 스크롤하지 않고 다 보이게, 높이가 넘치면 폭을 줄인다.
    val width = if (ratio != null) Modifier.widthIn(max = maxPictureHeight() * ratio) else Modifier
    val place = when {
        !fit -> modifier.fillMaxWidth().wrapContentWidth().then(width).fillMaxWidth().then(if (ratio != null) Modifier.aspectRatio(ratio) else Modifier)
        ratio != null -> modifier.aspectRatio(ratio)
        else -> modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState())
    }
    Box(
        place.clip(shape).background(colors.surfaceContainerLowest)
            // 어두운 화면에서는 빈 칸이 바탕과 거의 같은 색이라 옅은 테두리로 구분한다.
            .then(if (outlined) Modifier.border(1.dp, colors.outlineVariant, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** 위 막대와 생성 단추 사이에 그림 전체가 들어가는 높이 */
@Composable
fun maxPictureHeight(): Dp = (LocalConfiguration.current.screenHeightDp * 0.62f).dp

@Composable
fun EmptyCanvas() {
    Text(
        stringResource(if (isWide()) R.string.empty_canvas_wide else R.string.empty_canvas),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/** [preview]는 파일을 다 읽을 때까지 자리가 비지 않게 대신 보인다. 다 읽으면 [onLoaded]를 부른다. */
@Composable
fun ResultCanvas(file: File, prompt: String, preview: Bitmap? = null, onLoaded: () -> Unit = {}, onOpen: () -> Unit) {
    val image by rememberImage(file)
    LaunchedEffect(image != null) { if (image != null) onLoaded() }
    if (image == null && preview != null) PreviewImage(preview)
    image?.let {
        Image(
            it, stringResource(R.string.made_image, prompt),
            Modifier.fillMaxSize().clickable(onClickLabel = stringResource(R.string.view_large), onClick = onOpen).testTag("result"),
            contentScale = ContentScale.Fit,
        )
    }
}

/** 글을 쓰는 동안 그림 자리를 대신하는 한 줄 */
@Composable
fun CollapsedCanvas(thumb: File?, text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Column(Modifier.testTag("collapsed")) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            if (thumb != null) Thumbnail(thumb, null)
            Text(text, color = color)
        }
        RowDivider()
    }
}

@Composable
fun Thumbnail(file: File?, description: String?, modifier: Modifier = Modifier) {
    val image by rememberImage(file, target = 192)
    Box(modifier.size(48.dp).clip(MaterialTheme.shapes.extraSmall).background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
        image?.let { Image(it, description, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** 액자 테두리가 왼쪽 위에서 시계 방향으로 그려지며 전체 진행률을 보인다. */
@Composable
private fun Modifier.progressFrame(fraction: Float): Modifier {
    val shown by animateFloatAsState(fraction, tween(600), label = "진행률")
    val line = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    return drawWithContent {
        drawContent()
        drawFrame(1f, track)
        drawFrame(shown, line)
    }.semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }
}

/** 모델을 받거나 앱 안으로 복사하는 동안 */
@Composable
fun ImportCanvas(state: ImportState.Running, label: Msg?, onCancel: () -> Unit) {
    Column(Modifier.fillMaxSize().progressFrame(state.fraction).testTag("importing").padding(horizontal = 32.dp, vertical = 30.dp)) {
        Text(importTitle(state, label).text(), style = MaterialTheme.typography.headlineSmall)
        Text(importLabel(state).text(), Modifier.padding(top = 9.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        paceLabel(state)?.let { Text(it.text(), Modifier.testTag("pace"), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Spacer(Modifier.weight(1f))
        if (!state.cancelling) TextAction(stringResource(R.string.cancel), onCancel)
    }
}

@Composable
fun ProgressCanvas(state: GenState.Running) {
    val fraction = state.progress?.fraction?.coerceIn(0f, 1f) ?: 0f
    var elapsed by remember(state.startedAt) { mutableLongStateOf(SystemClock.elapsedRealtime() - state.startedAt) }
    LaunchedEffect(state.startedAt) {
        while (true) {
            elapsed = SystemClock.elapsedRealtime() - state.startedAt
            delay(1000 - elapsed % 1000)
        }
    }

    val time = when {
        state.cancelling -> stringResource(R.string.cancelling)
        state.job.seconds > 0 -> stringResource(R.string.elapsed_of, elapsed / 1000, state.job.seconds)
        else -> stringResource(R.string.elapsed, elapsed / 1000)
    }
    val preview = state.progress?.preview

    BoxWithConstraints(Modifier.fillMaxSize().progressFrame(fraction).testTag("progress")) {
        // 가로로 긴 그림에는 단계 목록이 다 들어가지 않는다.
        val low = maxHeight < 280.dp * LocalDensity.current.fontScale
        if (preview != null) {
            PreviewImage(preview)
            PreviewCaption(state.progress, time, Modifier.align(Alignment.BottomCenter))
        } else if (low) Column(
            Modifier.align(Alignment.CenterStart).padding(horizontal = 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                progressLabel(state.copy(cancelling = false)).text(), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(time, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 30.dp)) {
            StageList(state)
            Spacer(Modifier.weight(1f))
            Text(time, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 한 변 64~128화소라 늘려서 보인다. Image는 기본으로 부드럽게 늘린다. */
@Composable
private fun PreviewImage(preview: Bitmap) {
    Image(
        remember(preview) { preview.asImageBitmap() }, stringResource(R.string.preview_image),
        Modifier.fillMaxSize().testTag("preview"), contentScale = ContentScale.Fit,
    )
}

/** 어떤 그림 위에서도 읽히게 바탕을 깐다. 그림을 덜 가리려고 지금 단계만 적는다. */
@Composable
private fun PreviewCaption(progress: GenEvent.Progress, time: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().background(colors.surfaceContainerLowest.copy(alpha = 0.88f))
            .padding(start = 18.dp, end = 18.dp, top = 9.dp, bottom = 15.dp), // 아래 6dp는 진행률 테두리 자리
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Text(
            stageLabel(progress).text(), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
        )
        Text(time, Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall, color = colors.onSurface)
    }
}

@Composable
private fun StageList(state: GenState.Running) {
    val progress = state.progress
    val request = state.job.request
    val stages = Stage.entries.filter {
        when (it) {
            Stage.REFERENCE -> request.references.isNotEmpty()
            Stage.GUIDE -> request.control != null || request.inpaint != null
            Stage.LORA -> request.loras.isNotEmpty()
            else -> true
        }
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        for (stage in stages) {
            if (stage == progress?.stage) {
                Row(
                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    Arrangement.SpaceBetween, Alignment.CenterVertically,
                ) {
                    Text(stage.label.text(), style = MaterialTheme.typography.headlineSmall)
                    if (stage == Stage.SAMPLE) {
                        Text("${progress.step}/${progress.totalSteps}", style = MaterialTheme.typography.headlineSmall)
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(stage.label.text(), color = muted)
                    if (progress != null && stage < progress.stage) Text(stringResource(R.string.stage_done), color = muted)
                }
            }
        }
    }
}

private fun ContentDrawScope.drawFrame(fraction: Float, color: Color) {
    val stroke = 6.dp.toPx()
    val inset = stroke / 2
    val corners = listOf(
        Offset(inset, inset), Offset(size.width - inset, inset),
        Offset(size.width - inset, size.height - inset), Offset(inset, size.height - inset), Offset(inset, inset),
    )
    val sides = corners.zipWithNext()
    var left = sides.sumOf { (a, b) -> (b - a).getDistance().toDouble() }.toFloat() * fraction
    for ((from, to) in sides) {
        if (left <= 0f) return
        val length = (to - from).getDistance()
        drawLine(color, from, from + (to - from) * (left / length).coerceAtMost(1f), stroke, StrokeCap.Square)
        left -= length
    }
}

/** 모델을 다 넣은 직후. 원본을 지워도 되는지는 여기서만 알 수 있어 스스로 사라지지 않게 둔다. */
@Composable
fun ImportedCanvas(downloaded: Boolean, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(28.dp).testTag("imported"), verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
        Text(stringResource(if (downloaded) R.string.downloaded_model else R.string.added_model), style = MaterialTheme.typography.titleLarge)
        Text(sentences(msg(R.string.can_generate), if (downloaded) null else msg(R.string.folder_removable)).text())
        TextAction(stringResource(R.string.ok), onClose)
    }
}

/** 모델을 인터넷에서 받는 단추. [text]에 크기까지 적는다. */
class DownloadOffer(val text: Msg, val onStart: () -> Unit, val onLicenses: () -> Unit)

/**
 * 무엇이 잘못됐고 무엇을 하면 되는지. [detail]은 백엔드가 준 원문이나 파일 이름, [onPickModels]가 있으면 모델 폴더를 고르게 한다.
 * [picker]는 어느 판을 넣을지 고르는 자리다. [download]나 [picker]가 있으면 길어지므로 비율이 없는 [CanvasFrame]에 넣는다.
 * [optional]이면 다른 판으로 그릴 수 있어 잘못된 상황이 아니다.
 */
@Composable
fun ProblemCanvas(
    title: String,
    advice: String,
    detail: String? = null,
    download: DownloadOffer? = null,
    onPickModels: (() -> Unit)? = null,
    onRecheck: (() -> Unit)? = null,
    picker: (@Composable () -> Unit)? = null,
    optional: Boolean = false,
    onPorting: (() -> Unit)? = null,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        // 글자를 크게 쓰는 폰에서는 넘칠 수 있다.
        (if (download != null || picker != null) Modifier.fillMaxWidth() else Modifier.fillMaxSize().verticalScroll(rememberScrollState()))
            .padding(28.dp).testTag("problem"),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = if (optional) Color.Unspecified else MaterialTheme.colorScheme.error)
        Text(advice)
        if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = muted)
        picker?.invoke()
        if (download != null) {
            Text(stringResource(R.string.non_commercial))
            PrimaryButton(download.text.text(), download.onStart, Modifier.testTag("downloadModels"))
        }
        if (onPickModels != null) {
            val tag = Modifier.testTag("pickModels")
            if (download == null) PrimaryButton(stringResource(R.string.pick_folder), onPickModels, tag)
            else OutlinedButton(onPickModels, tag.fillMaxWidth().heightIn(min = 52.dp), shape = MaterialTheme.shapes.medium, border = buttonBorder()) {
                Text(stringResource(R.string.pick_downloaded_folder), color = MaterialTheme.colorScheme.onSurface)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            if (download != null) TextAction(stringResource(R.string.see_licenses), download.onLicenses)
            if (onRecheck != null) TextAction(stringResource(R.string.check_again), onRecheck)
            if (onPorting != null) TextAction(stringResource(R.string.porting_open), onPorting, Modifier.testTag("openPorting"))
        }
    }
}
