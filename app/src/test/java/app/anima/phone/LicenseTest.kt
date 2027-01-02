package app.anima.phone

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.FakeScenario
import app.anima.phone.data.LicenseStore
import app.anima.phone.data.Licenses
import app.anima.phone.gen.GenState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 고지 자료(assets/licenses)가 빠짐없이 맞물리는지 */
@RunWith(RobolectricTestRunner::class)
class LicenseAssetTest {
    private val assets = ApplicationProvider.getApplicationContext<android.content.Context>().assets
    private val store = LicenseStore(assets)
    private val licenses: Licenses = runBlocking { store.load("ko") }
    private val present = assets.list("licenses")!!.toSet() - setOf("index.json", "index.en.json")

    @Test fun `가리키는 파일이 모두 있고 제목이 있다`() {
        val credits = licenses.models + licenses.software + licenses.thanks
        val used = credits.flatMap { it.files }.toSet() + "notice.txt"
        assertEquals("쓰는 파일 = 들어 있는 파일", present, used)
        assertEquals("제목이 있는 파일", present, licenses.titles.keys)
        assertTrue(licenses.titles.values.all { it.isNotBlank() })
        assertTrue((licenses.models + licenses.software).all { it.files.isNotEmpty() && it.license.isNotBlank() })
        assertTrue(credits.all { it.name.isNotBlank() && it.by.isNotBlank() && it.url.startsWith("https://") })
        assertTrue(licenses.summary.isNotBlank() && licenses.credit == "Built on NVIDIA Cosmos")
    }

    @Test fun `나누고 이어 붙여도 빠지거나 바뀌는 낱말이 없다`() = runBlocking {
        for (file in present) {
            val parts = store.paragraphs(file)
            assertEquals(file, words(original(file)), parts.flatMap(::words))
            assertTrue("$file: 한 덩어리가 너무 크다", parts.all { it.lines().size <= 40 })
        }
        assertEquals(words(original("notice.txt")), words(licenses.notice))
        assertTrue("따로 선 표시는 붙이지 않는다", "Built on NVIDIA Cosmos" in licenses.notice.lines())
        val copyrights = { text: String -> text.lines().count { it.trimStart().startsWith("Copyright") } }
        for (file in present) assertEquals(file, copyrights(original(file)), store.paragraphs(file).sumOf(copyrights))
    }

    @Test fun `영어 목록은 글만 다르고 가리키는 것은 같다`() {
        val english = runBlocking { store.load("en") }
        fun Licenses.links() = (models + software + thanks).map { it.url to it.files }
        assertEquals(licenses.links(), english.links())
        assertEquals(licenses.notice, english.notice)
        assertEquals(licenses.titles.keys, english.titles.keys)
        val changed = { l: Licenses -> (l.models + l.software).map { it.license.isEmpty() to it.change.isEmpty() } }
        assertEquals("빠진 글이 없다", changed(licenses), changed(english))
        assertFalse("$english", Regex("[가-힣]").containsMatchIn(english.toString()))
    }

    private fun original(file: String) = assets.open("licenses/$file").bufferedReader().readText()
    private fun words(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
}

/** 라이선스 화면 */
class LicenseScreenTest : AppTest() {
    private fun openLicenses() {
        compose.onNodeWithTag("openLicenses").performClick()
        waitFor("라이선스 화면") { showsTag("notice") }
    }

    private fun back() {
        activity.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    private fun tap(credit: String, text: String) {
        val item = hasText(text) and hasAnyAncestor(hasTestTag("credit:$credit"))
        compose.onNodeWithTag("licenses").performScrollToNode(hasTestTag("credit:$credit"))
        compose.onNodeWithTag("licenses").performScrollToNode(item)
        compose.onNodeWithTag("licenses").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 200f) } // 맨 아래에 걸치면 떠 있는 알림에 가린다
        settle()
        compose.onNode(item).performClick()
        settle()
    }

