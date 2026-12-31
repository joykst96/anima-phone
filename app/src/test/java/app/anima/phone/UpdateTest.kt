package app.anima.phone

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import app.anima.phone.data.UpdateCheck
import app.anima.phone.gen.GenState
import app.anima.phone.ui.MainViewModel
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/** 설정의 버전 확인 */
class UpdateTest : AppTest() {
    private val server = FakeWakaaka(mutableMapOf(), emptyMap()).also { TestApplication.releases = it.url } // 앱은 @Before보다 먼저 뜬다

    @After fun close() {
        server.close()
        TestApplication.releases = TestApplication.NOWHERE
    }

    private fun answer(body: String, code: Int = 200) { server.instead[UpdateCheck.PATH] = code to body }
    private fun release(tag: String) = answer("""{"tag_name":"$tag","html_url":"https://example.com/other"}""")
    private fun openSettings() {
        compose.onNodeWithTag("openSettings").performClick()
        settle()
    }
    private fun check(expected: String) {
        compose.onNodeWithTag("checkUpdate").performScrollTo().performClick()
        waitFor(expected) { shows(expected) }
    }
    private fun started() = generateSequence { shadowOf(activity).nextStartedActivity }.toList()

    @Test fun `누르기 전에는 접속하지 않는다`() {
        release("v99.0")
        openSettings()
        settle(5_000)
        assertEquals(0, server.requests.size)
        compose.onNodeWithTag("version").assertTextEquals(app.packageManager.getPackageInfo(app.packageName, 0).versionName!!)
        assertFalse(showsTag("versionStatus"))
        screenshot(activity, "80_version")
    }

    @Test fun `새 버전이면 정해 둔 받는 곳을 연다`() {
        release("v99.1")
        openSettings()
        check("새 버전이 나왔습니다: 99.1.")
        assertEquals("폰 모델 이름을 보내지 않는다", listOf(UpdateCheck.PATH to "anima-phone"), server.requests.toList())
        screenshot(activity, "81_version_newer")
        started()
        compose.onNodeWithTag("openRelease").performScrollTo().performClick()
        settle()
        assertEquals(listOf(UpdateCheck.PAGE), started().map { it.dataString })

        compose.onNodeWithContentDescription("뒤로").performClick()
        settle()
        openSettings()
        assertTrue("돌아와도 결과가 남는다", shows("99.1"))
        assertEquals(1, server.requests.size)
    }

    @Test fun `같거나 옛 버전이면 최신이라고 한다`() {
        openSettings()
        for (tag in listOf("v" + app.updates.current, "0.0.1")) {
            release(tag)
            check("최신 버전입니다.")
            assertFalse(showsTag("openRelease"))
        }
    }

    @Test fun `확인하지 못하면 알리고 다시 누를 수 있다`() {
        openSettings()
        for ((code, body) in listOf(403 to """{"message":"rate limit"}""", 404 to "{}", 200 to "<html>로그인</html>", 200 to "{}", 200 to """{"tag_name":"nightly"}""")) {
            release("v" + app.updates.current)
            check("최신 버전입니다.")
            answer(body, code)
            check("확인하지 못했습니다.")
        }
        screenshot(activity, "82_version_failed")
        release("v99.0")
        check("99.0")
    }

    @Test fun `확인하는 중에 또 눌러도 한 번만 묻는다`() {
        release("v99.0")
        val hold = CountDownLatch(1).also { server.hold = it }
        openSettings()
        check("확인하는 중")
        repeat(3) { compose.onNodeWithTag("checkUpdate").performClick() }
        settle()
        hold.countDown()
        waitFor("결과") { shows("99.0") }
        assertEquals(1, server.requests.size)
    }

    @Test fun `그리는 중에는 받는 곳을 열지 않는다`() {
        release("v99.0")
        startGenerating()
        assertTrue(app.controller.state.value is GenState.Running)
        val vm = ViewModelProvider(activity)[MainViewModel::class.java]
        activity.runOnUiThread { vm.checkUpdate() }
        waitFor("결과") { vm.update.value == UpdateCheck.State.Newer("99.0") }
        assertNull(vm.linkIntent(UpdateCheck.PAGE))
    }

    @Test fun `버전은 자리마다 수로 견준다`() {
        for ((a, b) in listOf("0.10" to "0.9", "1.0" to "0.9.9", "0.4" to "0.3", "0.3.1" to "0.3")) {
            assertTrue("$a > $b", UpdateCheck.newer(a, b))
            assertFalse("$b < $a", UpdateCheck.newer(b, a))
        }
        assertFalse(UpdateCheck.newer("0.3", "0.3.0"))
        assertFalse(UpdateCheck.newer("0.3.0", "0.3"))
    }
}
