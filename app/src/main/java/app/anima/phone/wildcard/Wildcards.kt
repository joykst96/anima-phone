package app.anima.phone.wildcard

import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.join
import app.anima.phone.msg
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class WildcardName(val id: String, val name: String) {
    /** 프롬프트에 넣을 글. 이름에 문법 글자가 있으면 ID로 적는다 */
    val text get() = if (name.isBlank() || name != name.trim() || name.any { it in "{}$\\|=:\n" }) "\${w:$id}" else "\${$name}"
}

/** 유저가 만든 와일드카드들. [items]는 서버에 닿지 않았을 때(OFFLINE) 전에 받은 목록이다 */
data class WildcardList(val state: State, val items: List<WildcardName>) {
    enum class State { OK, NO_USER, BAD_USER, NOT_FOUND, OFFLINE }

    /** 똑같은 것, 앞부분이 맞는 것, 들어 있는 것 순이고 그 안에서는 이름 순이다. */
    fun search(query: String, limit: Int = 30): List<WildcardName> {
        val q = query.trim().lowercase()
        fun rank(name: String) = when { name == q -> 0; name.startsWith(q) -> 1; q in name -> 2; else -> 3 }
        return items.map { it to it.name.lowercase() }.filter { rank(it.second) < 3 }
            .sortedWith(compareBy({ rank(it.second) }, { it.second })).take(limit).map { it.first }
    }
}

/** 펼친 프롬프트. [ids]는 쓰인 `${이름}`마다의 와일드카드 ID */
class Filled(val prompt: String, val negativePrompt: String, val ids: Map<String, String> = emptyMap())

/** 펼칠 수 없는 이유 */
class WildcardException(val text: Msg) : Exception(text.toString())

/** `${이름}: ` 뒤에 까닭을 적는다. */
private fun about(names: Collection<String>, why: Msg) = WildcardException(listOf(Msg.Raw(names.joinToString(", ") { "\${$it}" }), why).join(": "))

/**
 * 와카아카 서버의 와일드카드. 서버에는 유저 아이디와 와일드카드 ID만 보내고, 프롬프트는 폰 안에서 펼친다.
 * 늘 최신 것을 받고, 서버에 닿지 않으면 [dir]에 남겨 둔 마지막 것을 쓴다.
 * 받기는 [scope]에서 한다. 그래야 응답을 기다리는 중에도 취소가 바로 된다.
 */
class Wildcards(private val scope: CoroutineScope, private val dir: File, private val server: String, private val user: () -> String) {
    private class Kept(val user: String, val list: WildcardList, val until: Long)

    private val io = Dispatchers.IO.limitedParallelism(4)
    private val lock = Mutex()
    private var kept: Kept? = null

    /** 설정한 유저의 목록. 잠깐은 다시 받지 않는다. [fresh]면 바로 다시 받는다 */
    suspend fun list(fresh: Boolean = false): WildcardList = scope.async(io) {
        val name = user()
        if (name.isEmpty()) return@async WildcardList(WildcardList.State.NO_USER, emptyList())
        if (!USER.matches(name)) return@async WildcardList(WildcardList.State.BAD_USER, emptyList())
        lock.withLock {
            kept?.takeIf { !fresh && it.user == name && System.nanoTime() < it.until }?.let { return@async it.list }
            val list = fetchList(name)
            val seconds = if (list.state == WildcardList.State.OFFLINE) 10L else 60L
            kept = Kept(name, list, System.nanoTime() + seconds * 1_000_000_000)
            list
        }
    }.await()

    private fun fetchList(name: String): WildcardList {
        val file = File(dir, "user.$name.json")
        return try {
            val items = readList(JSONObject(get("/api/users/$name/wildcards")).getJSONArray("wildcards"))
            keep(file, JSONArray(items.map { JSONObject().put("id", it.id).put("name", it.name) }).toString())
            WildcardList(WildcardList.State.OK, items)
        } catch (_: FileNotFoundException) {
            WildcardList(WildcardList.State.NOT_FOUND, emptyList())
        } catch (e: Exception) {
            if (e !is IOException && e !is JSONException) throw e
            WildcardList(WildcardList.State.OFFLINE, kept(file) { readList(JSONArray(it)) }.orEmpty())
        }
    }

    private fun readList(a: JSONArray) = (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val id = o.opt("id") as? String ?: return@mapNotNull null
        (o.opt("name") as? String)?.takeIf { ID12.matches(id) }?.let { WildcardName(id, it) }
    }

    /**
     * [seeds]마다 두 글을 그 시드로 펼친다. 와일드카드는 한 번만 받는다. 이름은 [known](이름 → ID)에서 먼저 찾고, 없으면 유저의 목록에서 찾는다. 대소문자는 가리지 않는다.
     * 펼칠 수 없으면 [WildcardException]
     */
    suspend fun fill(prompt: String, negativePrompt: String, seeds: List<Long>, known: Map<String, String>): List<Filled> = try {
        val templates = listOf(Template(prompt), Template(negativePrompt))
        val refs = templates.flatMap { it.refs }
        val ids = resolve(refs.mapNotNull { it.name }.distinct(), known)
        val label = refs.associate { (it.id ?: ids.getValue(it.name!!)) to (it.name ?: "w:${it.id}") }
        val bundles = latest(label)
        withContext(Dispatchers.Default) {
            seeds.map { seed ->
                val (a, b) = templates.map { it.expand(seed, ids, bundles) { ensureActive() } }
                Filled(a, b, ids)
            }
        }
    } catch (e: ExpandError) {
        throw WildcardException(listOf(Template.explain(e), Msg.Raw(".")).join(""))
    }

