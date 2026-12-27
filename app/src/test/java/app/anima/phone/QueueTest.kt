package app.anima.phone

import android.content.Context
import android.util.Size
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.FakeBackend
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.Plan
import app.anima.phone.data.HistoryStore
import app.anima.phone.gen.GenJob
import app.anima.phone.gen.GenState
import app.anima.phone.gen.GenerationController
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 여러 장을 차례로 그리기 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class QueueTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val mark = File(context.filesDir, "generating")
    private val fake = FakeBackend(context)
    private val asked = mutableListOf<Long>()
    private val history = HistoryStore(File(context.filesDir, "h"))
    private var held = 0

    /** 시드마다 다른 상황을 주고, 백엔드에 넘어온 차례를 적는다. */
    private var scenarios = mapOf<Long, FakeScenario>()
    private val backend = object : AnimaBackend by fake {
        override fun generate(req: GenRequest): Flow<GenEvent> = fake.generate(req).onStart {
            asked += req.seed
            fake.scenario = scenarios[req.seed] ?: FakeScenario.NORMAL
        }
    }

    private fun TestScope.controller() = GenerationController(backgroundScope, backend, history, mark) { held++ }
    private fun jobs(vararg seeds: Long) =
        seeds.map { GenJob(GenRequest("a", it, Size(1024, 1024), "sp8", emptyList(), emptyList()), Plan("sp8", Msg.Raw("기본"), 8, 24), emptyList(), emptyList(), 0) }

    private suspend fun GenerationController.end() = state.first { it !is GenState.Running }
    private suspend fun GenerationController.drawing(seed: Long) =
        state.first { it is GenState.Running && !it.cancelling && it.progress != null && it.job.request.seed == seed }

    @Test fun `끊기지 않고 차례로 그린다`() = runTest {
        val c = controller()
        val seen = mutableListOf<GenState>()
        backgroundScope.launch { c.state.collect { seen += it } }
        c.start(jobs(1, 2, 3))
        assertEquals("2", mark.readText())
        c.drawing(2)
        assertEquals("1", mark.readText())
        assertEquals(listOf(2, 1, 1), c.queue.value.run { listOf(started, waiting, done) })
        assertEquals(3, c.queue.value.total)
        assertTrue(c.end() is GenState.Done)
        testScheduler.runCurrent()
        assertEquals(listOf(1L, 2L, 3L), asked)
        assertEquals(listOf(3L, 2L, 1L), history.entries.value.map { it.info.seed })
        assertEquals("중간에 끝난 상태가 보이면 서비스가 멈춘다", 1, seen.count { it !is GenState.Running && it !is GenState.Idle })
        assertEquals("서비스는 한 번만 시작한다", 1, held)
        assertFalse(mark.exists())
        assertEquals(listOf(3, 0, 3, 0), c.queue.value.run { listOf(started, waiting, done, failed) })
        c.start(jobs(4))
        assertEquals("새로 시작하면 다시 센다", listOf(1, 0, 0), c.queue.value.run { listOf(started, waiting, done) })
    }

    @Test fun `그리던 것만 그만두거나 모두 그만둔다`() = runTest {
        val c = controller()
        c.start(jobs(1, 2, 3, 4))
        c.skip() // 백엔드가 시작하기도 전에
        assertTrue((c.state.value as GenState.Running).cancelling)
        c.drawing(2)
        c.skip()
        c.drawing(3)
        c.cancel()
        assertEquals(0, c.queue.value.waiting)
        assertEquals(GenState.Cancelled, c.end())
        assertEquals(listOf(2L, 3L), asked)
        assertTrue(history.entries.value.isEmpty())
        assertFalse(mark.exists())
        c.start(jobs(5))
        assertTrue("취소한 뒤에도 바로 그린다", c.end() is GenState.Done)
    }

    @Test fun `그만두는 중에 모두 취소해도 멈춘다`() = runTest {
        val c = controller()
        c.start(jobs(1, 2, 3))
        c.drawing(1)
        c.skip()
        c.cancel()
        assertEquals(GenState.Cancelled, c.end())
        assertEquals(listOf(1L), asked)
    }

    @Test fun `한 장 실패는 넘어가고 거듭 실패하면 나머지를 남긴다`() = runTest {
        scenarios = mapOf(2L to FakeScenario.LOW_MEMORY, 4L to FakeScenario.INTERNAL, 5L to FakeScenario.LOW_MEMORY)
        val c = controller()
        c.start(jobs(1, 2, 3, 4, 5, 6, 7))
        assertTrue(c.end() is GenState.Failed)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), asked)
        assertEquals(listOf(5, 2, 2, 3), c.queue.value.run { listOf(started, waiting, done, failed) })
        assertFalse(mark.exists())
        c.resume()
        assertTrue(c.end() is GenState.Done)
        assertEquals(listOf(6L, 7L), asked.drop(5))
        assertEquals(listOf(2, 0, 2, 0), c.queue.value.run { listOf(started, waiting, done, failed) })
        assertEquals(2, held)
    }

    @Test fun `다음 장도 실패할 오류면 바로 멈춘다`() = runTest {
        scenarios = mapOf(1L to FakeScenario.UNSUPPORTED_DEVICE)
        val c = controller()
        c.start(jobs(1, 2))
        assertTrue(c.end() is GenState.Failed)
        assertEquals(1, c.queue.value.waiting)
        c.clearWaiting()
        assertEquals(0, c.queue.value.waiting)
        c.resume()
        assertTrue("남은 것이 없으면 아무 일도 없다", c.state.value is GenState.Failed)
    }

    @Test fun `그리는 중에는 뒤에 붙고 멈춰 있으면 먼저 그린다`() = runTest {
        val c = controller()
        c.start(jobs(1))
        c.start(jobs(2, 3))
        c.start(jobs(4))
        assertEquals("3", mark.readText())
        c.remove(c.queue.value.batches.first().id)
        assertEquals("1", mark.readText())
        assertTrue(c.end() is GenState.Done)
        assertEquals(listOf(1L, 4L), asked)

        scenarios = mapOf(5L to FakeScenario.UNSUPPORTED_DEVICE)
        c.start(jobs(5, 6))
        c.end()
        c.start(jobs(7))
        assertTrue(c.end() is GenState.Done)
        assertEquals(listOf(5L, 7L, 6L), asked.drop(2))
    }

    @Test fun `그리다 종료되면 몇 장이 사라졌는지 안다`() = runTest {
        controller().start(jobs(1, 2, 3))
        testScheduler.advanceTimeBy(5000)
        val next = controller()
        assertEquals(GenState.Interrupted, next.state.value)
        assertEquals(2, next.lost)
        assertEquals(0, controller().lost)
    }
}
