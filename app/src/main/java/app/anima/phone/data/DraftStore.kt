package app.anima.phone.data

import android.content.Context
import android.net.Uri
import android.util.Size
import androidx.core.content.edit
import app.anima.phone.backend.Placement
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

/** 구도를 따라 그릴 그림. [kind] = ControlKind.id */
data class ControlItem(val image: Uri, val kind: String, val strength: Float = 1f, val enabled: Boolean = true, val place: Placement = Placement())

/**
 * 고치는 그림과 그 위에 칠한 층. 파일은 모두 [size]와 같은 크기이고, 고칠 때마다 새로 만든다(기다리는 그림이 옛것을 쓸 수 있다).
 * [hasRegion]과 [hasPen]은 칠한 것이 있는가로, 칠하는 동안에는 파일보다 앞서 바뀐다. [denoise]가 null이면 칠한 것에 맞춰 정한다.
 */
data class InpaintItem(
    val image: Uri, val size: Size, val sketch: Boolean, val region: Uri? = null, val pen: Uri? = null,
    val grow: Int = 16, val denoise: Float? = null, val hasRegion: Boolean = region != null, val hasPen: Boolean = pen != null,
) {
    val painted get() = hasPen || hasRegion && !sketch

    /** 색만 그렸으면 그린 것이 남게, 마스크를 칠했으면 새로 그리게 한다 */
    val strength get() = denoise ?: if (sketch) 0.8f else if (hasPen && !hasRegion) 0.6f else 1f
    val files get() = listOfNotNull(image, region, pen)
}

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
    val control: ControlItem? = null,
    /** 그림을 고치는 중이면 그 그림. [size]도 이 그림을 따른다 */
    val inpaint: InpaintItem? = null,
    /** 희소 어텐션. 못 쓰는 크기나 판을 고르는 동안에도 고른 것은 남는다 */
    val sparse: Boolean = false,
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
            .put("twoCharacters", d.twoCharacters).put("wildcards", JSONObject(d.wildcards)).put("count", d.count).put("sparse", d.sparse)
            .put("loras", JSONArray(d.loras.map {
                JSONObject().put("file", it.file.toString()).put("name", it.name).put("rank", it.rank)
                    .put("supported", it.supported).putOpt("reason", it.reason)
                    .put("strength", it.strength.toDouble()).put("enabled", it.enabled)
            }))
            .putOpt("control", d.control?.run {
                JSONObject().put("image", image.toString()).put("kind", kind).put("strength", strength.toDouble()).put("enabled", enabled)
                    .put("x", place.x.toDouble()).put("y", place.y.toDouble()).put("zoom", place.zoom.toDouble())
            })
            .putOpt("inpaint", d.inpaint?.run {
                JSONObject().put("image", image.toString()).put("size", size.toString()).put("sketch", sketch).put("grow", grow)
                    .putOpt("region", region?.toString()).putOpt("pen", pen?.toString()).putOpt("denoise", denoise?.toDouble())
            })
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
            sparse = o.optBoolean("sparse"),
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
            control = o.optJSONObject("control")?.let {
                ControlItem(
                    Uri.parse(it.getString("image")), it.getString("kind"), it.getDouble("strength").toFloat(), it.getBoolean("enabled"),
                    Placement(it.optDouble("x", 0.5).toFloat(), it.optDouble("y", 0.5).toFloat(), it.optDouble("zoom", 1.0).toFloat()),
                )
            },
            inpaint = o.optJSONObject("inpaint")?.let {
                InpaintItem(
                    Uri.parse(it.getString("image")), Size.parseSize(it.getString("size")), it.getBoolean("sketch"),
                    text("region", it)?.let(Uri::parse), text("pen", it)?.let(Uri::parse), it.getInt("grow"),
                    if (it.has("denoise")) it.getDouble("denoise").toFloat() else null,
                )
            },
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
