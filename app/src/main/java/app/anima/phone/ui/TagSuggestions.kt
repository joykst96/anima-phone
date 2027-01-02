package app.anima.phone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.data.Tag
import app.anima.phone.data.TagSlot
import app.anima.phone.data.TagStore
import app.anima.phone.msg
import app.anima.phone.text
import app.anima.phone.wildcard.RefSlot
import app.anima.phone.wildcard.WildcardList
import app.anima.phone.wildcard.WildcardName
import app.anima.phone.wildcard.Wildcards
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 지금 쓰는 칸의 태그 후보. `${` 안에서는 와카아카 와일드카드의 이름 후보. 칸은 둘이지만 한 번에 하나만 쓰므로 목록도 하나다.
 * 고른 와일드카드는 [onWildcard]로도 알린다. 메인 스레드에서만 부른다.
 */
class TagSuggestions(
    private val store: TagStore, private val wildcards: Wildcards, private val scope: CoroutineScope, private val onWildcard: (WildcardName) -> Unit,
) {
    /** 분류마다의 후보. null은 전체. 아직 찾지 않은 분류는 없다. */
    var tags by mutableStateOf(emptyMap<Tag.Kind?, List<Tag>>())
        private set

    /** 넘겨 볼 분류. @로 시작하면 작가만 찾으므로 하나뿐이다. */
    var pages by mutableStateOf(PAGES)
        private set

    /** 지금 후보가 나온 낱말의 자리. 다른 낱말로 가면 다시 전체부터 보인다. */
    var word by mutableIntStateOf(0)
        private set

    /** 화면에 보이는 분류. 이어 치는 동안 이 분류의 후보를 먼저 찾는다. */
    var shown: Tag.Kind? = null
        set(kind) {
            if (kind != field) active = 0
            field = kind
        }

    /** 물리 키보드로 고를 줄. 보이는 목록에서 몇 번째인지 */
    var active by mutableIntStateOf(0)
        private set
    var names by mutableStateOf(emptyList<WildcardName>())
        private set

    /** 이름 후보를 보여 줄 수 없는 이유 */
    var notice by mutableStateOf<Msg?>(null)
        private set
    val open get() = tags.isNotEmpty() || names.isNotEmpty() || notice != null
    private var onName: (WildcardName) -> Unit = {}
    private var job: Job? = null
    private var onPick: (Tag) -> Unit = {}

    /** 입력이 잠깐 멈추면 [slot]의 후보를 찾는다. 새 후보가 나올 때까지는 앞의 목록을 두어 깜빡이지 않게 한다. */
    fun look(slot: TagSlot?, typed: Boolean, onPick: (Tag) -> Unit) {
        // "고양ㅇ"처럼 조합하다 만 글자는 어느 별명과도 맞지 않는다
        val query = slot?.query?.trimEnd { it in 'ㄱ'..'ㅣ' }.orEmpty()
        if (slot == null || query.isBlank()) return close()
        this.onPick = onPick
        job?.cancel()
        names = emptyList()
        notice = null
        job = scope.launch {
            delay(PAUSE_MILLIS)
            val found = store.search(query)
            // 다 쓴 태그는 더 긴 태그를 찾는 중일 때만 보여 준다. 커서만 옮겼을 때는 방해가 된다.
            val complete = found.any { plain(it.name) == plain(query) }
            if (found.isEmpty() || complete && (!typed || found.size == 1)) {
                tags = emptyMap()
                return@launch
            }
            val kinds = if (query.startsWith("@")) listOf(null) else PAGES
            val now = shown.takeIf { slot.start == word && it in kinds }
            val first = if (now == null) emptyMap() else mapOf(now to store.search(query, now))
            word = slot.start
            pages = kinds
            tags = mapOf<Tag.Kind?, List<Tag>>(null to found) + first
            active = 0
            // 넘겼을 때 바로 보이게 나머지 분류도 찾아 둔다
            for (kind in kinds) if (kind !in tags) tags += kind to store.search(query, kind)
        }
    }

    /** `${` 뒤에 친 [query]로 이름을 찾는다. */
    fun lookName(query: String, onPick: (WildcardName) -> Unit) {
        onName = onPick
        job?.cancel()
        tags = emptyMap()
        job = scope.launch {
            delay(PAUSE_MILLIS)
            val list = wildcards.list()
            names = list.search(query)
            active = 0
            notice = when (list.state) {
                WildcardList.State.NO_USER -> msg(R.string.names_no_user)
                WildcardList.State.BAD_USER, WildcardList.State.NOT_FOUND -> msg(R.string.names_not_found)
                WildcardList.State.OFFLINE -> msg(R.string.wakaaka_offline).takeIf { list.items.isEmpty() }
                WildcardList.State.OK -> null
            }
        }
    }

    /** 위아래로 옮긴다. 끝에서 더 가면 반대쪽 끝이다. */
    fun move(by: Int) {
        val count = if (names.isNotEmpty()) names.size else tags[shown].orEmpty().size
        if (count > 0) active = (active + by).mod(count)
    }

    /** 고를 줄이 없으면 false */
    fun pickActive(): Boolean {
        val name = names.getOrNull(active)
        val tag = tags[shown]?.getOrNull(active)
        if (name != null) pick(name) else pick(tag ?: return false)
        return true
    }

    fun pick(name: WildcardName) {
        close()
        onWildcard(name)
        onName(name)
    }

    fun pick(tag: Tag) {
        close()
        onPick(tag)
    }

    fun close() {
        job?.cancel()
        shown = null
        tags = emptyMap()
        names = emptyList()
        notice = null
    }

    /** 목록을 닫고 태그 자료를 메모리에서 놓는다. 하던 검색이 뒤늦게 다시 읽지 않게 끝난 뒤에 놓는다. */
    fun release() {
        close()
        val last = job
        scope.launch {
            last?.join()
            store.release()
        }
    }

    private fun plain(text: String) = text.trim().removePrefix("@").replace("\\", "").replace('_', ' ').lowercase()

    private companion object {
        const val PAUSE_MILLIS = 150L
        val PAGES = listOf(null, Tag.Kind.GENERAL, Tag.Kind.CHARACTER, Tag.Kind.WORK, Tag.Kind.ARTIST)
    }
}

