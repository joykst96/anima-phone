package app.anima.phone.ui

import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.anima.phone.R
import app.anima.phone.backend.Placement
import app.anima.phone.data.ControlItem
import java.io.File
import kotlin.math.roundToInt

/** 구도 제어 그림을 만들 그림의 틀에 맞추는 창을 여닫는다. */
@Composable
internal fun ResizeAction(vm: MainViewModel, control: ControlItem, size: Size?) {
    TextAction(stringResource(R.string.resize), { vm.resizing = true }, Modifier.testTag("resize"))
    val source by rememberImage(control.image.path?.let(::File), target = 1024)
    val image = source
    if (vm.resizing && image != null && size != null) ResizeDialog(image, size, control.place, { vm.resizing = false; vm.setControlPlace(it) }, { vm.resizing = false })
}

/** 틀 안에서 그림을 옮기고 키우거나 줄인다. 틀보다 크면 잘리고, 작으면 여백이 생긴다. */
@Composable
private fun ResizeDialog(image: ImageBitmap, size: Size, from: Placement, onUse: (Placement) -> Unit, onDismiss: () -> Unit) {
    var place by remember(image, size) { mutableStateOf(from) }
    val alike = Placement.alike(image.width, image.height, size)
    val about = stringResource(R.string.control_chosen)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.resize)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (alike) R.string.resize_hint_alike else R.string.resize_hint))
                if (!alike) Segments(listOf(1f, 0f), if (place.zoom < 1) 0f else 1f, { stringResource(if (it == 0f) R.string.resize_margins else R.string.resize_crop) }, Modifier.fillMaxWidth().testTag("resizeKind")) { place = Placement(zoom = it) }
                Box(Modifier.fillMaxWidth(), Alignment.Center) { Frame(image, size, place, about) { place = it } }
                val full = Placement().scale(image.width, image.height, size)
                fun percent(zoom: Float) = "${(Placement(zoom = zoom).scale(image.width, image.height, size) / full * 100).roundToInt()}%"
                ValueSlider(stringResource(R.string.resize_size), place.zoom, (if (alike) 1f else 0f)..Placement.MAX_ZOOM, 0.05f, ::percent, stringResource(R.string.resize_size), live = true) { place = place.copy(zoom = it) }
            }
        },
        confirmButton = { TextButton({ onUse(place) }, Modifier.testTag("resizeUse")) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Frame(image: ImageBitmap, size: Size, place: Placement, about: String, onMove: (Placement) -> Unit) {
    val now by rememberUpdatedState(place)
    val move by rememberUpdatedState(onMove)
    Canvas(
        Modifier.heightIn(max = 320.dp).aspectRatio(size.width.toFloat() / size.height).clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest).testTag("resizeFrame").semantics { contentDescription = about }
            .pointerInput(image, size) {
                detectTransformGestures { _, pan, by, _ ->
                    val to = now.scaled(by, image.width, image.height, size)
                    val scale = to.scale(image.width, image.height, size)
                    val dot = size.width / this.size.width.toFloat() // 화면 한 점이 만들 그림의 몇 점인가
                    // 남거나 넘치는 만큼 안에서만 움직인다. 넘칠 때는 그 값이 음수라 같은 식으로 끄는 쪽을 따라간다
                    fun along(at: Float, pan: Float, spare: Float) = if (spare in -1f..1f) at else (at + pan * dot / spare).coerceIn(0f, 1f)
                    move(to.copy(x = along(to.x, pan.x, size.width - image.width * scale), y = along(to.y, pan.y, size.height - image.height * scale)))
                }
            }
            .pointerInput(image, size) { // 마우스 바퀴
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Scroll) continue
                        val by = event.changes.first()
                        move(now.scaled(if (by.scrollDelta.y < 0) 1.1f else 1 / 1.1f, image.width, image.height, size))
                        by.consume()
                    }
                }
            },
    ) {
        val (cut, at) = place.lay(image.width, image.height, size)
        val dot = this.size.width / size.width
        drawImage(
            image, IntOffset(cut.left, cut.top), IntSize(cut.width(), cut.height()),
            IntOffset((at.left * dot).roundToInt(), (at.top * dot).roundToInt()), IntSize((at.width() * dot).roundToInt(), (at.height() * dot).roundToInt()), filterQuality = FilterQuality.Medium,
        )
    }
}
