package app.anima.phone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.anima.phone.R
import app.anima.phone.data.decodeImage
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 파일의 그림을 뒤에서 읽어 온다. 다 읽을 때까지는 null */
@Composable
fun rememberImage(file: File?, target: Int = Int.MAX_VALUE): State<ImageBitmap?> =
    produceState<ImageBitmap?>(null, file, target) {
        value = null
        if (file != null) value = withContext(Dispatchers.IO) { decodeImage(file, target) }?.asImageBitmap()
    }

@Composable
fun TopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    /** 화면을 떠나는 게 아니라 고르기 같은 상태만 끝낼 때. 화살표 대신 ×로 보인다 */
    closes: Boolean = false,
    tag: @Composable () -> Unit = {},
    action: @Composable () -> Unit = {},
) {
    Row(
        // DeX 창에서는 상태 표시줄 대신 창 제목 줄이 있다
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.captionBar)).heightIn(min = 56.dp)
            .padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onBack) {
                if (closes) Icon(painterResource(R.drawable.ic_close), stringResource(R.string.select_end)) else Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
            }
        }
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        tag()
        Spacer(Modifier.weight(1f))
        action()
    }
}

/** 화면 아래에 고정되는 주 동작 자리 */
@Composable
fun BottomBar(content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 12.dp).pageWidth()) { content() }
        }
    }
}

/** 넓은 창에서 글과 단추가 끝에서 끝까지 늘어나지 않게 가운데에 모은다. 폰에서는 아무 일도 하지 않는다. */
fun Modifier.pageWidth() = fillMaxWidth().wrapContentWidth().widthIn(max = PAGE_WIDTH).fillMaxWidth()

/** [keys]는 같은 일을 하는 단축키 */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, keys: String? = null) {
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 52.dp), enabled, shape = MaterialTheme.shapes.medium) {
        Text(text)
        if (keys != null) Text(keys, Modifier.padding(start = 10.dp).alpha(0.65f), style = MaterialTheme.typography.bodySmall, maxLines = 1)
    }
}

/** 누를 수 있는 글자. TextButton은 좌우 여백 때문에 다른 글자와 줄이 안 맞아 직접 만들었다. */
@Composable
fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Box(
        modifier.clip(MaterialTheme.shapes.extraSmall).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = color) }
}

/** 설정 한 줄: 왼쪽 이름, 오른쪽 내용, 아래 얇은 선. [below]는 선 위에 붙는 설명 */
@Composable
fun SettingRow(title: String, below: @Composable () -> Unit = {}, content: @Composable RowScope.() -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingTitle(title, Modifier.widthIn(min = 72.dp))
            content()
        }
        below()
        RowDivider()
    }
}

@Composable
fun SettingTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)

@Composable
fun RowScope.RowValue(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End,
)

@Composable
fun RowDivider() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

/** 하나만 고르는 붙은 칸들. 넷이면 둘씩, 더 많으면 셋씩 줄을 바꾼다. 글자를 크게 쓰면 한 칸이 두 줄이 될 수 있어 옆 칸도 같이 높인다. */
@Composable
fun <T> Segments(items: List<T>, selected: T?, label: @Composable (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val perRow = if (items.size == 4) 2 else SEGMENTS_PER_ROW
    Column(modifier.clip(MaterialTheme.shapes.small).border(1.dp, colors.outline, MaterialTheme.shapes.small).selectableGroup()) {
        items.chunked(perRow).forEach { row ->
            Row(Modifier.height(IntrinsicSize.Min)) {
                row.forEach { item ->
                    val on = item == selected
                    Box(
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 44.dp)
                            .background(if (on) colors.primaryContainer else Color.Transparent)
                            .selectable(on, role = Role.RadioButton) { onSelect(item) }
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label(item),
                            color = if (on) colors.primary else colors.onSurface,
                            fontWeight = if (on) FontWeight.Bold else null,
                            maxLines = 2, textAlign = TextAlign.Center,
                        )
                    }
                }
                if (items.size > perRow) repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

const val SEGMENTS_PER_ROW = 3

/** Material3의 기본 테두리는 옅어서 단추로 잘 보이지 않는다. */
@Composable
fun buttonBorder(enabled: Boolean = true) =
    BorderStroke(1.dp, if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))

/**
 * 이름, 막대, 지금 값을 한 줄에. 끄는 동안에는 화면 값만 바꾸고 손을 떼면 [onSet]을 부른다. [live]면 끄는 동안에도 부른다.
 * [name] = 막대만 읽어 줄 때의 이름
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ValueSlider(
    label: String?, value: Float, range: ClosedFloatingPointRange<Float>, step: Float, text: (Float) -> String, name: String, live: Boolean = false, onSet: (Float) -> Unit,
) {
    val state = remember(if (live) Unit else value, range) { SliderState(value, trackRange = range) }
    SideEffect { if (live && state.value != value) state.value = value }
    val perUnit = (1 / step).roundToInt().toFloat()
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (label != null) Text(label)
        Slider(
            state,
            {
                state.value = ((it * perUnit).roundToInt() / perUnit).coerceIn(range)
                if (live) onSet(state.value)
            },
            Modifier.weight(1f).padding(start = if (label != null) 14.dp else 0.dp, end = 14.dp)
                .semantics { contentDescription = name; stateDescription = text(state.value) },
            onValueChangeFinished = { onSet(state.value) },
            thumb = { Box(Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape)) },
            track = {
                SliderDefaults.Track(
                    it, Modifier.height(4.dp), thumbTrackGapSize = 0.dp, drawStopIndicator = null,
                    colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                )
            },
        )
        Text(text(state.value))
    }
}