/** 겹친 쉼표는 하나로 줄이고 끝에 남은 쉼표는 지운다. 태그 사이의 줄바꿈과 나머지 글은 그대로 둔다. 생성을 누를 때만 쓴다 */
fun tidyCommas(text: String) = text.replace(Regex(",(\\s*,)+"), ",").replace(Regex("\\s*,\\s*$"), "")

/**
 * 태그 후보가 나오는 여러 줄 칸. 커서와 한글 조합 상태는 여기에만 있고 밖에는 글만 알린다.
 * [text]는 한 박자 늦게 올 수 있어 바뀌었다는 신호로만 쓰고, 비교는 늘 최신인 [latest]와 한다.
 * [text]와 바로 비교하면, 늦게 온 글이 방금 친 글자를 지우고 한글 조합을 끊을 수 있다.
 * [popup]은 후보가 있을 때 칸 바로 아래에 띄운다.
 */
@Composable
fun PromptField(
    text: String, latest: () -> String, onChange: (String) -> Unit, suggestions: TagSuggestions,
    tag: String, name: String, typing: Boolean, hint: String? = null, lines: Int = 1, popup: (@Composable () -> Unit)? = null,
) {
    val keyboard = hasKeyboard()
    var width by remember { mutableIntStateOf(0) }
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(text) {
        val now = latest()
        if (now != value.text) {
            // 쉼표만 정리된 것이면 쓰던 자리를 지킨다
            value = TextFieldValue(now, TextRange(if (now == tidyCommas(value.text)) value.selection.end.coerceAtMost(now.length) else now.length))
            if (focused) suggestions.close()
        }
    }
    Box { // 후보 목록은 이 상자의 아래에 붙는다
        if (popup != null && focused && suggestions.open) {
            // 초점을 가져가지 않아 이어서 칠 수 있다
            Popup(remember { BelowField() }, suggestions::close, PopupProperties(focusable = false)) {
                Surface(
                    Modifier.width(with(LocalDensity.current) { width.toDp() }), MaterialTheme.shapes.small, shadowElevation = 8.dp,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) { popup() }
            }
        }
        OutlinedTextField(
            value,
            { next ->
                val typed = next.text != value.text
                val moved = next.selection != value.selection
                value = next
                if (typed) onChange(next.text)
                if (typed || moved) {
                    val at = next.selection.start.takeIf { next.selection.collapsed }
                    val ref = at?.let { RefSlot.at(next.text, it) }
                    val slot = if (ref == null) at?.let { TagSlot.at(next.text, it) } else null
                    fun put(result: Pair<String, Int>) {
                        value = TextFieldValue(result.first, TextRange(result.second))
                        onChange(result.first)
                    }
                    if (ref != null) suggestions.lookName(ref.query) { put(RefSlot.put(next.text, ref, it)) }
                    else suggestions.look(slot, typed) { put(TagSlot.put(next.text, slot!!, it)) }
                }
            },
            Modifier.fillMaxWidth().onSizeChanged { width = it.width }.onPreviewKeyEvent { keyboard && suggestions.open && suggestions.onKey(it) }.onFocusChanged {
                if (focused && !it.isFocused) suggestions.close()
                focused = it.isFocused
            }.testTag(tag).semantics { contentDescription = name },
            placeholder = hint?.let { { Text(it) } },
            minLines = if (lines > 1) lines else if (typing && focused) 4 else 1, maxLines = 8,
            shape = MaterialTheme.shapes.small,
            colors = fieldColors(),
        )
    }
}

