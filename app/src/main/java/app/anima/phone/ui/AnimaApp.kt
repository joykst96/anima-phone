package app.anima.phone.ui

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.anima.phone.R
import app.anima.phone.gen.GenState
import kotlinx.coroutines.flow.collectLatest

/** 만들기 → 이전 결과 → 한 장 보기, 만들기 → 라이선스 → 전문, 만들기 → 설정 */
@Composable
fun AnimaApp(vm: MainViewModel = viewModel { MainViewModel(checkNotNull(this[APPLICATION_KEY])) }) {
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var licenseFile by rememberSaveable { mutableStateOf<String?>(null) }
    val entries by vm.history.collectAsStateWithLifecycle()
    val open = openId?.let { id -> entries.find { it.id == id } }
    // 한 장을 보고 돌아와도 목록이 그 자리에 있게 여기서 들고 있는다. 이전 결과를 나가면 버려서, 새로 열면 최근 것부터 보인다.
    val grid = if (showHistory) rememberLazyGridState() else null
    val closeDetail = {
        // 옆으로 넘겨 목록에 안 보이던 그림까지 갔으면 그 그림이 보이게 한다.
        val index = entries.indexOfFirst { it.id == openId }
        if (grid != null && index >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.key == openId }) grid.requestScrollToItem(index)
        openId = null
    }
    val snackbar = remember { SnackbarHostState() }

    // 그리는 중에 화면이 꺼지면 시스템이 앱을 종료한다. 이전 결과를 보고 있을 때도 켜 둔다.
    val view = LocalView.current
    val generating = vm.generation.collectAsStateWithLifecycle().value is GenState.Running
    DisposableEffect(view, generating) {
        view.keepScreenOn = generating
        onDispose { view.keepScreenOn = false }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        vm.suggestions.release()
        vm.keepPainted()
    }
    val resources = LocalResources.current
    LaunchedEffect(vm, resources) {
        vm.messages.collectLatest { snackbar.showSnackbar(it.get(resources)) } // 새 알림이 오면 앞의 것은 바로 내린다
    }
    // 앱을 벗어나면 그리다 종료될 수 있으니, 첫 번째 뒤로 가기는 알리기만 하고 그 글이 떠 있는 동안 또 누르면 내보낸다.
    val warned = snackbar.currentSnackbarData?.visuals?.message == stringResource(R.string.said_leaving)
    BackHandler(generating && !warned, vm::warnLeaving)
    val draft by vm.draft.collectAsStateWithLifecycle()
    val adding by vm.adding.collectAsStateWithLifecycle()
    BackHandler(adding) { vm.setAdding(false) }
    val editor by vm.editor.collectAsStateWithLifecycle()
    BackHandler(editor != null, vm::closeEditor)
    val posing by vm.posing.collectAsStateWithLifecycle()
    BackHandler(posing != null, vm::leavePose)
    // 나중에 적은 것이 먼저 받는다. 이전 결과나 라이선스에서 돌아오는 뒤로 가기는 그리는 중에도 막지 않는다.
    BackHandler(open != null || showHistory) { if (open != null) closeDetail() else showHistory = false }
    val leaveLicense = { if (licenseFile != null) licenseFile = null else showLicenses = false }
    BackHandler(showLicenses, leaveLicense)
    BackHandler(showSettings) { showSettings = false }

    // Esc는 후보 목록을 닫거나 앞 화면으로 돌아간다. 첫 화면에서는 앱을 나가지 않는다.
    val back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val inside = open != null || showHistory || showLicenses || showSettings || adding || editor != null || posing != null
    OnKey {
        val mine = it.keyCode == KeyEvent.KEYCODE_ESCAPE && (vm.suggestions.open || inside)
        if (mine && it.first) if (vm.suggestions.open) vm.suggestions.close() else back?.onBackPressed()
        mine
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.padding(bottom = coveredBelow())) {
            when {
                open != null -> DetailScreen(
                    vm, entries, open, onShow = { openId = it.id },
                    onBack = closeDetail, onLeave = { openId = null; showHistory = false },
                )
                showLicenses -> LicenseScreens(vm, licenseFile, onOpen = { licenseFile = it }, onBack = leaveLicense)
                showSettings -> SettingsScreen(vm) { showSettings = false }
                grid != null -> HistoryScreen(vm, grid, onBack = { showHistory = false }, onOpen = { openId = it.id })
                editor != null && draft.inpaint != null && !isWide() -> InpaintScreen(vm, editor!!, draft.inpaint!!)
                posing != null && !isWide() -> PoseScreen(vm, posing!!)
                else -> MainScreen(
                    vm, onHistory = { showHistory = true }, onSettings = { showSettings = true }, onLicenses = { showLicenses = true },
                    onOpen = { openId = it.id },
                )
            }
            DiscardDialog(vm)
            // 아래 생성 단추를 가리지 않는 높이. 넓은 창에서는 단추가 있는 왼쪽 열을 비켜 간다
            val side = if (isWide()) SIDE_WIDTH else 0.dp
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(start = side).navigationBarsPadding().padding(bottom = 84.dp))
        }
    }
}

/** 칠한 것이 사라지는 일은 물어보고 한다. */
@Composable
private fun DiscardDialog(vm: MainViewModel) {
    val asking by vm.discarding.collectAsStateWithLifecycle()
    if (asking == null) return
    AlertDialog(
        onDismissRequest = { vm.answerDiscard(false) },
        title = { Text(stringResource(R.string.discard_ask)) },
        text = { Text(stringResource(R.string.discard_text)) },
        confirmButton = { TextButton({ vm.answerDiscard(true) }) { Text(stringResource(R.string.discard), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ vm.answerDiscard(false) }) { Text(stringResource(R.string.keep)) } },
    )
}
