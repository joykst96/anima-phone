package app.anima.phone

import android.util.Size
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.FakeBackend
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.Plan
import app.anima.phone.data.Draft
import app.anima.phone.data.DraftStore
import app.anima.phone.data.HistoryStore
import app.anima.phone.gen.GenJob
import app.anima.phone.gen.GenState
import app.anima.phone.gen.GenerationController
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 그리는 중 표시를 언제 남기고 지우는지 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GenerationMarkTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val mark = File(context.filesDir, "generating")
    private val backend = FakeBackend(context)
    private val job = GenJob(GenRequest("a", 1, Size(1024, 1024), "sp8", emptyList(), emptyList()), Plan("sp8", Msg.Raw("기본"), 8, 24), emptyList(), emptyList(), 0)

    private fun TestScope.controller() = GenerationController(backgroundScope, backend as AnimaBackend, HistoryStore(File(context.filesDir, "h")), mark) {}

    @Test fun `완료, 실패, 취소하면 표시를 지운다`() = runTest {
        val c = controller()
        assertEquals(GenState.Idle, c.state.value)
        suspend fun end() = c.state.first { it !is GenState.Running }.also { testScheduler.runCurrent() }

        c.start(job)
        assertTrue(mark.exists())
        assertTrue(end() is GenState.Done)
        assertFalse(mark.exists())

        backend.scenario = FakeScenario.INTERNAL
        c.start(job)
        assertTrue(mark.exists())
        assertTrue(end() is GenState.Failed)
        assertFalse(mark.exists())

        backend.scenario = FakeScenario.NORMAL
        c.start(job)
        testScheduler.advanceTimeBy(5000)
        assertTrue(mark.exists())
        c.cancel()
        assertEquals(GenState.Cancelled, end())
        assertFalse(mark.exists())
        assertEquals("다시 떠도 알릴 것이 없다", GenState.Idle, controller().state.value)
    }

    @Test fun `그리다 종료되면 다음에 한 번만 알린다`() = runTest {
        controller().start(job)
        testScheduler.advanceTimeBy(5000)
        // 여기서 프로세스가 사라졌다고 치고 새로 만든다
        assertEquals(GenState.Interrupted, controller().state.value)
        assertEquals(GenState.Idle, controller().state.value)
    }
}

/** 그리다 종료된 뒤 앱을 다시 열었을 때의 화면 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class InterruptedTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            TestApplication.nextBackend = { app ->
                File(app.filesDir, "generating").createNewFile()
                DraftStore(app).save(Draft(prompt = "a cat", negativePrompt = "lowres"))
                FakeBackend(app)
            }
        }
        override fun after() { TestApplication.nextBackend = null }
    }).around(compose)

    @Test fun `알리고, 입력은 남아 있고, 스스로 다시 그리지 않는다`() {
        advance(1000); compose.waitForIdle()
        val app = compose.activity.application as TestApplication
        compose.onNode(hasText("그림을 다 만들지 못했습니다")).assertExists()
        compose.onNode(hasText("그리는 중에 앱이 종료됐습니다", substring = true)).assertExists()
        compose.onNodeWithTag("prompt").performScrollTo().assertTextContains("a cat")
        compose.onNodeWithTag("negative").performScrollTo().assertTextContains("lowres")
        screenshot(compose.activity, "24_interrupted")
        assertEquals(GenState.Interrupted, app.controller.state.value)
        compose.onNodeWithTag("generate").assertIsEnabled().assertTextContains("다시 생성", substring = true).performClick()
        advance(300); compose.waitForIdle()
        assertTrue(app.controller.state.value is GenState.Running)
        screenshot(compose.activity, "25_keep_on")
    }
}