/** 후보가 있을 때의 물리 키보드. 웹 아니마와 같다: 위아래로 옮기고 Enter나 Tab으로 고른다. 한글을 조합하는 중의 키는 키보드 앱이 먼저 받는다. */
private fun TagSuggestions.onKey(event: KeyEvent): Boolean {
    val plain = !event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed && !event.isMetaPressed
    if (!plain || event.type != KeyEventType.KeyDown) return false
    when (event.key) {
        Key.DirectionDown -> move(1)
        Key.DirectionUp -> move(-1)
        Key.Enter, Key.NumPadEnter, Key.Tab -> return pickActive()
        else -> return false
    }
    return true
}

/** 칸 바로 아래. 자리가 모자라면 위로 간다. */
private class BelowField : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val fits = anchorBounds.bottom + popupContentSize.height <= windowSize.height
        val top = anchorBounds.top - popupContentSize.height
        return IntOffset(anchorBounds.left, if (fits || top < 0) anchorBounds.bottom else top)
    }
}

/** 생성 단추 바로 위, 키보드와 쓰는 칸 사이에 놓인다. 마지막 줄을 반만 보여 더 있다는 것을 알린다. 태그는 옆으로 밀어 분류별로 본다. */
@Composable
fun TagList(suggestions: TagSuggestions, onSettings: () -> Unit, popup: Boolean = false) {
    val names = suggestions.names
    // 화면이 낮거나 글자가 크면 쓰던 줄이 가려지지 않게 한 줄 줄인다
    val rows = (if (LocalConfiguration.current.run { screenHeightDp / fontScale } < 700) 2.5f else 3.5f) + if (popup) 2 else 0
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.testTag("tags")) {
            if (!popup) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            suggestions.notice?.let {
                Text(
                    it.text(), Modifier.fillMaxWidth().clickable { suggestions.close(); onSettings() }.heightIn(min = ROW).padding(horizontal = 16.dp, vertical = 14.dp)
                        .testTag("wildcardNotice"),
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall,
                )
            }
            if (suggestions.tags.isNotEmpty()) key(suggestions.word) { TagPages(suggestions, rows) }
            if (names.isNotEmpty()) key(names) { // 새 후보는 맨 위부터
                val active = suggestions.activeRow()
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = ROW * rows), rememberListAt(active)) {
                    itemsIndexed(names) { i, it -> SuggestionRow(it.name, "", stringResource(R.string.tag_wildcard), i == active) { suggestions.pick(it) } }
                }
            }
        }
    }
}

