package app.anima.phone

import app.anima.phone.wildcard.canonicalize
import app.anima.phone.wildcard.contentHash
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/** 와카아카 서버 흉내. [docs]는 와일드카드 ID → 항목들 */
class FakeWakaaka(val docs: MutableMap<String, List<String>>, val names: Map<String, String>, val user: String = "mine") : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${socket.localPort}"
    /** 받은 요청들. 경로와 User-Agent */
    val requests = CopyOnWriteArrayList<Pair<String, String?>>()
    /** 경로 → 대신 줄 답 */
    val instead = mutableMapOf<String, Pair<Int, String>>()
    /** 있으면 풀릴 때까지 답하지 않는다 */
    @Volatile var hold: CountDownLatch? = null

    private val accepting = thread(isDaemon = true) {
        try {
            while (true) socket.accept().let { client -> thread(isDaemon = true) { client.use { serve(it) } } }
        } catch (_: SocketException) {
        }
    }

    private fun serve(client: java.net.Socket) = try {
        val lines = generateSequence(client.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
        val path = lines[0].split(' ')[1]
        requests += path to lines.find { it.startsWith("User-Agent:", true) }?.substringAfter(": ")
        hold?.await()
        val (code, body) = instead[path] ?: answer(path)
        val bytes = body.toByteArray()
        client.getOutputStream().run {
            write("HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes)
            flush()
        }
    } catch (_: SocketException) {
    }

    private fun answer(path: String): Pair<Int, String> {
        val id = Regex("/api/w/(.*)/bundle").matchEntire(path)?.groupValues?.get(1)
        return when {
            id in docs -> 200 to bundle(id!!)
            path == "/api/users/$user/wildcards" -> 200 to JSONObject().put("wildcards", JSONArray(names.map { (n, i) -> JSONObject().put("id", i).put("name", n) })).toString()
            else -> 404 to """{"error":{"code":"E_NOT_FOUND"}}"""
        }
    }

    private fun doc(id: String) = JSONObject().put("schema", 1)
        .put("items", JSONArray(docs.getValue(id).mapIndexed { i, t -> JSONObject().put("id", "i$i").put("text", t) }))

    fun bundle(id: String): String {
        val lock = linkedMapOf<String, String>()
        fun visit(w: String) {
            if (w in lock) return
            lock[w] = contentHash(doc(w))
            docs.getValue(w).forEach { t -> Regex("""\$\{w:(.{12})\}""").findAll(t).forEach { visit(it.groupValues[1]) } }
        }
        visit(id)
        return canonicalize(
            JSONObject().put("format", 1).put("root", lock[id]).put("lock", JSONObject(lock as Map<*, *>))
                .put("docs", JSONObject(lock.entries.associate { (w, h) -> h to doc(w) })),
        )
    }

    fun asked(part: String) = requests.count { part in it.first }
    /** 리눅스에서는 accept에 걸린 스레드가 깰 때까지 포트가 열려 있어 요청을 하나 더 받을 수 있다. 그 스레드가 끝난 뒤에 돌아온다. */
    override fun close() {
        hold?.countDown()
        socket.close()
        accepting.join()
    }

    companion object {
        const val HAIR = "HairHairHair"
        const val EYES = "EyesEyesEyes"
        const val GIRL = "GirlGirlGirl"

        fun sample() = FakeWakaaka(
            mutableMapOf(HAIR to listOf("red hair", "blue hair", "{3*silver|platinum} hair"), EYES to listOf("green eyes", "red eyes"), GIRL to listOf("1girl, \${w:$HAIR}, \${w:$EYES}")),
            linkedMapOf("Hair color" to HAIR, "눈 > 색" to EYES, "hair" to GIRL),
        )
    }
}
