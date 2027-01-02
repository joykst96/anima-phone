package app.anima.phone

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.Names
import app.anima.phone.data.UpdateCheck
import app.anima.phone.gen.Connection
import app.anima.phone.gen.GenState
import app.anima.phone.gen.GenerationService
import app.anima.phone.gen.ImportState
import app.anima.phone.ui.MainViewModel
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

private val HANGUL = Regex("[ㄱ-ㅣ가-힣]")

/** 영어로 쓸 때 한글이 남거나 글이 잘리지 않는지. 좁은 폰(360dp)에서 본다. */
@Config(qualifiers = "en-w360dp-h780dp-xhdpi")
class EnglishTest : AppTest() {
    private val server = FakeWakaaka(mutableMapOf(FakeWakaaka.HAIR to listOf("red hair")), linkedMapOf("Hair color" to FakeWakaaka.HAIR)).also { TestApplication.wakaaka = it.url; TestApplication.releases = it.url }
    private val seen = mutableSetOf<String>()

    @After fun close() {
        server.close()
        TestApplication.wakaaka = TestApplication.NOWHERE
        TestApplication.releases = TestApplication.NOWHERE
    }

    /** 화면에 있는 글과 읽어 주는 이름을 모두 모아 본다. 시험용 표시(가짜 백엔드)만 한국어다. */
    private fun check(name: String, shot: Boolean = true) {
        val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
        fun walk(node: SemanticsNode) {
            val c = node.config
            val texts = c.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            if (texts.any { it.startsWith("시험용") }) return
            val labels = listOf(SemanticsActions.OnClick, SemanticsActions.OnLongClick).mapNotNull { c.getOrNull(it)?.label }.filter { it != "시험할 상황 고르기" }
            for (t in texts + c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + labels + listOfNotNull(c.getOrNull(SemanticsProperties.StateDescription))) {
                seen += t
                assertTrue("$name: 한글이 남음: $t", !HANGUL.containsMatchIn(t))
            }
            val layout = mutableListOf<TextLayoutResult>()
            c.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layout)
            for (l in layout) if (l.layoutInput.overflow == TextOverflow.Clip) assertTrue("$name: 글이 잘림: $texts", !cut(l))
            node.children.forEach(::walk)
        }
        roots.forEach(::walk)
        if (shot) screenshot(ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView ?: activity.window.decorView, "en_$name")
    }

    /** 마지막 줄이 글의 끝까지 가지 않거나 폭을 넘었다 */
    private fun cut(l: TextLayoutResult) =
        l.getLineEnd(l.lineCount - 1) < l.layoutInput.text.length || (0 until l.lineCount).any { l.getLineRight(it) - l.getLineLeft(it) > l.size.width + 1 }

    private fun back() {
        activity.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    private fun tap(tag: String) {
        val node = compose.onAllNodesWithTag(tag).onFirst()
        runCatching { node.performScrollTo() } // 스크롤하지 않는 자리도 있다
        node.performClick()
        settle()
    }

    private fun scrollTo(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo()
        settle()
    }

    @Test fun `구도 제어와 인페인트`() {
        compose.onNodeWithTag("prompt").performTextReplacement("1girl")
        compose.onNodeWithTag("pickControl").performScrollTo().performClick()
        settle()
        answerPicker(android.provider.MediaStore.ACTION_PICK_IMAGES, refImage)
        waitFor("크기 조절") { showsTag("resizeFrame") }
        check("resize at once")
        compose.onNodeWithTag("resizeUse").performClick()
        waitFor("미리 보기") { showsTag("controlMap") }
        for (kind in listOf("Grayscale", "Line art", "Depth", "Pose", "As is")) {
            compose.onNodeWithText(kind).performScrollTo().performClick()
            settle()
            compose.onNodeWithTag("clearControl").performScrollTo()
            check("control $kind")
        }
        compose.onNodeWithText("3:2").performScrollTo().performClick()
        settle(1000)
        compose.onNodeWithTag("resize").performScrollTo().performClick()
        settle(1000)
        check("resize dialog")
        compose.onNodeWithText("Cancel").performClick()
        settle()
        compose.onNodeWithTag("sketch").performScrollTo().performClick()
        waitFor("칠하는 화면") { showsTag("paint") }
        check("sketch")
        compose.onNodeWithTag("inpaintDone").performClick()
        waitFor("카드") { showsTag("inpaintCard") }
        check("sketch card")
        compose.onNodeWithTag("leaveInpaint").performScrollTo().performClick()
        settle()
        generateToEnd()
        compose.onNodeWithTag("inpaint").performScrollTo()
        check("result with inpaint")
        compose.onNodeWithTag("inpaint").performClick()
        waitFor("칠하는 화면") { showsTag("paint") }
        for (tool in listOf("Pen", "Eraser", "Mask")) {
            compose.onNode(hasText(tool) and hasAnyAncestor(hasTestTag("tools"))).performClick()
            settle()
            check("tool $tool")
        }
        compose.onNode(hasText("Auto select") and hasAnyAncestor(hasTestTag("tools"))).performClick()
        waitFor("받기") { showsTag("objectDownload") }
        check("object missing")
        compose.onNodeWithTag("objectDownload").performClick()
        waitFor("받는 중") { shows("Downloading the auto select model") }
        check("object downloading")
        waitFor("읽는 중") { shows("Reading the picture") }
        check("object reading")
        waitFor("준비") { shows("Tap a person or object to add") && !shows("Reading") }
        compose.onNodeWithTag("paint").performTouchInput { down(center); up() }
        waitFor("후보") { shows("Match 2 of 3") }
        check("object found")
        compose.onNode(hasText("Mask") and hasAnyAncestor(hasTestTag("tools"))).performClick()
        settle()
        compose.onNodeWithTag("paint").performTouchInput { down(center); moveBy(Offset(60f, 60f)); up() }
        settle()
        compose.onNodeWithTag("inpaintDone").performClick()
        waitFor("카드") { showsTag("inpaintCard") }
        compose.onNodeWithTag("leaveInpaint").performScrollTo()
        check("inpaint card")
        compose.onNodeWithTag("leaveInpaint").performClick()
        settle()
        check("discard")
    }

    @Test fun `포즈 편집`() {
        tap("makePose")
        waitFor("포즈 편집") { showsTag("poseBodyArea") }
        settle(600)
        check("pose body")
        tap("poseAdd")
        check("pose two")
        tap("poseMore")
        check("pose more")
        tap("poseMore")
        compose.onNodeWithText("2D joints").performClick()
        settle()
        check("pose flat")
        compose.onNodeWithTag("poseFlat").performTouchInput { down(center + Offset(0f, -60f)); moveBy(Offset(40f, 0f)); moveBy(Offset(20f, 0f)); up() }
        settle()
        check("pose flat changed")
        tap("poseMore")
        check("pose flat more")
        compose.onNodeWithText("3D body").performClick()
        settle()
        check("pose ask")
    }

    @Test fun `만들기부터 이전 결과까지`() {
        check("01_empty")
        pickReference(0)
        pickReference(1)
        compose.onNodeWithTag("two").performScrollTo()
        check("02_references")
        tap("two")
        check("03_two")
        tap("mode0")
        check("04_modes", shot = false)
        tapText("Style")
        addLora(safetensors("face", 40))
        waitFor("LoRA") { showsTag("lora:face") }
        addLora(safetensors("huge", 128))
        waitFor("쓸 수 없는 LoRA") { shows("Its rank is over the limit of ") }
        compose.onNodeWithTag("lora:huge").performScrollTo()
        check("05_lora")
        compose.onNodeWithText("Fixed").performScrollTo()
        tapText("Fixed")
        tap("count")
        check("06_count", shot = false)
        compose.onNode(hasText("×3") and hasAnyAncestor(isPopup())).performClick()
        settle()
        scrollTo("seed")
        check("07_seed")

        startGenerating()
        check("08_loading")
        waitFor("그리는 중") { shows("Drawing") }
        check("09_drawing")
        tap("addMore")
        check("10_adding")
        tap("generate")
        waitFor("넣음") { shows("Added 3 images to the queue") }
        check("11_queue")
        back()
        waitFor("경고") { shows("Leaving now may stop the image") }
        assertNull("그리는 중에는 언어 화면을 열지 않는다", ViewModelProvider(activity)[MainViewModel::class.java].languageIntent())
        tap("skip")
        tap("cancel")
        check("12_cancelling", shot = false)
        waitFor("멈춤") { app.controller.state.value !is GenState.Running }
        settle()
        check("13_cancelled")

        app.controller.clearWaiting()
        startGenerating()
        waitFor("완성") { app.controller.state.value is GenState.Done && app.history.entries.value.size >= 3 }
        waitFor("결과") { showsTag("result") }
        check("14_result")
        tapText("Save")
        waitFor("저장") { shows("Saved to the Anima album") }
        check("15_saved", shot = false)
        tapText("History")
        waitFor("섬네일") { showsTag("thumb") }
        settle(500)
        check("16_history")
        tapText("Select")
        tapText("Select all")
        check("17_select")
        tap("deletePicked")
        check("18_delete")
        tapText("Keep")
        back()
        tap("thumb")
        waitFor("한 장") { showsTag("detail") }
        check("19_detail")
        assertTrue(shows("Turbo 0.2") && shows("SPEED") && shows("Character"))
        tapText("Use these settings")
        waitFor("불러옴") { shows("Prompt and settings loaded.") }
        check("20_reuse")
    }

    @Test fun `설정과 라이선스와 자동완성`() {
        tap("openSettings")
        waitFor("설정") { shows("Enter an ID to use") }
        check("30_settings")
        for ((answer, text) in listOf("{}" to "Couldn't check.", """{"tag_name":"v0.0"}""" to "You have the latest", """{"tag_name":"v99.0"}""" to "Version 99.0 is out")) {
            server.instead[UpdateCheck.PATH] = 200 to answer
            tap("checkUpdate")
            waitFor(text) { shows(text) }
            check("30_settings_version")
        }
        while (shadowOf(activity).nextStartedActivity != null) Unit
        tap("language")
        shadowOf(activity).nextStartedActivity.let {
            assertEquals(Settings.ACTION_APP_LOCALE_SETTINGS to Uri.parse("package:${app.packageName}"), it.action to it.data)
        }
        for ((user, text) in listOf("a" to "User IDs are", "nobody" to "There is no such user", "mine" to "1 wildcard is available")) {
            compose.onNodeWithTag("wakaakaUser").performScrollTo().performTextReplacement(user)
            compose.mainClock.advanceTimeBy(1000)
            waitFor(text) { shows(text) }
            check("31_$user", shot = false)
        }
        back()
        keyboard(true)
        compose.onNodeWithTag("prompt").performScrollTo().performTextInput("long h")
        settle(500)
        waitFor("후보") { showsTag("tag") }
        check("32_tags")
        assertTrue("영어 뜻", shows("Hair long enough to extend past the shoulders"))
        compose.onNodeWithTag("prompt").performTextReplacement("\${hair")
        settle(500)
        waitFor("이름 후보") { shows("Hair color") }
        check("33_names", shot = false)
        compose.onNodeWithTag("prompt").performTextReplacement("{a|b")
        settle(500)
        assertTrue(shows("Prompt: A { is never closed. To use it as a character, write \\{."))
        check("34_syntax")
        keyboard(false)

        tap("openLicenses")
        waitFor("라이선스") { showsTag("notice") }
        check("35_licenses")
        for (name in listOf("SnapRef v3", "T5 tokenizer", "danbooru-tags-kr (tag suggestion data)", "danbooru-tags-embeddinggemma-2 (English tag meanings)", "NegPiP")) {
            compose.onNodeWithTag("licenses").performScrollToNode(hasTestTag("credit:$name"))
            settle()
            check("36_$name", shot = name == "SnapRef v3")
        }
    }

    @Test fun `모델을 받고 넣고 지우기`() {
        choose(FakeScenario.MODEL_MISSING)
        waitFor("받기") { showsTag("downloadModels") }
        check("40_offer")
        connect(app, Connection.NONE)
        scrollTo("downloadModels")
        tap("downloadModels")
        waitFor("연결 없음") { shows("not connected to the internet") }
        for (by in listOf(Connection.MOBILE, Connection.METERED_WIFI)) {
            connect(app, by)
            tap("downloadModels")
            check("41_$by")
            tapText("Cancel")
        }
        connect(app, Connection.FREE)
        tap("downloadModels")
        waitFor("받는 중") { showsTag("importing") }
        check("42_connecting")
        settle(20_000)
        check("43_downloading")
        assertTrue(shows("MB/s, ~"))
        tapText("Cancel")
        waitFor("멈춤") { shows("Download stopped.") }
        check("44_stopped")
        tap("pickModels")
        answerPicker(Intent.ACTION_OPEN_DOCUMENT_TREE, Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AAnima"))
        waitFor("넣는 중") { showsTag("importing") }
        settle(3000)
        check("45_adding")
        waitFor("다 넣음") { showsTag("imported") }
        check("46_added")
        tapText("OK")
        scrollTo("models")
        check("47_models")
        tap("deleteModel")
        check("48_delete")
        tapText("Keep")
        scrollTo("models")
        tapText("Turbo 1.1 (missing)")
        check("49_other")
        tap("pickModels")
        answerPicker(Intent.ACTION_OPEN_DOCUMENT_TREE, Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AAnima"))
        waitFor("하나는 끝남") { runBlocking { fake.capabilities().models[1].keptBytes } > 0 }
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        waitFor("남은 파일") { shows("Delete leftovers (") }
        scrollTo("deleteModel")
        check("49_leftover")
        tap("deleteModel")
        check("49_leftover_ask")
    }

    @Test @Config(fontScale = 1.3f) fun `글자를 키워도 고르는 칸이 잘리지 않는다`() {
        scrollTo("models")
        check("60_large_font")
    }

    @Test fun `기기와 모델의 문제`() {
        for (s in listOf(FakeScenario.UNSUPPORTED_DEVICE, FakeScenario.NO_DOWNLOAD, FakeScenario.NO_EXTRAS)) {
            choose(s)
            settle(500)
            check("50_$s")
        }
        for (s in listOf(FakeScenario.DOWNLOAD_FAILS, FakeScenario.IMPORT_FAILS)) {
            choose(s)
            waitFor("고르기") { showsTag("pickModels") }
            if (s == FakeScenario.DOWNLOAD_FAILS) {
                scrollTo("downloadModels")
                tap("downloadModels")
            } else {
                scrollTo("pickModels")
                tap("pickModels")
                answerPicker(Intent.ACTION_OPEN_DOCUMENT_TREE, Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AAnima"))
            }
            waitFor("실패") { app.importer.state.value is ImportState.Failed }
            settle()
            check("51_$s")
        }
        choose(FakeScenario.COMPATIBLE)
        waitFor("호환 모드") { showsTag("compatible") }
        check("52_compatible")
        compose.onNodeWithTag("compatible").performClick()
        settle()
        check("52b_compatible_about")
        compose.onNodeWithText("OK").performClick()
        settle()
        choose(FakeScenario.COMPATIBLE_FAILS)
        startGenerating()
        waitFor("실패") { showsTag("openPorting") }
        assertTrue(shows("The porting guide explains how")) // 자세한 글은 가짜 백엔드의 것이라 한국어다
        compose.onNodeWithTag("openPorting").performScrollTo().performClick()
        settle()
        assertEquals("https://github.com/joykst96/anima-phone/blob/main/PORTING.en.md", org.robolectric.Shadows.shadowOf(activity).nextStartedActivity.dataString)
    }

    @Test fun `알림도 영어다`() {
        val manager = app.getSystemService(NotificationManager::class.java)
        assertEquals(setOf("Generation progress", "Generation results"), manager.notificationChannels.map { it.name.toString() }.toSet())
        startGenerating()
        val service = Robolectric.buildService(GenerationService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        settle(1000)
        val n = shadowOf(service.get()).lastForegroundNotification
        assertEquals("Generating", n.extras.getString("android.title"))
        assertEquals("Cancel", n.actions.single().title)
        app.inForeground = false
        waitFor("완성 알림") { shadowOf(manager).allNotifications.any { it.extras.getString("android.title") == "Your image is ready" } }
    }
}

/** 문구 파일 자체 */
@RunWith(RobolectricTestRunner::class)
class LanguageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun resources(tag: String) =
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }).resources
    private fun ids(type: Class<*>) = type.fields.filter { f -> context.resources.getResourceEntryName(f.getInt(null)).let { f.name == it } && f.name in own }.associate { it.name to it.getInt(null) }
    private val own by lazy { Regex("<(?:string|plurals) name=\"([a-z_0-9]+)\"").findAll(java.io.File("src/main/res/values/strings.xml").readText()).map { it.groupValues[1] }.toSet() }

    @Test fun `영어에는 한글이 없고 한국어는 영어와 다르다`() {
        val (en, ko) = resources("en-US") to resources("ko-KR")
        val strings = ids(R.string::class.java)
        val plurals = ids(R.plurals::class.java)
        assertEquals("찾은 문구", own, strings.keys + plurals.keys)
        val same = strings.filterValues { en.getString(it) == ko.getString(it) }.keys
        assertEquals("두 언어가 같은 문구", setOf("app_name"), same)
        val hangul = strings.values.map(en::getString) + plurals.values.flatMap { id -> listOf(1, 2).map { en.getQuantityText(id, it).toString() } }
        assertEquals(emptyList<String>(), hangul.filter(HANGUL::containsMatchIn))
        for ((name, id) in plurals) assertNotEquals("$name: 하나일 때와 여럿일 때", en.getQuantityText(id, 1).toString(), en.getQuantityText(id, 2).toString())
    }

    @Test fun `다른 언어의 폰에서는 영어로 보인다`() {
        assertEquals("Settings", resources("ja-JP").getString(R.string.settings))
        assertEquals("설정", resources("ko-KR").getString(R.string.settings))
    }

    @Test fun `만들어 둔 글도 보일 때의 언어를 따른다`() {
        val m = sentences(msg(R.string.fail_model_files, Names.model("turbo-v1.1")), counted(R.plurals.queue_left, 2))
        assertEquals("The files for Turbo 1.1 are missing. You can continue the remaining 2 images in the app.", m.get(resources("en")))
        assertEquals("터보 1.1 모델 파일이 없습니다. 남은 2장은 앱에서 이어서 만들 수 있습니다.", m.get(resources("ko")))
    }
}
