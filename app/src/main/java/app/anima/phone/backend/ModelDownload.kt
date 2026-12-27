package app.anima.phone.backend

import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.msg
import app.anima.phone.said
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * 파일 하나를 [base] + 경로에서 [part]로 받는다. 받던 것이 있으면 그 뒤부터 이어받고, 다 받으면 디스크에서 다시 읽어 SHA-256을 확인한다.
 * 연결이 끊기면 스스로 다시 잇는다. 한 바이트도 못 받은 채 [TRIES]번 이어지면 그만둔다.
 */
internal class ModelDownload(private val base: String, private val stallMillis: Int = 30_000, private val pause: suspend (Long) -> Unit = { delay(it) }) {
    /** 다시 해도 소용없는 실패 */
    class Stopped(val text: Msg) : Exception(text.toString())

    /** [received]에는 이 파일에서 지금까지 받은 양을 알린다(처음부터 다시 받으면 줄어든다). */
    suspend fun fetch(entry: ModelStore.Entry, part: File, received: suspend (Long) -> Unit) {
        var idle = 0
        var broken = false
        while (true) {
            val had = part.length()
            if (had < entry.size) {
                try {
                    stream(entry, part, received)
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive() // 취소하면 연결을 끊어서 여기로 온다
                    idle = if (part.length() > had) 1 else idle + 1
                    if (idle > TRIES) throw Stopped(msg(R.string.import_disconnected))
                    pause(1000L shl (idle - 1))
                }
                continue
            }
            if (sha256(part) == entry.sha256) return
            part.delete()
            received(0)
            if (broken) throw Stopped(msg(R.string.import_download_corrupt, entry.path))
            broken = true
        }
    }

    private suspend fun stream(entry: ModelStore.Entry, part: File, received: suspend (Long) -> Unit) = coroutineScope {
        val had = part.length()
        val http = URL(base + entry.path).openConnection() as HttpURLConnection
        http.connectTimeout = 15_000
        http.readTimeout = stallMillis
        http.useCaches = false
        http.setRequestProperty("User-Agent", "anima-phone") // 기본값에는 폰 모델 이름이 들어간다
        http.setRequestProperty("Accept-Encoding", "identity")
        if (had > 0) http.setRequestProperty("Range", "bytes=$had-")
        // 읽는 중에는 취소를 알아채지 못하므로, 취소되면 다른 스레드가 연결을 끊는다. PC의 자바는 읽기가 끝날 때까지 끊지 못해 stallMillis를 기다린다
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                http.disconnect()
            }
        }
        try {
            val code = http.responseCode
            val from = when (code) {
                200 -> 0L
                206 -> if (http.getHeaderField("Content-Range").orEmpty().startsWith("bytes $had-")) had else throw IOException("엉뚱한 구간")
                401, 403, 404, 410 -> throw Stopped(msg(R.string.import_no_access, code))
                else -> {
                    if (code == 416) part.delete()
                    throw IOException("HTTP $code")
                }
            }
            val length = http.contentLengthLong
            if (length >= 0 && from + length != entry.size) throw Stopped(msg(R.string.import_server_differs, entry.path))
            val buffer = ByteArray(1 shl 18)
            var size = from
            http.inputStream.use { input ->
                val file = saving { FileOutputStream(part, from > 0) }
                file.use { out ->
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        size += n
                        if (size > entry.size) throw Stopped(msg(R.string.import_server_differs, entry.path))
                        saving { out.write(buffer, 0, n) }
                        received(size)
                    }
                    saving { out.fd.sync() }
                }
            }
            if (size < entry.size) throw IOException("덜 왔다: $size")
        } finally {
            guard.cancel()
        }
    }

    /** 저장이 안 되는 것은 다시 이어도 그대로다. */
    private inline fun <T> saving(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw Stopped(msg(R.string.import_write_failed, e.said()))
    }

    private suspend fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        file.inputStream().use {
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = it.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TRIES = 5 // 1+2+4+8+16초
    }
}
