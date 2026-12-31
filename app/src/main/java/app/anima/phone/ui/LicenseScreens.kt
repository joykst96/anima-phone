package app.anima.phone.ui

import android.content.ActivityNotFoundException
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.anima.phone.R
import app.anima.phone.data.Credit
import app.anima.phone.data.Licenses

/** [file]이 있으면 그 전문, 없으면 목록. 전문을 보고 돌아와도 목록에서 보던 자리가 남게 한곳에서 다룬다. */
@Composable
fun LicenseScreens(vm: MainViewModel, file: String?, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val language = stringResource(R.string.language)
    val licenses by produceState<Licenses?>(null, language) { value = vm.licenses.load(language) }
    val list = rememberLazyListState()
    if (file == null) LicenseList(vm, licenses, list, onOpen, onBack)
    else LicenseText(vm, file, licenses?.titles?.get(file).orEmpty(), onBack)
}

@Composable
private fun LicenseList(vm: MainViewModel, licenses: Licenses?, state: LazyListState, onOpen: (String) -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopBar(stringResource(R.string.licenses), onBack)
        if (licenses == null) return
        LazyColumn(Modifier.testTag("licenses"), state, contentPadding = pagePadding()) {
            item {
                Text(licenses.summary)
                Text(licenses.credit, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
            }
            item { Notice(licenses.noticeTitle, licenses.notice) }
            credits(vm, R.string.credits_models, licenses.models, licenses.titles, onOpen)
            credits(vm, R.string.credits_software, licenses.software, licenses.titles, onOpen)
            credits(vm, R.string.credits_thanks, licenses.thanks, licenses.titles, onOpen)
        }
    }
}

@Composable
private fun Notice(title: String, text: String) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    SettingTitle(title, Modifier.padding(top = 18.dp, bottom = 6.dp))
    SelectionContainer {
        Text(
            text,
            Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainerLowest).border(1.dp, colors.outline, shape)
                .padding(12.dp, 11.dp).testTag("notice"),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun LazyListScope.credits(vm: MainViewModel, @StringRes title: Int, credits: List<Credit>, titles: Map<String, String>, onOpen: (String) -> Unit) {
    item {
        Text(stringResource(title), Modifier.padding(top = 26.dp, bottom = 2.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    }
    items(credits) { CreditItem(vm, it, titles, onOpen) }
}

@Composable
private fun CreditItem(vm: MainViewModel, credit: Credit, titles: Map<String, String>, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.testTag("credit:${credit.name}")) {
        Column(Modifier.padding(top = 14.dp), Arrangement.spacedBy(3.dp)) {
            SettingTitle(credit.name)
            Small(stringResource(R.string.credit_by, credit.by))
            if (credit.license.isNotEmpty()) Small(stringResource(R.string.credit_license, credit.license))
            if (credit.change.isNotEmpty()) Small(stringResource(R.string.credit_change, credit.change))
            if (credit.text.isNotEmpty()) Small(credit.text)
        }
        credit.files.forEach { file -> TextAction(stringResource(R.string.credit_text, titles[file] ?: file), { onOpen(file) }) }
        TextAction(stringResource(R.string.credit_open), {
            val intent = vm.linkIntent(credit.url)
            if (intent != null) try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                vm.linkFailed(credit.url)
            }
        })
        RowDivider()
    }
}

@Composable
private fun Small(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun LicenseText(vm: MainViewModel, file: String, title: String, onBack: () -> Unit) {
    val paragraphs by produceState(emptyList<String>(), file) { value = vm.licenses.paragraphs(file) }
    Column(Modifier.fillMaxSize()) {
        TopBar(title, onBack)
        LazyColumn(Modifier.fillMaxSize().testTag("licenseText"), contentPadding = pagePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(paragraphs) { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) } }
        }
    }
}

@Composable
private fun pagePadding(): PaddingValues {
    val side = maxOf(16.dp, (LocalConfiguration.current.screenWidthDp.dp - PAGE_WIDTH) / 2)
    return PaddingValues(side, 4.dp, side, 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
}
