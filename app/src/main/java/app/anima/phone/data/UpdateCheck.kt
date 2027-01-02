package app.anima.phone.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** 새 버전이 나왔는지 GitHub의 최신 릴리스 번호로 본다. 설정에서 누를 때만 부르고, 폰이나 앱의 정보는 보내지 않는다. */
class UpdateCheck(private val server: String, val current: String) {
    sealed interface State {
        data object Checking : State
        data object Latest : State
        data class Newer(val version: String) : State
        data object Failed : State
    }

    suspend fun check(): State = withContext(Dispatchers.IO) {
        try {
            val version = VERSION.matchEntire(JSONObject(get()).getString("tag_name"))?.groupValues?.get(1)
            when {
                version == null -> State.Failed
                newer(version, current) -> State.Newer(version)
                else -> State.Latest
            }
        } catch (_: IOException) {
            State.Failed
        } catch (_: JSONException) { // 공용 와이파이의 로그인 페이지처럼 엉뚱한 답
            State.Failed
        }
    }

    private fun get(): String {
        val http = URL(server + PATH).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 5_000
            http.readTimeout = 10_000
            http.useCaches = false
            http.setRequestProperty("User-Agent", "anima-phone") // 기본값에는 폰 모델 이름이 들어간다
            http.setRequestProperty("Accept", "application/vnd.github+json")
            if (http.responseCode != 200) throw IOException("HTTP ${http.responseCode}")
            val bytes = http.inputStream.use { it.readNBytes(MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES) throw IOException("너무 큰 답")
            return String(bytes, Charsets.UTF_8)
        } finally {
            http.disconnect()
        }
    }

    companion object {
        const val SERVER = "https://api.github.com"
        /** 포크해서 배포한다면 이것과 [PAGE]를 자기 저장소로 바꾼다(MAINTENANCE.md) */
        const val PATH = "/repos/joykst96/anima-phone/releases/latest"
        /** 받는 곳. 서버의 답에 든 주소는 쓰지 않는다 */
        const val PAGE = "https://github.com/joykst96/anima-phone/releases/latest"
        /** 다른 칩으로 옮기는 방법. 뒤에 `.md`나 `.en.md`가 붙는다 */
        const val PORTING = "https://github.com/joykst96/anima-phone/blob/main/PORTING"
        private const val MAX_BYTES = 1 shl 20
        private val VERSION = Regex("""v?(\d{1,6}(?:\.\d{1,6}){0,3})""")

        /** 자리마다 수로 견준다(0.10 > 0.9). 없는 자리는 0이다 */
        fun newer(version: String, than: String): Boolean {
            val (a, b) = listOf(version, than).map { v -> v.split('.').map { it.toIntOrNull() ?: 0 } }
            return (0 until maxOf(a.size, b.size)).map { a.getOrElse(it) { 0 }.compareTo(b.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } == 1
        }
    }
}
