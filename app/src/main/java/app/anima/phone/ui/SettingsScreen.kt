package app.anima.phone.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.anima.phone.R
import app.anima.phone.counted
import app.anima.phone.data.UpdateCheck
import app.anima.phone.msg
import app.anima.phone.sentences
import app.anima.phone.text
import app.anima.phone.wildcard.WildcardList
import app.anima.phone.wildcard.Wildcards
import kotlinx.coroutines.delay

/** 그림마다 바꾸지 않는 것은 만들기 화면 대신 여기에 둔다. */
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar(stringResource(R.string.settings), onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).pageWidth()) {
            SettingRow(stringResource(R.string.language_title)) {
                RowValue(stringResource(R.string.language_name))
                TextAction(stringResource(R.string.language_change), { vm.languageIntent()?.let { openLanguage(context, it) } }, Modifier.testTag("language"))
            }
            Version(vm)
            SettingTitle(stringResource(R.string.wildcards), Modifier.padding(top = 12.dp))
            Note(stringResource(R.string.wildcards_note))
            WakaakaUser(vm)
            TextAction(stringResource(R.string.wakaaka_open), { openLink(context, vm, Wildcards.SITE) })
            RowDivider()
            SettingTitle(stringResource(R.string.usage), Modifier.padding(top = 14.dp, bottom = 4.dp))
            Usage("{smile|frown}", stringResource(R.string.usage_choice))
            Usage("{3*smile|frown}", stringResource(R.string.usage_weight))
            Usage(stringResource(R.string.usage_name_example), stringResource(R.string.usage_name))
            Usage(stringResource(R.string.usage_note_example), stringResource(R.string.usage_note))
            Usage("\\{ \\} \\#", stringResource(R.string.usage_escape))
            Note(stringResource(R.string.usage_seed))
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 앱마다 언어를 고르는 시스템 화면이 없는 기기에서는 앱 정보를 연다. */
private fun openLanguage(context: Context, intent: Intent) = try {
    context.startActivity(intent)
} catch (_: ActivityNotFoundException) {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.data))
}

internal fun openLink(context: Context, vm: MainViewModel, url: String) {
    val intent = vm.linkIntent(url) ?: return
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        vm.linkFailed(url)
    }
}

/** 새 버전은 누를 때만 확인한다. 받아서 설치하는 일은 브라우저에 맡긴다. */
@Composable
private fun Version(vm: MainViewModel) {
    val context = LocalContext.current
    val state by vm.update.collectAsStateWithLifecycle()
    SettingRow(stringResource(R.string.version_title), below = {
        when (val now = state) {
            null, UpdateCheck.State.Checking -> {}
            UpdateCheck.State.Latest -> VersionNote(stringResource(R.string.version_latest))
            UpdateCheck.State.Failed -> VersionNote(stringResource(R.string.version_failed), bad = true)
            is UpdateCheck.State.Newer -> {
                VersionNote(stringResource(R.string.version_newer, now.version))
                TextAction(stringResource(R.string.version_open), { openLink(context, vm, UpdateCheck.PAGE) }, Modifier.testTag("openRelease"))
            }
        }
    }) {
        RowValue(vm.version, Modifier.testTag("version"))
        TextAction(stringResource(if (state == UpdateCheck.State.Checking) R.string.version_checking else R.string.version_check), vm::checkUpdate, Modifier.testTag("checkUpdate"))
    }
}

@Composable
private fun VersionNote(text: String, bad: Boolean = false) = Note(text, Modifier.testTag("versionStatus").padding(bottom = 10.dp), bad)

@Composable
private fun WakaakaUser(vm: MainViewModel) {
    val focus = LocalFocusManager.current
    var user by remember { mutableStateOf(vm.wakaakaUser) }
    var list by remember { mutableStateOf<WildcardList?>(null) }
    LaunchedEffect(user) {
        list = null
        if (user.isNotEmpty()) delay(PAUSE_MILLIS) // 치는 도중의 아이디로 서버를 부르지 않는다
        list = vm.wildcardList(fresh = true)
    }
    val name = stringResource(R.string.wakaaka_user)
    OutlinedTextField(
        user, { user = it.trim(); vm.wakaakaUser = user },
        Modifier.fillMaxWidth().padding(top = 8.dp).testTag("wakaakaUser").semantics { contentDescription = name },
        placeholder = { Text(stringResource(R.string.wakaaka_user_hint)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        shape = MaterialTheme.shapes.small, colors = fieldColors(),
    )
    val now = list
    val (text, bad) = when (now?.state) {
        null -> msg(R.string.wakaaka_checking) to false
        WildcardList.State.NO_USER -> msg(R.string.wakaaka_no_user) to false
        WildcardList.State.BAD_USER -> msg(R.string.wakaaka_bad_user) to true
        WildcardList.State.NOT_FOUND -> msg(R.string.wakaaka_not_found) to true
        WildcardList.State.OK -> (if (now.items.isEmpty()) msg(R.string.wakaaka_empty) else counted(R.plurals.wakaaka_count, now.items.size)) to false
        WildcardList.State.OFFLINE ->
            sentences(msg(R.string.wakaaka_offline), if (now.items.isEmpty()) null else counted(R.plurals.wakaaka_kept, now.items.size)) to true
    }
    Note(text.text(), Modifier.testTag("wakaakaStatus"), bad)
}

@Composable
private fun Usage(example: String, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), Arrangement.spacedBy(12.dp)) {
        Text(example, Modifier.width(132.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier, bad: Boolean = false) = Text(
    text, modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
    color = if (bad) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
)

private const val PAUSE_MILLIS = 800L
