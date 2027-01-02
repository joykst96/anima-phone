package app.anima.phone.data

import android.graphics.Bitmap
import app.anima.phone.backend.MAX_SEED
import app.anima.phone.backend.Stage
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class UsedLora(val name: String, val strength: Float)

/** [kind] = ControlKind.id */
data class UsedControl(val kind: String, val strength: Float)
data class UsedInpaint(val denoise: Float, val sketch: Boolean)

/** 펼치기 전에 사용자가 적은 글. [wildcards]는 쓴 `${이름}`마다의 와카아카 ID */
data class PromptSource(val prompt: String, val negativePrompt: String, val wildcards: Map<String, String>)

/** 생성 결과와 함께 남기는 설정 */
data class ResultInfo(
    /** 그림에 쓴 글. 와일드카드와 선택지는 이미 펼쳐져 있다 */
    val prompt: String,
    /** 안 썼으면 "" */
    val negativePrompt: String,
    val seed: Long,
    val planId: String,
    /** 그때의 이름. [planId]가 없어진 뒤에만 보인다 */
    val planLabel: String,
    /** 참조 그림마다 따라 한 것의 id(칸 순서). 참조 없이 만들었으면 빈 목록 */
    val refModes: List<String>,
    val loras: List<UsedLora>,
    val timings: Map<Stage, Long>,
    /** 글이 길어 뒤쪽이 그림에 반영되지 않았다 */
    val promptCut: Boolean = false,
    /** 캐릭터 그림들을 서로 다른 사람으로 읽었다 */
    val twoCharacters: Boolean = false,
    /** 판(ModelChoice)과 그때의 이름. 이름은 [modelId]가 없어진 뒤에만 보인다. 판이 하나뿐인 백엔드면 "" */
    val modelId: String = OLD_MODEL,
    val modelLabel: String = "",
    /** 적은 글과 그림에 쓴 글이 같으면 null */
    val source: PromptSource? = null,
    val control: UsedControl? = null,
    /** 인페인트로 만들었으면. 스케치가 아니면 고치기 전 그림([HistoryStore.beforeFile])도 남긴다 */
    val inpaint: UsedInpaint? = null,
    val sparse: Boolean = false,
)

/** 판을 고를 수 있기 전의 결과는 모두 이 판이다 */
private const val OLD_MODEL = "turbo-v0.2"

/** 0.2까지는 참조 방식의 id 대신 이름을 남겼다 */
private val OLD_MODES = mapOf("캐릭터" to "char", "캐릭터+스타일" to "char_style", "스타일" to "style")

data class HistoryEntry(val id: String, val createdAt: Long, val width: Int, val height: Int, val info: ResultInfo)

/** 결과 한 장 = 원본 png + 섬네일 jpg + 설정 json. 메모리에는 설정만 두고 그림은 볼 때 파일에서 읽는다. */
class HistoryStore(private val dir: File) {
    private val _entries = MutableStateFlow<List<HistoryEntry>>(emptyList())

    /** 최근 것이 앞 */
    val entries: StateFlow<List<HistoryEntry>> = _entries.asStateFlow()

    fun imageFile(id: String) = File(dir, "$id.png")
    fun thumbFile(id: String) = File(dir, "$id.jpg")
    fun beforeFile(id: String) = File(dir, "$id.before.png")
    private fun metaFile(id: String) = File(dir, "$id.json")

