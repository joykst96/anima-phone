package app.anima.phone

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.anima.phone.backend.FakeBackend
import app.anima.phone.gen.GenState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 초안 7까지의 '두 캐릭터' 입력이 남은 채로 새 앱을 열었을 때. 좁은 폰과 큰 글자에서의 모양도 여기서 본다. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class, qualifiers = "ko-w360dp-h780dp")
class OldDraftTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            TestApplication.nextBackend = { app ->
                val images = listOf("pc_boy", "pc_witch").map { name ->
                    File(app.filesDir, "refs/$name").also { File("src/debug/assets/fake/$name.png").copyTo(it, overwrite = true) }
                }
                val old = """{"prompt":"a","seedFixed":false,"seedText":"","loras":[{"file":"${fileUri(safetensors("old", 8))}","name":"old","rank":0,"supported":false,"reason":"ADALN","strength":1,"enabled":false}],"refModeId":"char_duo",
                    "references":[${images.joinToString { "\"${fileUri(it)}\"" }}]}"""
                app.getSharedPreferences("draft", Context.MODE_PRIVATE).edit().putString("json", old).commit()
                FakeBackend(app)
            }
        }
        override fun after() { TestApplication.nextBackend = null }
    }).around(compose)

    private fun opens(shot: String) {
        val deadline = System.nanoTime() + 30_000_000_000
        do {
            advance(100); compose.waitForIdle()
            assertTrue(System.nanoTime() < deadline)
        } while (compose.onAllNodes(hasContentDescription("고른 참조 그림 2")).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("two").performScrollTo().assertIsOn()
        compose.onNodeWithContentDescription("old 켜기").performScrollTo().assertIsEnabled() // 전에 adaln 때문에 거절된 LoRA를 다시 확인했다
        compose.onNodeWithText("LoRA 파일 추가").performScrollTo()
        advance(500); compose.waitForIdle()
        screenshot(compose.activity, shot)
        compose.onNodeWithTag("generate").assertIsEnabled().performClick()
        advance(300); compose.waitForIdle()
        val request = ((compose.activity.application as TestApplication).controller.state.value as GenState.Running).job.request
        assertEquals(listOf("char", "char") to true, request.references.map { it.mode } to request.twoCharacters)
    }

    @Test fun `예전 두 캐릭터 입력이 그대로 이어진다`() = opens("14_refs_old_360dp")

    @Test @Config(fontScale = 1.5f) fun `큰 글자에서도 이어진다`() = opens("14_refs_old_large_font")
}