@Composable
private fun TagPages(suggestions: TagSuggestions, rows: Float) {
    val pages = suggestions.pages
    val latest by rememberUpdatedState(pages)
    val pager = remember { PagerState { latest.size } }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager) { snapshotFlow { latest.getOrNull(pager.currentPage) }.collect { suggestions.shown = it } }
    if (pages.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp).selectableGroup()) {
        pages.forEachIndexed { i, kind -> KindTab(kind, i == pager.currentPage) { scope.launch { pager.animateScrollToPage(i) } } }
    }
    val aliases = stringResource(R.string.language) == "ko" // 영어 화면에서는 한글 별명 대신 영어 뜻을 보인다
    // 후보가 적은 분류로 넘겨도 높이가 흔들리지 않게 전체의 높이를 지킨다
    val height = ROW * minOf(rows, suggestions.tags[null].orEmpty().size.toFloat())
    HorizontalPager(pager, Modifier.fillMaxWidth().heightIn(height, ROW * rows), verticalAlignment = Alignment.Top) { page ->
        val kind = pages.getOrNull(page)
        val tags = suggestions.tags[kind] ?: return@HorizontalPager
        if (tags.isEmpty()) return@HorizontalPager Text(
            stringResource(R.string.tag_none), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        )
        key(tags) { // 새 후보는 맨 위부터
            val active = if (page == pager.currentPage) suggestions.activeRow() else null
            LazyColumn(Modifier.fillMaxWidth().testTag("tags:${kind ?: "ALL"}"), rememberListAt(active)) {
                itemsIndexed(tags) { i, it ->
                    val detail = if (aliases) it.keywords.joinToString(", ") else ""
                    SuggestionRow(it.name, detail, "${stringResource(it.kind.label)} ${countText(it.count)}", i == active, if (aliases) "" else it.meaning) { suggestions.pick(it) }
                }
            }
        }
    }
}

/** 분류 이름. 글자가 커서 다 들어가지 않으면 옆으로 밀리고, 고른 것이 보이게 따라간다. */
@Composable
private fun KindTab(kind: Tag.Kind?, on: Boolean, onSelect: () -> Unit) {
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(on) { if (on) view.bringIntoView() }
    val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        stringResource(kind?.label ?: R.string.tag_all),
        Modifier.bringIntoViewRequester(view).selectable(on, role = Role.Tab, onClick = onSelect).testTag("kind:${kind ?: "ALL"}")
            .drawBehind { if (on) drawRect(color, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }
            .heightIn(min = 44.dp).wrapContentHeight().padding(horizontal = 12.dp),
        color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1,
    )
}

/** 손으로 누를 때는 고른 줄을 표시하지 않는다. */
@Composable
private fun TagSuggestions.activeRow(): Int? = if (hasKeyboard()) active else null

/** [active]번째 줄이 늘 다 보이는 목록 */
@Composable
private fun rememberListAt(active: Int?): LazyListState {
    val state = rememberLazyListState()
    LaunchedEffect(active) {
        val info = state.layoutInfo
        val row = info.visibleItemsInfo.find { it.index == active }
        when {
            active == null || info.totalItemsCount == 0 -> Unit
            row == null -> state.scrollToItem(active)
            row.offset < 0 -> state.scrollBy(row.offset.toFloat())
            row.offset + row.size > info.viewportEndOffset -> state.scrollBy((row.offset + row.size - info.viewportEndOffset).toFloat())
        }
    }
    return state
}

@Composable
private fun SuggestionRow(name: String, detail: String, side: String, on: Boolean, meaning: String = "", onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth().then(if (on) Modifier.background(MaterialTheme.colorScheme.primaryContainer).semantics { selected = true } else Modifier)
            .clickable(onClick = onClick).heightIn(min = ROW).padding(horizontal = 16.dp, vertical = if (meaning.isEmpty()) 6.dp else 4.dp).testTag("tag"),
        Arrangement.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    append(name)
                    if (detail.isNotEmpty()) withStyle(SpanStyle(color = muted)) { append("  $detail") }
                },
                Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(side, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
        if (meaning.isNotEmpty()) Text(meaning, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 6.4M, 12.3k, 870 */
fun countText(count: Int): String = when {
    count >= 999_950 -> String.format(Locale.ROOT, "%.1fM", count / 1e6)
    count >= 1000 -> String.format(Locale.ROOT, "%.1fk", count / 1e3)
    else -> count.toString()
}

private val ROW = 48.dp
