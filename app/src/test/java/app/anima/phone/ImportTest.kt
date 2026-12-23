package app.anima.phone

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.anima.phone.backend.FakeScenario
import app.anima.phone.gen.GenerationService
import app.anima.phone.gen.ImportState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** 모델 폴더를 골라 앱에 넣기 */
class ImportTest : AppTest() {
    private val folder = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AAnima")
    private val held get() = app.contentResolver.persistedUriPermissions.map { it.uri }

    private fun pick() {
        waitFor("고르기 단추") { showsTag("pickModels") }
        compose.onNodeWithTag("pickModels").performScrollTo().performClick()
        settle()
        answerPicker(Intent.ACTION_OPEN_DOCUMENT_TREE, folder)
        waitFor("진행 표시") { showsTag("importing") }
    }

    @Test fun `모델을 넣다가 멈추고 이어서 끝낸 뒤 그린다`() {
        compose.onNodeWithTag("prompt").performScrollTo().performTextInput("a")
        choose(FakeScenario.MODEL_MISSING)
        val all = runBlocking { fake.capabilities().missingBytes }
        screenshot(activity, "20_pick_models")
        pick()
        assertEquals("복사하는 동안 읽기 권한을 붙잡는다", listOf(folder), held)
        compose.onNodeWithTag("generate").assertIsNotEnabled()
        assertTrue(shows("모델을 다 넣으면 생성할 수 있습니다"))
        settle(20_000)
        assertTrue(shows("GB / 4.2GB") || shows("GB / 4.3GB"))
        screenshot(activity, "21_importing")

        tapText("취소")
        waitFor("멈춤 알림") { shows("모델 넣기를 멈췄습니다") }
        assertTrue("권한을 놓는다", held.isEmpty())
        assertTrue("끝난 파일은 남는다", runBlocking { fake.capabilities().missingBytes } in 1 until all)
        compose.onNodeWithTag("generate").assertIsNotEnabled()

        pick()
        waitFor("다 넣음") { showsTag("imported") }
        assertTrue(shows("골랐던 폴더는 지워도 됩니다"))
        settle(5000)
        screenshot(activity, "22_imported")
        assertTrue(held.isEmpty())
        compose.onNodeWithTag("generate").assertIsEnabled()
        tapText("확인")
        assertTrue(!showsTag("imported"))
        generateToEnd()
    }

    @Test fun `모델을 넣지 못하면 이유를 보이고 다시 고를 수 있다`() {
        choose(FakeScenario.IMPORT_FAILS)
        pick()
        waitFor("실패 안내") { shows("모델을 넣지 못했습니다") }
        assertTrue("백엔드의 글을 그대로", shows("파일이 손상됐거나 다른 판입니다: "))
        screenshot(activity, "23_import_failed")
        assertTrue(held.isEmpty())
        pick()
    }

    @Test fun `화면을 닫아도 모델 넣기가 이어지고 끝나면 알린다`() {
        choose(FakeScenario.MODEL_MISSING)
        pick()
        val service = Robolectric.buildService(GenerationService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        settle(2000)
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        fun title(id: Int) = shadowOf(notifications.getNotification(id)).contentTitle.toString()
        assertNotNull(shadowOf(service.get()).lastForegroundNotification)
        assertEquals("모델 넣는 중", title(GenerationService.PROGRESS_ID))

        val importer = app.importer
        compose.activityRule.scenario.close()
        repeat(900) { if (importer.state.value is ImportState.Running) { advance(100); Thread.sleep(2) } }
        assertEquals(ImportState.Done("turbo-v0.2", downloaded = false), importer.state.value)
        assertTrue("서비스가 스스로 멈춘다", shadowOf(service.get()).isStoppedBySelf)
        assertEquals("모델을 다 넣었습니다", title(GenerationService.RESULT_ID))
        service.destroy()
    }

    @Test fun `알림의 취소 단추로 모델 넣기도 멈춘다`() {
        choose(FakeScenario.MODEL_MISSING)
        pick()
        val service = Robolectric.buildService(GenerationService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        settle(3000)
        service.get().onStartCommand(Intent(GenerationService.ACTION_CANCEL), 0, 2)
        waitFor("멈춤") { app.importer.state.value !is ImportState.Running }
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        service.destroy()
    }
}
