package app.anima.phone.backend

import app.anima.phone.shown
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelDownloadTest {
    @get:Rule val temp = TemporaryFolder()

    private val files = mapOf("a.bin" to ByteArray(3_000_000) { (it * 31 + it / 977).toByte() }, "t/b.bin" to ByteArray(500) { it.toByte() })
    private val manifest = files.map { (path, bytes) -> ModelStore.Entry(sha(bytes), bytes.size.toLong(), path) }
    private val dir by lazy { File(temp.root, "models") }
    private val store get() = ModelStore(dir, manifest) // 매번 새로 만들어 디스크에 남은 것만 본다
    private val server = Server(files)
    private val pauses: MutableList<Long> = Collections.synchronizedList(mutableListOf())

    @After fun close() = server.close()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun http(base: String = server.base) = ModelDownload(base, pause = { pauses += it })
    private fun download(base: String = server.base) = runBlocking { withTimeout(20_000) { store.download(http(base)).toList() } }
    private fun parts() = dir.walk().filter { it.name.endsWith(".part") }.toList()
    private fun failure(events: List<ImportEvent>) = (events.last() as ImportEvent.Failed).message.shown

    private fun assertComplete(events: List<ImportEvent>) {
        assertEquals(ImportEvent.Done, events.last())
        assertEquals(ImportEvent.Progress(3_000_500, 3_000_500), events[events.size - 2])
        files.forEach { (path, bytes) -> assertArrayEquals(bytes, File(dir, path).readBytes()) }
        assertEquals(emptyList<ModelStore.Entry>(), store.missing())
        assertEquals(emptyList<File>(), parts())
    }

    @Test fun 처음부터_끝까지() {
        assertComplete(download())
        assertEquals(listOf("a.bin -", "t/b.bin -"), server.seen)
        assertEquals("폰을 알 수 있는 값을 보내지 않는다", setOf("anima-phone"), server.agents)
        assertEquals("다 있으면 접속하지 않는다", listOf(ImportEvent.Progress(0, 0), ImportEvent.Done), download())
        assertEquals(2, server.seen.size)
    }

    @Test fun 다른_판을_받아도_받다_만_조각이_남는다() {
        val files = mapOf("turbo-v1.1/u0_1024_qnn.bin" to ByteArray(2_000_000) { it.toByte() }, "turbo-v1.2/u0_1024_qnn.bin" to ByteArray(500) { it.toByte() })
        val store = ModelStore(dir, files.map { (path, bytes) -> ModelStore.Entry(sha(bytes), bytes.size.toLong(), path) })
        val part = File(dir, "turbo-v1.1/u0_1024_qnn.bin.${sha(files.values.first()).take(8)}.part").apply { parentFile!!.mkdirs(); writeBytes(files.values.first().copyOf(700_000)) }
        val stale = File(dir, "turbo-v1.1/u0_1024_qnn.bin.00000000.part").apply { writeText("옛 판") }
        Server(files).use { server ->
            fun download(model: String) = runBlocking { withTimeout(20_000) { store.download(http(server.base), model).toList() } }
            assertEquals(ImportEvent.Done, download("turbo-v1.2").last())
            assertEquals(700_000L, part.length())
            assertEquals(false, stale.exists())
            assertEquals(ImportEvent.Progress(700_000, 2_000_000), download("turbo-v1.1").first())
            assertEquals(emptyList<ModelStore.Entry>(), store.missing("turbo-v1.1"))
        }
    }

    @Test fun 중간에_끊기면_그_뒤부터_스스로_잇는다() {
        server.cutAfter += listOf(1_000_000, 1_500_000)
        assertComplete(download())
        val starts = server.seen.filter { it.startsWith("a.bin") }.map { it.substringAfter(' ') }
        assertEquals(3, starts.size)
        assertEquals("-", starts[0])
        // 끊긴 소켓에서 마지막 조각은 못 읽을 수 있다. 받은 만큼의 바로 뒤부터 청하면 된다
        assertTrue(starts.toString(), starts[1].toInt() in 1..1_000_000 && starts[2].toInt() in starts[1].toInt() + 1..2_500_000)
    }

    @Test fun 취소하면_멈추고_다음에_받던_데서_잇는다() {
        server.stallAfter = 2_000_000
        runBlocking {
            val job = launch { store.download(ModelDownload(server.base, stallMillis = 1000)).collect() }
            withTimeout(10_000) { while (parts().sumOf { it.length() } < 2_000_000) delay(10) }
            withTimeout(3_000) { job.cancel(); job.join() } // PC에서는 stallMillis 안에 멈춘다. 폰에서 바로 멈추는지는 uni/dltest.sh로 본다
        }
        assertEquals(2_000_000L, parts().single().length())
        assertEquals(listOf("a.bin", "t/b.bin"), store.missing().map { it.path })
        server.stallAfter = null
        val events = download()
        assertEquals(ImportEvent.Progress(2_000_000, 3_000_500), events.first())
        assertComplete(events)
        assertEquals("a.bin 2000000", server.seen[1])
    }

    @Test fun 이어받기를_모르는_서버면_처음부터_받는다() {
        server.cutAfter += 1_000_000
        server.ranges = false
        assertComplete(download())
    }

    @Test fun 다른_주소로_넘겨도_이어받는다() {
        server.redirect = true
        server.cutAfter += 1_000_000
        assertComplete(download())
        assertTrue(server.seen.any { it.startsWith("cdn/a.bin ") && !it.endsWith("-") })
    }

    @Test fun 비공개이거나_없으면_바로_알린다() {
        for (code in listOf(401, 404)) {
            server.codes += code
            assertTrue(failure(download()).contains("($code)"))
        }
        assertEquals(emptyList<Long>(), pauses)
    }

    @Test fun 서버가_잠깐_바쁘면_기다렸다가_받는다() {
        server.codes += listOf(503, 429)
        assertComplete(download())
        assertEquals(listOf(1000L, 2000L), pauses)
    }

    @Test fun 연결이_안_되면_받던_것을_두고_그만둔다() {
        server.cutAfter += 1_000_000
        server.codes += List(20) { if (it == 0) 0 else 503 } // 첫 번째만 보내 준다
        val message = failure(download())
        assertTrue(message, message.contains("이어집니다"))
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L), pauses)
        assertTrue(parts().single().length() > 0)
        server.codes.clear()
        assertComplete(download())
        server.close()
        File(dir, "t/b.bin").delete()
        assertTrue(failure(download()).contains("인터넷"))
    }

    @Test fun 손상된_것은_한_번_다시_받고_또_그러면_알린다() {
        val good = files.getValue("t/b.bin")
        server.content["t/b.bin"] = ByteArray(500)
        server.onServed = { if (it == "t/b.bin") server.content[it] = good }
        assertComplete(download())
        File(dir, "t/b.bin").delete()
        server.onServed = {}
        server.content["t/b.bin"] = ByteArray(500)
        assertTrue(failure(download()).contains("손상"))
        assertEquals(listOf("t/b.bin"), store.missing().map { it.path })
        assertEquals(emptyList<File>(), parts())
    }

    @Test fun 서버의_파일_크기가_다르면_받지_않는다() {
        server.content["a.bin"] = ByteArray(10)
        assertTrue(failure(download()).contains("앱 버전과 맞지 않습니다"))
        assertEquals(1, server.seen.size)
    }

    @Test fun 모델_판이_바뀌면_옛_조각에_잇지_않는다() {
        dir.mkdirs()
        File(dir, "a.bin.00000000.part").writeBytes(ByteArray(1_000_000))
        assertComplete(download())
        assertEquals("a.bin -", server.seen[0])
    }

    /** 한 번에 한 요청씩 답하고 끊는 작은 서버. [seen]에는 "경로 시작 위치"가 쌓인다. */
    private class Server(files: Map<String, ByteArray>) : AutoCloseable {
        private val socket = ServerSocket(0)
        val base = "http://127.0.0.1:${socket.localPort}/r/"
        val content = files.toMutableMap()
        val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val agents: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
        val cutAfter = ArrayDeque<Int>()
        val codes = ArrayDeque<Int>()
        @Volatile var stallAfter: Int? = null
        @Volatile var ranges = true
        @Volatile var redirect = false
        @Volatile var onServed: (String) -> Unit = {}

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) runCatching { socket.accept() }.getOrNull()?.let { s -> thread(isDaemon = true) { runCatching { s.use(::answer) } } }
            }
        }

        override fun close() = socket.close()

        private fun answer(s: Socket) {
            val lines = s.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine()?.takeIf { it.isNotEmpty() } }.toList() }
            fun header(name: String) = lines.firstOrNull { it.startsWith("$name: ", true) }?.substringAfter(": ")
            val path = lines[0].split(' ')[1].removePrefix("/r/")
            val start = header("Range")?.removePrefix("bytes=")?.removeSuffix("-")
            seen += "$path ${start ?: "-"}"
            header("User-Agent")?.let { agents += it }
            val out = s.getOutputStream()
            val code = codes.removeFirstOrNull() ?: 0
            if (code != 0) return out.write("HTTP/1.1 $code X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            if (redirect && !path.startsWith("cdn/")) {
                return out.write("HTTP/1.1 302 Found\r\nLocation: /r/cdn/$path\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            }
            val name = path.removePrefix("cdn/")
            val body = content.getValue(name)
            val from = if (ranges) start?.toInt() ?: 0 else 0
            val status = if (from > 0) "206 Partial Content\r\nContent-Range: bytes $from-${body.size - 1}/${body.size}" else "200 OK"
            out.write("HTTP/1.1 $status\r\nContent-Length: ${body.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
            val send = minOf(body.size - from, cutAfter.removeFirstOrNull() ?: stallAfter ?: Int.MAX_VALUE)
            out.write(body, from, send)
            out.flush()
            if (stallAfter != null) Thread.sleep(15_000)
            onServed(name)
        }
    }
}
