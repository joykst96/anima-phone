package app.anima.phone.ui

import android.content.ActivityNotFoundException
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.anima.phone.wildcard.WildcardList
import app.anima.phone.wildcard.Wildcards
import kotlinx.coroutines.delay

/** 그림마다 바꾸지 않는 것은 만들기 화면 대신 여기에 둔다. */
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar("설정", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp)) {
            SettingTitle("와카아카 와일드카드", Modifier.padding(top = 12.dp))
            Note("와카아카에 만들어 둔 와일드카드를 프롬프트에서 \${이름}으로 불러 씁니다. 공개된 것만 읽으므로 로그인하지 않습니다.")
            WakaakaUser(vm)
            TextAction("와카아카 열기", {
                val intent = vm.linkIntent(Wildcards.SITE)
                if (intent != null) try {
                    context.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    vm.linkFailed(Wildcards.SITE)
                }
            })
            RowDivider()
            SettingTitle("프롬프트에 쓰는 법", Modifier.padding(top = 14.dp, bottom = 4.dp))
            Usage("{smile|frown}", "생성할 때마다 하나를 고릅니다.")
            Usage("{3*smile|frown}", "smile을 세 배 자주 고릅니다.")
            Usage("\${이름}", "와일드카드에서 하나를 가져옵니다. \${까지 치면 이름 목록이 나옵니다.")
            Usage("# 메모", "#으로 시작하는 줄은 그림에 쓰지 않습니다.")
            Usage("\\{ \\} \\#", "문법이 아니라 글자로 쓸 때 앞에 \\를 붙입니다.")
            Note("시드를 고정하면 같은 조합이 나옵니다. 프롬프트는 폰 안에서만 펼치고, 와카아카에는 유저 아이디와 와일드카드 ID만 보냅니다.")
            Spacer(Modifier.height(24.dp))
        }
    }
}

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
    OutlinedTextField(
        user, { user = it.trim(); vm.wakaakaUser = user },
        Modifier.fillMaxWidth().padding(top = 8.dp).testTag("wakaakaUser").semantics { contentDescription = "와카아카 유저 아이디" },
        placeholder = { Text("유저 아이디") }, singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        shape = MaterialTheme.shapes.small, colors = fieldColors(),
    )
    val now = list
    val (text, bad) = when (now?.state) {
        null -> "확인하는 중" to false
        WildcardList.State.NO_USER -> "아이디를 넣으면 그 유저의 와일드카드를 이름으로 쓸 수 있습니다." to false
        WildcardList.State.BAD_USER -> "유저 아이디는 영문, 숫자, _, -로 된 3~32자입니다." to true
        WildcardList.State.NOT_FOUND -> "와카아카에 그런 유저가 없습니다." to true
        WildcardList.State.OK -> (if (now.items.isEmpty()) "아직 만든 와일드카드가 없습니다." else "와일드카드 ${now.items.size}개를 쓸 수 있습니다.") to false
        WildcardList.State.OFFLINE ->
            ("와카아카 서버에 연결할 수 없습니다." + if (now.items.isEmpty()) "" else " 전에 받은 목록 ${now.items.size}개를 씁니다.") to true
    }
    Note(text, Modifier.testTag("wakaakaStatus"), bad)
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
