package app.anima.phone

import android.content.Context
import android.util.Size
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.NpuBackend
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 진짜 백엔드를 취소한 뒤. 엔진을 띄우기 전까지만 간다. */
@RunWith(RobolectricTestRunner::class)
class NpuCancelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = NpuBackend(context.apply { applicationInfo.nativeLibraryDir = filesDir.path })
    private val request = GenRequest("safe, a cat", 1, Size(1024, 1024), "sp8", emptyList(), emptyList())

    @Test fun `취소한 뒤에도 다시 그릴 수 있다`() = runBlocking {
        val first = launch(start = CoroutineStart.UNDISPATCHED) { backend.generate(request).collect {} }
        first.cancelAndJoin()
        val failed = backend.generate(request).toList().filterIsInstance<GenEvent.Failed>()
        assertFalse("$failed", failed.any { "이미 다른 그림" in it.message.shown })
    }
}