    @Test fun `모델이 없어도 열리고 고지 전문이 접히지 않고 보인다`() {
        choose(FakeScenario.MODEL_MISSING)
        openLicenses()
        assertTrue(shows("비공식 앱입니다") && shows("Built on NVIDIA Cosmos"))
        compose.onNodeWithTag("notice").assertTextContains(runBlocking { app.licenses.load("ko") }.notice)
        screenshot(activity, "30_licenses")
        for (name in listOf("Anima base v1.0", "SnapRef v3", "ONNX Runtime", "Qualcomm AI Engine Direct", "NegPiP")) {
            compose.onNodeWithTag("licenses").performScrollToNode(hasTestTag("credit:$name"))
            if (name == "SnapRef v3") { settle(); screenshot(activity, "31_licenses_models") }
        }
        settle()
        screenshot(activity, "32_licenses_end")
        assertTrue(shows("부정 프롬프트 방식의 아이디어"))
    }

    @Test fun `전문에서 뒤로 가면 보던 자리로, 또 가면 원래 화면으로`() {
        openLicenses()
        tap("SnapRef v3", "Apache License 2.0 전문")
        waitFor("전문") { shows("TERMS AND CONDITIONS") }
        assertTrue(shows("Apache License 2.0"))
        screenshot(activity, "33_license_text")
        back()
        assertTrue("보던 자리", showsTag("credit:SnapRef v3"))
        back()
        assertFalse(showsTag("licenses"))
        assertTrue(showsTag("generate"))

        // 화면의 뒤로 단추도 같다
        openLicenses()
        tap("Anima base v1.0", "NVIDIA Open Model License Agreement 전문")
        waitFor("전문") { showsTag("licenseText") }
        compose.onNodeWithContentDescription("뒤로").performClick()
        settle()
        assertTrue(showsTag("licenses"))
        compose.onNodeWithContentDescription("뒤로").performClick()
        settle()
        assertTrue(showsTag("generate"))
    }

    @Test fun `가장 긴 전문도 보이는 만큼만 그리고 끝까지 간다`() {
        openLicenses()
        tap("ONNX Runtime", "ONNX Runtime Third Party Notices 전문")
        val parts = runBlocking { app.licenses.paragraphs("onnxruntime-third-party.txt") }
        assertTrue(parts.size > 500)
        waitFor("첫 문단") { shows(parts.first()) }
        val drawn = compose.onAllNodes(hasAnyAncestor(hasTestTag("licenseText")) and hasText("", substring = true)).fetchSemanticsNodes().size
        assertTrue("한꺼번에 다 그리지 않는다: $drawn", drawn in 1..60)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(parts.lastIndex)
        settle()
        assertTrue(shows(parts.last()))
    }

    @Test fun `그리는 중에도 열리고 뒤로 가기는 막지 않고 링크만 막는다`() {
        fun keepsOn(v: android.view.View = activity.window.decorView): Boolean =
            v.keepScreenOn || v is android.view.ViewGroup && (0 until v.childCount).any { keepsOn(v.getChildAt(it)) }
        while (shadowOf(activity).nextStartedActivity != null) Unit
        startGenerating()
        openLicenses()
        assertTrue("화면은 계속 켜 둔다", keepsOn())
        tap("Anima base v1.0", "출처 열기")
        assertEquals(null, shadowOf(activity).nextStartedActivity)
        assertTrue(shows("그리는 중에는 링크를 열 수 없습니다"))
        tap("Anima base v1.0", "NVIDIA Open Model License Agreement 전문")
        waitFor("전문") { showsTag("licenseText") }
        back()
        back()
        assertTrue("바로 돌아온다", showsTag("progress"))
        assertFalse(shows("나가려면 한 번 더 누르세요"))
        assertTrue(app.controller.active)

        waitFor("완성") { app.controller.state.value is GenState.Done }
        openLicenses()
        tap("Anima base v1.0", "출처 열기")
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW to "https://huggingface.co/circlestone-labs/Anima", started.action to started.dataString)
    }

    @Test @Config(qualifiers = "ko-w360dp-h780dp-night") fun `좁고 어두운 화면`() {
        openLicenses()
        screenshot(activity, "34_licenses_360dp_dark")
        back()
        choose(FakeScenario.UNSUPPORTED_DEVICE)
        screenshot(activity, "35_topbar_360dp")
    }
}
