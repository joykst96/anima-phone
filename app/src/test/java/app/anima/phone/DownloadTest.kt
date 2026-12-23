package app.anima.phone

import android.app.NotificationManager
import android.content.Intent
import android.net.wifi.WifiManager
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.FakeBackend
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.ImportEvent
import app.anima.phone.gen.Connection
import app.anima.phone.gen.GenerationService
import app.anima.phone.gen.ImportState
import app.anima.phone.gen.ModelImporter
import app.anima.phone.gen.Speed
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowPowerManager

private const val FIRST = "turbo-v0.2"

/** 모델을 인터넷에서 받기 */
class DownloadTest : AppTest() {
    private val running get() = app.importer.state.value as? ImportState.Running

    private fun button() = compose.onNodeWithTag("downloadModels").performScrollTo()
    private fun open(scenario: FakeScenario) {
        choose(scenario)
        waitFor("받기 단추") { showsTag("downloadModels") }
    }

    private fun press() {
        button().performClick()
        settle()
    }

    private fun service() =
        Robolectric.buildService(GenerationService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)

    @Test fun `받다가 멈추면 받은 만큼 남고 이어 받는다`() {
        open(FakeScenario.MODEL_MISSING)
        button().assertTextContains("모델 받기 (4.", substring = true)
        assertTrue(shows("비상업 용도로만") && showsTag("pickModels") && shows("받는 곳: example.com/anima-models"))
        screenshot(activity, "40_download_offer")
        compose.onNodeWithText("라이선스 보기").performScrollTo().performClick()
        waitFor("라이선스") { showsTag("notice") }
        activity.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        settle()

        press()
        assertTrue("묻는 단계 없이 시작한다", showsTag("importing") && shows("모델 받는 중"))
        compose.onNodeWithTag("generate").assertIsNotEnabled()
        assertTrue(shows("모델을 다 받으면 생성할 수 있습니다"))
        assertFalse("화면은 꺼져도 된다", activity.window.decorView.keepScreenOn)
        settle(30_000)
        assertTrue("속도와 남은 시간", shows("MB/초, 약 2분 남음"))
        assertEquals(40e6, running!!.bytesPerSecond!!.toDouble(), 4e6)
        screenshot(activity, "41_downloading")

        tapText("취소")
        waitFor("멈춤 알림") { shows("모델 받기를 멈췄습니다. 받은 만큼은 남아 있습니다.") }
        waitFor("이어 받기") { showsTag("downloadModels") }
        button().assertTextContains("이어 받기 (남은 3.", substring = true)
        assertTrue(shows("나머지만 받으면 됩니다"))
        settle(5000)
        screenshot(activity, "42_download_resume")

        press()
        assertTrue("받던 데서 시작", running!!.doneBytes > 0)
        settle(1000)
        assertNull("이미 받은 양은 속도에 넣지 않는다", running!!.bytesPerSecond?.takeIf { it > 60_000_000 })
        waitFor("다 받음") { showsTag("imported") }
        assertTrue(shows("모델을 다 받았습니다") && !shows("골랐던 폴더"))
        assertTrue(app.importer.unfinished.value.isEmpty())
        settle(5000)
        screenshot(activity, "43_downloaded")
        tapText("확인")
        generateToEnd()
    }

    @Test fun `받다가 끊기면 이유와 이어 받기를 보인다`() {
        open(FakeScenario.DOWNLOAD_FAILS)
        press()
        waitFor("실패") { shows("모델을 다 받지 못했습니다") }
        assertTrue(shows("인터넷 연결이 끊겼습니다") && shows("받은 만큼은 남아"))
        waitFor("남은 크기") { shows("이어 받기 (남은 2.") }
        screenshot(activity, "44_download_failed")
        press()
        waitFor("다 받음") { showsTag("imported") }
    }

    @Test fun `모바일 데이터면 크기를 말하고 먼저 묻는다`() {
        connect(app, Connection.MOBILE)
        open(FakeScenario.MODEL_MISSING)
        press()
        assertTrue(shows("모바일 데이터로 4."))
        screenshot(ShadowDialog.getLatestDialog().window!!.decorView, "45_metered")
        tapText("취소")
        assertFalse(shows("모바일 데이터로"))
        assertNull(running)
        press()
        tapText("받기")
        settle(5000)
        assertTrue("허락했으면 멈추지 않는다", running!!.doneBytes > 0)
        assertFalse(shows("모바일 데이터로"))
        app.importer.cancel()
        waitFor("멈춤") { running == null }
        connect(app, Connection.METERED_WIFI)
        waitFor("이어 받기") { showsTag("downloadModels") }
        press()
        assertTrue("핫스팟", shows("사용량이 정해진 와이파이로 "))
    }

    @Test fun `와이파이로 받다가 모바일 데이터로 넘어가면 멈추고 다시 묻는다`() {
        open(FakeScenario.MODEL_MISSING)
        press()
        settle(10_000)
        connect(app, Connection.NONE)
        settle(3000)
        assertNotNull("잠깐 끊긴 것은 백엔드에 맡긴다", running)
        connect(app, Connection.MOBILE)
        settle(1500)
        waitFor("멈춤") { shows("모바일 데이터를 쓰게 되어 멈췄습니다") }
        waitFor("이어 받기") { shows("이어 받기 (남은 ") }
        press()
        assertTrue(shows("모바일 데이터로 ") && running == null)
    }

