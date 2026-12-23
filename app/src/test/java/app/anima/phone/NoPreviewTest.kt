package app.anima.phone

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.FakeBackend
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.GenRequest
import app.anima.phone.data.Draft
import app.anima.phone.data.DraftStore
import app.anima.phone.gen.GenState
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 미리보기를 주지 않는 백엔드에서는 끝까지 단계 목록이 보인다. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class NoPreviewTest {
    private class Blind(val fake: FakeBackend) : AnimaBackend by fake {
        override fun generate(req: GenRequest) =
            fake.generate(req).map { if (it is GenEvent.Progress) it.copy(preview = null) else it }
    }

    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            TestApplication.nextBackend = { app ->
                DraftStore(app).save(Draft(prompt = "a cat"))
                Blind(FakeBackend(app))
            }
        }
        override fun after() { TestApplication.nextBackend = null }
    }).around(compose)

    @Test fun `미리보기가 없으면 단계 목록이 그대로다`() {
        advance(1000); compose.waitForIdle()
        val app = compose.activity.application as TestApplication
        compose.onNodeWithTag("generate").performClick()
        advance(300); compose.waitForIdle()
        val steps = linkedSetOf<Int>()
        val deadline = System.nanoTime() + 30_000_000_000
        while (true) {
            val running = app.controller.state.value as? GenState.Running ?: break
            assertTrue(System.nanoTime() < deadline)
            compose.onAllNodesWithTag("preview").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
            running.progress?.let { steps += it.step }
            val missing = listOf("모델 올리기", "마무리").filter { compose.onAllNodes(hasText(it)).fetchSemanticsNodes().isEmpty() }
            // 글자를 찾는 사이에 그림 저장(실제 IO)이 끝나 결과 화면으로 바뀔 수 있다. 아직 그리는 중일 때만 따진다.
            if (app.controller.state.value is GenState.Running) assertTrue("없는 단계: $missing", missing.isEmpty())
            advance(200); compose.waitForIdle()
        }
        assertEquals((0..8).toSet(), steps)
        assertTrue(app.controller.state.value is GenState.Done)
    }
}
