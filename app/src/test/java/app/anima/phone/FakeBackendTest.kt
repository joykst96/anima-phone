package app.anima.phone

import android.net.Uri
import android.util.Size
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.ErrorCode
import app.anima.phone.backend.FakeBackend
import app.anima.phone.backend.FakeScenario
import app.anima.phone.backend.GenEvent
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.ImportEvent
import app.anima.phone.backend.LoraUse
import app.anima.phone.backend.Reference
import app.anima.phone.backend.Stage
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class FakeBackendTest {
    private val backend = FakeBackend(ApplicationProvider.getApplicationContext())
    private val image = fileUri(File("src/debug/assets/fake/pc_boy.png"))
    private val lora = LoraUse(Uri.parse("file:///x"), 1f)

    private fun request(plan: String = "sp8", ref: Boolean = false, loras: Boolean = false) = GenRequest(
        "a", 7, Size(1024, 1024), plan, if (ref) listOf(Reference(image, "char")) else emptyList(), if (loras) listOf(lora) else emptyList(),
    )

    @Test fun `문서에 적힌 시간대로 끝난다`() = runTest {
        for (plan in backend.capabilities().plans) for (ref in listOf(true, false)) {
            val backend = FakeBackend(ApplicationProvider.getApplicationContext()) // 앞에서 읽어 둔 참조 그림을 다시 쓰지 않게
            val start = currentTime
            val events = backend.generate(request(plan.id, ref)).toList()
            assertEquals("예상 시간", backend.estimateSeconds(request(plan.id, ref)).toDouble(), (currentTime - start) / 1000.0, 0.6)
            val done = events.last() as GenEvent.Done
            assertTrue("글 처리", done.timings.getValue(Stage.TEXT) in 2_000..4_000)
            assertTrue("모델 올리기는 한 장마다", done.timings.getValue(Stage.LOAD) in 8_000..9_000)
            assertEquals("그리기", plan.approxSeconds.toDouble(), done.timings.getValue(Stage.SAMPLE) / 1000.0, 1.5)
            assertEquals(1_000L, done.timings[Stage.DECODE])
            assertEquals("참조 한 장", if (ref) 8_700L else null, done.timings[Stage.REFERENCE])
            assertEquals(1024 to 1024, done.image.width to done.image.height)
            assertEquals(7L, done.seed)
            assertEquals(plan.steps, events.count { it is GenEvent.Progress && it.stage == Stage.SAMPLE })
        }
    }

    @Test fun `모델 넣기는 취소해도 끝난 파일부터 이어진다`() = runTest {
        assertTrue(backend.capabilities().modelReady)
        backend.scenario = FakeScenario.MODEL_MISSING
        val before = backend.capabilities()
        assertFalse(before.modelReady)
        assertEquals(before.modelBytes, before.missingBytes)
        val job = launch { backend.importModels(image).collect {} }
        testScheduler.advanceTimeBy(20_000)
        assertTrue("넣는 동안에는 생성하지 않는다", backend.generate(request()).toList().last() is GenEvent.Failed)
        job.cancel()
        job.join()
        val left = backend.capabilities()
        assertTrue(left.missingBytes in 1 until before.missingBytes)

        val events = backend.importModels(image).toList()
        assertEquals("남은 양만", ImportEvent.Progress(0, left.missingBytes), events.first())
        assertEquals(ImportEvent.Done, events.last())
        assertTrue(backend.capabilities().modelReady)
        assertTrue(backend.generate(request()).toList().last() is GenEvent.Done)
    }

    @Test fun `판마다 자기 파일과 함께 쓰는 파일을 센다`() = runTest {
        val (first, second, third) = backend.capabilities().models
        assertTrue(first.ready && !second.ready)
        assertEquals("함께 쓰는 것은 이미 있다", second.ownBytes, second.missingBytes)
        assertEquals(ImportEvent.Done, backend.downloadModels(second.id).toList().last())
        assertTrue(backend.deleteModel(first.id))
        backend.capabilities().let { caps ->
            assertEquals(listOf(false, true, false), caps.models.take(3).map { it.ready })
            assertTrue("기본 판이 없어도 그릴 수 있다", caps.modelReady)
            assertEquals(first.ownBytes, caps.missingBytes)
        }
        assertTrue(backend.generate(request().copy(modelId = second.id)).toList().last() is GenEvent.Done)
        assertEquals(ErrorCode.MODEL_MISSING, (backend.generate(request().copy(modelId = third.id)).toList().last() as GenEvent.Failed).code)

        val fresh = FakeBackend(ApplicationProvider.getApplicationContext()).apply { scenario = FakeScenario.MODEL_MISSING }
        fresh.capabilities().models.forEach { assertTrue("처음에는 함께 쓰는 것까지", it.missingBytes > it.ownBytes) }
    }

    @Test fun `고른 크기로 그리고 미리보기도 비율이 같다`() = runTest {
        val caps = backend.capabilities()
        assertEquals(caps.sizes, caps.sizeGroups.flatMap { g -> g.options.map { it.size } })
        assertEquals(1, caps.sizeGroups.map { g -> g.options.map { it.ratio } }.distinct().size)
        for (size in caps.sizes) {
            val events = backend.generate(request().copy(size = size)).toList()
            val done = events.last() as GenEvent.Done
            assertEquals(size, Size(done.image.width, done.image.height))
            for (p in events.filterIsInstance<GenEvent.Progress>().mapNotNull { it.preview }) {
                assertEquals(size.width.toFloat() / size.height, p.width.toFloat() / p.height, 0.03f)
                assertTrue(maxOf(p.width, p.height) in 32..168)
            }
        }
        val (large, small) = caps.sizeGroups.map { backend.estimateSeconds(request().copy(size = it.options.first().size)) }
        assertEquals(caps.sizeGroups.map { it.approxSeconds }, listOf(large, small))
        assertTrue(backend.generate(request().copy(size = Size(640, 640))).toList().last() is GenEvent.Failed)
    }

    @Test fun `모델 받기는 파일 중간부터 이어진다`() = runTest {
        backend.scenario = FakeScenario.DOWNLOAD_FAILS
        val total = backend.capabilities().missingBytes
        val first = backend.downloadModels().toList()
        assertTrue(first.last() is ImportEvent.Failed)
        val got = first.filterIsInstance<ImportEvent.Progress>().last().doneBytes
        assertTrue(got in total / 2..total * 6 / 10)
        val again = backend.downloadModels().toList()
        val finished = total - backend.capabilities().missingBytes // 이제 0이 남아 total과 같다
        assertEquals(total, finished)
        val start = again.first() as ImportEvent.Progress
        assertTrue("받던 파일의 조각도 센다", start.doneBytes > 0)
        assertEquals("남은 양이 같다", total - got, start.totalBytes - start.doneBytes)
        assertEquals(ImportEvent.Done, again.last())
        backend.scenario = FakeScenario.NO_DOWNLOAD
        assertEquals(null, backend.capabilities().modelPage)
    }

    @Test fun `단계 순서와 진행률이 되돌아가지 않는다`() = runTest {
        val progress = backend.generate(request(ref = true, loras = true)).toList().filterIsInstance<GenEvent.Progress>()
        assertEquals(Stage.entries - Stage.GUIDE, progress.map { it.stage }.distinct()) // 구도 제어와 인페인트는 InpaintFlowTest에서 본다
        progress.zipWithNext { a, b -> assertTrue(a.fraction < b.fraction && a.stage <= b.stage) }
        assertTrue(progress.all { it.fraction in 0f..1f })
        assertEquals("스텝 번호는 그리는 단계에서만", (1..8).toList(), progress.map { it.step }.filter { it != 0 })
    }

    @Test fun `첫 스텝이 끝나면 스텝마다 새 미리보기가 나온다`() = runTest {
        val progress = backend.generate(request()).toList().filterIsInstance<GenEvent.Progress>()
        val (before, after) = progress.partition { it.stage < Stage.SAMPLE || it.stage == Stage.SAMPLE && it.step == 1 }
        assertTrue(before.all { it.preview == null })
        val previews = after.map { checkNotNull(it.preview) }
        assertEquals(List(5) { 64 } + List(3) { 128 }, previews.map { it.width })
        assertTrue(previews.all { it.width == it.height })
        previews.zipWithNext { a, b -> assertTrue(a !== b) }
        assertEquals(Stage.DECODE, after.last().stage)
    }

    @Test fun `같은 참조 그림은 다시 읽지 않는다`() = runTest {
        suspend fun readsReference() = backend.generate(request(ref = true)).toList()
            .any { it is GenEvent.Progress && it.stage == Stage.REFERENCE }
        assertTrue(readsReference())
        assertFalse(readsReference())
    }

    @Test fun `참조 세 장도 한 장씩 읽고 시간은 조금만 는다`() = runTest {
        val refs = listOf("char", "char_style", "style").map { Reference(image, it) }
        val events = backend.generate(request().copy(references = refs)).toList()
        assertEquals(3, events.count { it is GenEvent.Progress && it.stage == Stage.REFERENCE })
        assertEquals(11_100L, (events.last() as GenEvent.Done).timings[Stage.REFERENCE])
    }

    @Test fun `장수나 조합이 약속을 벗어나면 실패한다`() = runTest {
        suspend fun code(two: Boolean, vararg modes: String) =
            (backend.generate(request().copy(references = modes.map { Reference(image, it) }, twoCharacters = two)).toList().last() as? GenEvent.Failed)?.code
        assertEquals(ErrorCode.INTERNAL, code(false, "char", "char", "char", "style"))
        assertEquals(ErrorCode.INTERNAL, code(true, "char", "char_style", "char"))
        assertEquals(ErrorCode.INTERNAL, code(false, "char_duo"))
        assertEquals(null, code(false, "char", "char", "char"))
        assertEquals(null, code(true, "char", "char_style", "style"))
    }

    @Test fun `상황마다 약속한 오류 코드가 나온다`() = runTest {
        val expected = mapOf(
            FakeScenario.MODEL_MISSING to ErrorCode.MODEL_MISSING,
            FakeScenario.UNSUPPORTED_DEVICE to ErrorCode.UNSUPPORTED_DEVICE,
            FakeScenario.LOW_MEMORY to ErrorCode.LOW_MEMORY,
            FakeScenario.BAD_IMAGE to ErrorCode.BAD_IMAGE,
            FakeScenario.LORA_UNSUPPORTED to ErrorCode.LORA_UNSUPPORTED,
            FakeScenario.INTERNAL to ErrorCode.INTERNAL,
        )
        assertEquals("오류 코드를 빠짐없이 흉내 낸다", ErrorCode.entries.toSet(), expected.values.toSet())
        for ((scenario, code) in expected) {
            backend.scenario = scenario
            val last = backend.generate(request(ref = true, loras = true)).toList().last()
            assertEquals(scenario.label, code, (last as GenEvent.Failed).code)
        }
    }

    @Test fun `한 번에 하나만 돌고, 취소하면 자리가 빈다`() = runTest {
        val first = launch { backend.generate(request()).collect {} }
        testScheduler.advanceTimeBy(3000)
        assertEquals(ErrorCode.INTERNAL, (backend.generate(request()).first() as GenEvent.Failed).code)
        first.cancel()
        first.join()
        assertTrue(backend.generate(request()).toList().last() is GenEvent.Done)
    }

    @Test fun `LoRA 랭크를 파일에서 읽는다`() = runTest {
        val ok = backend.inspectLora(fileUri(safetensors("face", rank = 16)))
        assertEquals(listOf("face", 16, true, null), listOf(ok.name, ok.rank, ok.supported, ok.reason))
        val big = backend.inspectLora(fileUri(safetensors("big", rank = 128)))
        assertEquals(128, big.rank)
        assertFalse(big.supported)
        val junk = backend.inspectLora(image)
        assertFalse(junk.supported)
    }
}