    @Test fun `연결이 없으면 시작하지 않고 알린다`() {
        connect(app, Connection.NONE)
        open(FakeScenario.MODEL_MISSING)
        press()
        waitFor("알림") { shows("인터넷에 연결돼 있지 않습니다") }
        assertNull(running)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun `받을 곳이 없는 백엔드면 폴더 고르기만 보인다`() {
        choose(FakeScenario.NO_DOWNLOAD)
        waitFor("고르기 단추") { showsTag("pickModels") }
        assertFalse(showsTag("downloadModels") || shows("받는 곳") || shows("인터넷에서"))
        compose.onNodeWithTag("pickModels").assertTextContains("모델 폴더 고르기")
    }

    @Test fun `알림에서 취소해도 받은 만큼 남는다`() {
        open(FakeScenario.MODEL_MISSING)
        press()
        val service = service()
        settle(10_000)
        service.get().onStartCommand(Intent(GenerationService.ACTION_CANCEL), 0, 2)
        waitFor("멈춤") { running == null }
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertTrue(app.importer.unfinished.value.getValue(FIRST) > 0)
        service.destroy()
    }
}

/** 화면이 닫힌 뒤와 앱이 종료된 뒤 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class DownloadBackgroundTest {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<TestApplication>()
    private fun importer(backend: AnimaBackend, connection: () -> Connection = { Connection.FREE }) =
        ModelImporter(app.scope, backend, app.contentResolver, mark, connection) {}
    private val mark get() = File(app.filesDir, "downloading")

    @Test fun `화면을 닫아도 십 분을 넘겨 받고 끝나면 알린다`() {
        TestApplication.nextBackend = { FakeBackend(it, timeScale = 10f).apply { scenario = FakeScenario.MODEL_MISSING } }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                advance(500)
                compose.onNodeWithTag("downloadModels").performScrollTo().performClick()
                advance(300)
            }
            val service = Robolectric.buildService(GenerationService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
            val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
            fun shown(id: Int) = shadowOf(notifications.getNotification(id))
            advance(60_000)
            assertEquals("모델 받는 중", shown(GenerationService.PROGRESS_ID).contentTitle)
            val text = shown(GenerationService.PROGRESS_ID).contentText.toString()
            assertTrue(text, Regex("""0\.\dGB / 4\.\dGB, 4\.\dMB/초, 약 1\d분 남음""").matches(text))
            assertEquals("취소", notifications.getNotification(GenerationService.PROGRESS_ID).actions.single().title)

            val wifi = shadowOf(app.getSystemService(WifiManager::class.java))
            advance(11 * 60_000)
            assertTrue("아직 받는 중", app.importer.state.value is ImportState.Running)
            val lock = ShadowPowerManager.getLatestWakeLock()
            assertTrue("웨이크락을 늘린다", lock.isHeld)
            assertEquals(1, wifi.activeLockCount)

            advance(10 * 60_000)
            assertEquals(ImportState.Done(FIRST, downloaded = true), app.importer.state.value)
            assertTrue(shadowOf(service.get()).isStoppedBySelf)
            assertEquals("모델을 다 받았습니다", shown(GenerationService.RESULT_ID).contentTitle)
            service.destroy()
            assertFalse(lock.isHeld)
            assertEquals(0, wifi.activeLockCount)
        } finally {
            TestApplication.nextBackend = null
        }
    }

    @Test fun `앱이 종료돼도 얼마나 남았는지 안다`() {
        val fake = FakeBackend(app).apply { scenario = FakeScenario.MODEL_MISSING }
        val total = runBlocking { fake.capabilities().missingBytes }
        val first = importer(fake)
        assertTrue(first.unfinished.value.isEmpty())
        first.download(FIRST, allowMetered = false)
        advance(30_000)
        val left = importer(fake).unfinished.value.getValue(FIRST) // 종료된 뒤 새로 뜬 앱인 셈
        assertEquals("1% 안에서 맞다", first.unfinished.value.getValue(FIRST).toDouble(), left.toDouble(), total / 100.0)
        first.cancel()
        advance(200)
        assertEquals(ImportState.Cancelled(downloading = true), first.state.value)
    }

    @Test fun `처음부터 다시 받아 줄어들어도 속도가 음수가 되지 않는다`() {
        val restarting = object : AnimaBackend by FakeBackend(app) {
            override fun downloadModels(modelId: String) = flow {
                emit(ImportEvent.Progress(3_000_000_000, 4_000_000_000))
                for (i in 1..20) { delay(250); emit(ImportEvent.Progress(3_000_000_000 + i * 5_000_000L, 4_000_000_000)) }
                for (i in 0..40) { delay(250); emit(ImportEvent.Progress(i * 5_000_000L, 4_000_000_000)) }
                delay(60_000)
            }
        }
        val importer = importer(restarting)
        val speeds = mutableListOf<Long?>()
        importer.download("", allowMetered = false)
        repeat(150) { advance(100); speeds += (importer.state.value as ImportState.Running).bytesPerSecond }
        assertTrue("$speeds", speeds.filterNotNull().all { it in 15_000_000..21_000_000 })
        assertTrue("다시 재는 동안은 모른다", null in speeds.dropWhile { it == null })
        advance(12_000)
        assertEquals("멎으면 0", 0L, (importer.state.value as ImportState.Running).bytesPerSecond)
        importer.cancel()
    }

    @Test fun `속도는 최근 몇 초만 본다`() {
        val speed = Speed()
        speed.add(0, 1_000_000_000)
        assertNull(speed.at(500))
        for (t in 1..20) speed.add(t * 1000L, 1_000_000_000 + t * 10_000_000L)
        assertEquals(10_000_000L, speed.at(20_000))
        for (t in 21..40) speed.add(t * 1000L, 1_200_000_000 + (t - 20) * 1_000_000L)
        assertEquals("느려진 뒤의 속도", 1_000_000L, speed.at(40_000))
    }
}