    suspend fun load() = withContext(Dispatchers.IO) {
        val found = dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            try {
                decode(f.nameWithoutExtension, JSONObject(f.readText())).takeIf { imageFile(it.id).exists() }
            } catch (_: JSONException) {
                null
            }
        }
        // 읽는 사이에 새로 추가된 것을 덮어쓰지 않는다.
        _entries.update { now -> (now + found).distinctBy { it.id }.sortedByDescending { it.createdAt } }
    }

    /** [before] = 고치기 전 그림의 파일 */
    suspend fun add(image: Bitmap, info: ResultInfo, before: File? = null): HistoryEntry = withContext(Dispatchers.IO) {
        val entry = HistoryEntry(UUID.randomUUID().toString(), System.currentTimeMillis(), image.width, image.height, info)
        try {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("폴더를 만들지 못함: $dir")
            write(imageFile(entry.id), image, Bitmap.CompressFormat.PNG)
            val scale = THUMB_SIZE.toFloat() / maxOf(image.width, image.height)
            val thumb = Bitmap.createScaledBitmap(
                image,
                (image.width * scale).toInt().coerceAtLeast(1),
                (image.height * scale).toInt().coerceAtLeast(1),
                true,
            )
            write(thumbFile(entry.id), thumb, Bitmap.CompressFormat.JPEG)
            before?.copyTo(beforeFile(entry.id))
            metaFile(entry.id).writeText(encode(entry).toString()) // 마지막에 써서 반쯤 저장된 것은 목록에 안 뜬다
        } catch (e: IOException) {
            deleteFiles(entry.id)
            throw e
        }
        _entries.update { listOf(entry) + it }
        entry
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        deleteFiles(id)
        _entries.update { list -> list.filterNot { it.id == id } }
    }

    private fun deleteFiles(id: String) {
        metaFile(id).delete()
        imageFile(id).delete()
        thumbFile(id).delete()
        beforeFile(id).delete()
    }

    private fun write(file: File, bitmap: Bitmap, format: Bitmap.CompressFormat) {
        file.outputStream().use { if (!bitmap.compress(format, 90, it)) throw IOException("그림을 쓰지 못함: $file") }
    }

    private fun encode(e: HistoryEntry) = JSONObject()
        .put("createdAt", e.createdAt).put("width", e.width).put("height", e.height)
        .put("prompt", e.info.prompt).put("negativePrompt", e.info.negativePrompt).put("seed", e.info.seed).put("promptCut", e.info.promptCut)
        .put("planId", e.info.planId).put("planLabel", e.info.planLabel).put("sparse", e.info.sparse)
        .put("modelId", e.info.modelId).put("modelLabel", e.info.modelLabel)
        .put("refModes", JSONArray(e.info.refModes)).put("twoCharacters", e.info.twoCharacters)
        .put("loras", JSONArray(e.info.loras.map { JSONObject().put("name", it.name).put("strength", it.strength.toDouble()) }))
        .put("timings", JSONObject(e.info.timings.mapKeys { it.key.name }))
        .putOpt("source", e.info.source?.let {
            JSONObject().put("prompt", it.prompt).put("negativePrompt", it.negativePrompt).put("wildcards", JSONObject(it.wildcards))
        })
        .putOpt("control", e.info.control?.let { JSONObject().put("kind", it.kind).put("strength", it.strength.toDouble()) })
        .putOpt("inpaint", e.info.inpaint?.let { JSONObject().put("denoise", it.denoise.toDouble()).put("sketch", it.sketch) })

    private fun decode(id: String, o: JSONObject): HistoryEntry {
        val loras = o.getJSONArray("loras")
        val timings = o.getJSONObject("timings")
        // 전에는 방식 이름 하나만 남겼고, '두 캐릭터'도 그중 하나였다(늘 두 장).
        val oldMode = if (o.has("refMode")) o.getString("refMode") else null
        val refModes = (o.optJSONArray("refModes")?.let { a -> List(a.length(), a::getString) }
            ?: if (oldMode == OLD_TWO) listOf("char", "char") else listOfNotNull(oldMode)).map { OLD_MODES[it] ?: it }
        return HistoryEntry(
            id, o.getLong("createdAt"), o.getInt("width"), o.getInt("height"),
            ResultInfo(
                prompt = o.getString("prompt"),
                negativePrompt = o.optString("negativePrompt"), // 이 값이 생기기 전의 결과는 ""
                seed = o.getLong("seed") and MAX_SEED, // 엔진은 원래 이만큼만 썼다. 그래서 같은 그림이다
                planId = o.getString("planId"),
                planLabel = o.getString("planLabel"),
                sparse = o.optBoolean("sparse"),
                refModes = refModes,
                loras = List(loras.length()) { i ->
                    loras.getJSONObject(i).let { UsedLora(it.getString("name"), it.getDouble("strength").toFloat()) }
                },
                timings = Stage.entries.filter { timings.has(it.name) }.associateWith { timings.getLong(it.name) },
                promptCut = o.optBoolean("promptCut"),
                twoCharacters = o.optBoolean("twoCharacters") || oldMode == OLD_TWO,
                modelId = o.optString("modelId", OLD_MODEL),
                modelLabel = o.optString("modelLabel"),
                source = o.optJSONObject("source")?.let { s ->
                    val ids = s.getJSONObject("wildcards")
                    PromptSource(s.getString("prompt"), s.getString("negativePrompt"), ids.keys().asSequence().associateWith { ids.getString(it) })
                },
                control = o.optJSONObject("control")?.let { UsedControl(it.getString("kind"), it.getDouble("strength").toFloat()) },
                inpaint = o.optJSONObject("inpaint")?.let { UsedInpaint(it.getDouble("denoise").toFloat(), it.getBoolean("sketch")) },
            ),
        )
    }

    private companion object {
        const val THUMB_SIZE = 384
        const val OLD_TWO = "두 캐릭터"
    }
}