    private suspend fun resolve(names: List<String>, known: Map<String, String>): Map<String, String> {
        val table = known.mapKeys { it.key.lowercase() }
        val list = if (names.all { it.lowercase() in table }) null else list()
        val listed = list?.items.orEmpty().associate { it.name.lowercase() to it.id }
        val found = names.associateWith { table[it.lowercase()] ?: listed[it.lowercase()] }
        val missing = found.filterValues { it == null }.keys
        if (missing.isNotEmpty()) {
            val why = when (list!!.state) {
                WildcardList.State.OK -> msg(R.string.wildcard_not_listed, user())
                WildcardList.State.NO_USER -> msg(R.string.wildcard_no_user)
                WildcardList.State.BAD_USER, WildcardList.State.NOT_FOUND -> msg(R.string.wildcard_not_found)
                WildcardList.State.OFFLINE -> msg(R.string.wildcard_offline)
            }
            throw about(missing, why)
        }
        return found.mapValues { it.value!! }
    }

    /** [label]은 ID → 알릴 때 쓸 이름 */
    private suspend fun latest(label: Map<String, String>): List<Bundle> {
        repeat(2) { // 받는 사이에 서버에서 고쳐지면 하위 와일드카드의 버전이 엇갈릴 수 있다. 한 번은 다시 받는다
            val got = label.map { (id, name) -> scope.async(io) { latest(id, name) } }.awaitAll()
            val locks = HashMap<String, String>()
            if (got.all { b -> b.lock.all { (id, hash) -> locks.getOrPut(id) { hash } == hash } }) return got
        }
        throw WildcardException(msg(R.string.wildcard_versions))
    }

    private fun latest(id: String, name: String): Bundle {
        val file = File(dir, "$id.json")
        return try {
            val text = get("/api/w/$id/bundle")
            Bundle.read(text, id).also { keep(file, text) }
        } catch (_: FileNotFoundException) {
            throw about(listOf(name), msg(R.string.wildcard_deleted))
        } catch (e: Exception) {
            if (e !is IOException && e !is JSONException) throw e // 공용 와이파이의 로그인 페이지처럼 엉뚱한 답이 와도 전에 받은 것을 쓴다
            kept(file) { Bundle.read(it, id) }
                ?: throw about(listOf(name), msg(R.string.wildcard_unreachable))
        }
    }

    /** 없는 것이면 [FileNotFoundException], 서버에 닿지 않거나 다른 답이 오면 [IOException] */
    private fun get(path: String): String {
        val http = URL(server + path).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 5_000
            http.readTimeout = 10_000
            http.useCaches = false
            http.setRequestProperty("User-Agent", "anima-phone") // 기본값에는 폰 모델 이름이 들어간다
            http.setRequestProperty("Accept", "application/json")
            val code = http.responseCode
            if (code == 404) throw FileNotFoundException(path)
            if (code != 200) throw IOException("HTTP $code")
            val out = ByteArrayOutputStream()
            http.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (out.size() + n > MAX_BYTES) throw IOException("너무 큰 답")
                    out.write(buffer, 0, n)
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        } finally {
            http.disconnect()
        }
    }

    /** 남기지 못해도 이번에는 쓸 수 있다. */
    private fun keep(file: File, text: String) {
        try {
            dir.mkdirs()
            val part = File.createTempFile("part", null, dir)
            part.writeText(text)
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
        }
    }

    private fun <T> kept(file: File, read: (String) -> T): T? = try {
        read(file.readText())
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    companion object {
        const val SITE = "https://wakaaka.baepoyong.com"
        private const val MAX_BYTES = 16 shl 20
        val USER = Regex("[A-Za-z0-9_-]{3,32}")
    }
}

/** 프롬프트에서 쓰고 있는 `${이름`. [end]는 바꿀 곳의 끝 */
data class RefSlot(val start: Int, val end: Int, val query: String) {
    companion object {
        private val REST = Regex("""^[^{}$|\\,\n]*\}""")

        /** [caret]이 `${` 안에 있지 않으면 null */
        fun at(text: String, caret: Int): RefSlot? {
            val line = lineStart(text, caret)
            val start = text.substring(line, caret).lastIndexOf("\${").takeIf { it >= 0 }?.plus(line) ?: return null
            val query = text.substring(start + 2, caret)
            if (text.startsWith("#", line) || '}' in query || escaped(text, start)) return null
            return RefSlot(start, caret + (REST.find(text.substring(caret))?.value?.length ?: 0), query)
        }

        /** 바꾼 글과 새 커서 자리 */
        fun put(text: String, slot: RefSlot, wildcard: WildcardName): Pair<String, Int> {
            val head = text.substring(0, slot.start) + wildcard.text
            return head + text.substring(slot.end) to head.length
        }
    }
}

fun lineStart(text: String, at: Int) = if (at == 0) 0 else text.lastIndexOf('\n', at - 1) + 1

/** [at]의 글자 앞에 \가 붙어 글자 그대로 쓰이는지 */
fun escaped(text: String, at: Int): Boolean = (at - 1 downTo 0).takeWhile { text[it] == '\\' }.size % 2 == 1
