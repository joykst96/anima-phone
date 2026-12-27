package app.anima.phone.data

import android.content.Context
import android.net.Uri
import android.util.Size
import androidx.core.content.edit
import app.anima.phone.backend.Reference
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class LoraItem(
    val file: Uri,
    val name: String,
    val rank: Int,
    val supported: Boolean,
    /** LoraProblem의 이름. 0.2까지 저장한 것에는 그때 보여 준 글이 들어 있다 */
    val reason: String?,
    val strength: Float = 1f,
    val enabled: Boolean = false,
)

/** 만들기 화면의 입력값 */
data class Draft(
    val prompt: String = "",
    val negativePrompt: String = "",
    val size: Size? = null,
    val planId: String? = null,
    /** 고른 판(ModelChoice.id). 고른 적이 없으면 null이고, 그때는 바로 쓸 수 있는 첫 판을 쓴다 */
    val modelId: String? = null,
    val seedFixed: Boolean = false,
    val seedText: String = "",
    /** 칸 순서대로. 빈칸은 늘 뒤에만 있다 */
    val references: List<Reference> = emptyList(),
    val twoCharacters: Boolean = false,
    val loras: List<LoraItem> = emptyList(),
    /** 자동완성으로 고른 `${이름}`의 와일드카드 ID. 와카아카에서 이름이 바뀌어도 고른 것을 쓴다 */
    val wildcards: Map<String, String> = emptyMap(),
    /** 한 번에 만들 장수 */
    val count: Int = 1,
) {
    val enabledRank get() = loras.filter { it.enabled }.sumOf { it.rank }
}

/** 앱이 메모리에서 밀려나도 입력이 남게 한다. 생성 중 램이 빠듯해 자주 일어날 수 있다. */
class DraftStore(context: Context) {
    private val prefs = context.getSharedPreferences("draft", Context.MODE_PRIVATE)

    fun save(d: Draft) = prefs.edit {
        val o = JSONObject()
            .put("prompt", d.prompt).put("negativePrompt", d.negativePrompt).put("seedFixed", d.seedFixed).put("seedText", d.seedText)
            .putOpt("size", d.size?.toString()).putOpt("planId", d.planId).putOpt("modelId", d.modelId)
            .put("references", JSONArray(d.references.map { JSONObject().put("image", it.image.toString()).put("mode", it.mode) }))
            .put("twoCharacters", d.twoCharacters).put("wildcards", JSONObject(d.wildcards)).put("count", d.count)
            .put("loras", JSONArray(d.loras.map {
                JSONObject().put("file", it.file.toString()).put("name", it.name).put("rank", it.rank)
                    .put("supported", it.supported).putOpt("reason", it.reason)
                    .put("strength", it.strength.toDouble()).put("enabled", it.enabled)
            }))
        putString(KEY, o.toString())
    }

    fun load(): Draft {
        val o = try {
            JSONObject(prefs.getString(KEY, null) ?: return Draft())
        } catch (_: JSONException) {
            return Draft()
        }
        fun text(key: String, from: JSONObject = o) = if (from.has(key)) from.getString(key) else null
        val loras = o.getJSONArray("loras")
        return Draft(
            prompt = o.getString("prompt"),
            negativePrompt = o.optString("negativePrompt"), // 이 값이 생기기 전에 저장한 것은 ""
            size = text("size")?.let(Size::parseSize),
            planId = text("planId"),
            modelId = text("modelId"),
            seedFixed = o.getBoolean("seedFixed"),
            seedText = o.getString("seedText"),
            references = references(o),
            twoCharacters = o.optBoolean("twoCharacters") || text("refModeId") == OLD_TWO,
            loras = List(loras.length()) { i ->
                val l = loras.getJSONObject(i)
                LoraItem(
                    Uri.parse(l.getString("file")), l.getString("name"), l.getInt("rank"), l.getBoolean("supported"),
                    text("reason", l), l.getDouble("strength").toFloat(), l.getBoolean("enabled"),
                )
            },
            wildcards = o.optJSONObject("wildcards")?.run { keys().asSequence().associateWith { getString(it) } }.orEmpty(),
            count = o.optInt("count", 1).coerceIn(1, 20),
        )
    }

    /**
     * 전에는 그림 주소만 늘어놓고 방식은 refModeId 하나로 함께 썼다.
     * 그때 한 장짜리 방식은 첫 장만 썼으므로, 안 보이게 남아 있던 둘째 장은 옮기지 않는다.
     */
    private fun references(o: JSONObject): List<Reference> {
        val a = o.optJSONArray("references") ?: return emptyList()
        val oldMode = o.optString("refModeId")
        val all = List(a.length()) { i ->
            a.optJSONObject(i)?.let { Reference(Uri.parse(it.getString("image")), it.getString("mode")) }
                ?: Reference(Uri.parse(a.getString(i)), if (oldMode == OLD_TWO || oldMode.isEmpty()) "char" else oldMode)
        }
        return if (oldMode.isEmpty() || oldMode == OLD_TWO) all else all.take(1)
    }

    private companion object {
        const val KEY = "json"
        const val OLD_TWO = "char_duo"
    }
}
