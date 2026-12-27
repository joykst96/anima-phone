package app.anima.phone

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.Names
import app.anima.phone.backend.Reference
import app.anima.phone.data.Draft
import app.anima.phone.data.DraftStore
import app.anima.phone.data.HistoryStore
import app.anima.phone.data.ResultInfo
import app.anima.phone.data.UsedLora
import app.anima.phone.backend.Stage
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 저장한 것을 다시 읽기. 부정 프롬프트가 없던 때의 파일도 읽혀야 한다. */
@RunWith(RobolectricTestRunner::class)
class StoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `입력을 저장하고 예전 입력도 읽는다`() {
        val draft = Draft(prompt = "a", negativePrompt = "lowres,\n(bad hands:1.5)", seedFixed = true, seedText = "7",
            references = listOf(Reference(Uri.parse("file:///a"), "char"), Reference(Uri.parse("file:///b"), "style")), twoCharacters = true)
        DraftStore(context).save(draft)
        assertEquals(draft, DraftStore(context).load())

        val prefs = context.getSharedPreferences("draft", Context.MODE_PRIVATE)
        val old = JSONObject(prefs.getString("json", null)!!)
        assertTrue(old.remove("negativePrompt") != null)
        prefs.edit().putString("json", old.toString()).commit()
        assertEquals(draft.copy(negativePrompt = ""), DraftStore(context).load())
    }

    /** 초안 7까지의 모양: 주소만 늘어놓고 방식은 하나 */
    private fun loadOld(mode: String?, vararg images: String): Draft {
        DraftStore(context).save(Draft(prompt = "a"))
        val prefs = context.getSharedPreferences("draft", Context.MODE_PRIVATE)
        val old = JSONObject(prefs.getString("json", null)!!).put("references", JSONArray(images.toList())).putOpt("refModeId", mode)
        old.remove("twoCharacters")
        prefs.edit().putString("json", old.toString()).commit()
        return DraftStore(context).load()
    }

    @Test fun `예전 참조 입력을 그림마다의 모드로 옮긴다`() {
        fun refs(vararg r: Pair<String, String>) = r.map { (image, mode) -> Reference(Uri.parse(image), mode) }
        assertEquals(
            Draft(prompt = "a", references = refs("file:///a" to "char", "file:///b" to "char"), twoCharacters = true),
            loadOld("char_duo", "file:///a", "file:///b"),
        )
        assertEquals("그때 안 쓰던 둘째 장은 버린다", Draft(prompt = "a", references = refs("file:///a" to "style")), loadOld("style", "file:///a", "file:///b"))
        assertEquals(Draft(prompt = "a"), loadOld("char"))
        assertEquals(Draft(prompt = "a", references = refs("file:///a" to "char")), loadOld(null, "file:///a"))
    }

    @Test fun `예전 결과의 참조 방식을 읽는다`() = runBlocking {
        val dir = File(context.filesDir, "store-old")
        val info = ResultInfo("a", "", 7, "sp8", "기본", listOf("char", "style"), emptyList(), mapOf(Stage.SAMPLE to 5L), twoCharacters = true)
        val saved = HistoryStore(dir).add(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888), info)
        // 0.2까지는 id 대신 이름을 남겼다
        val names = File(dir, "${saved.id}.json").run { JSONObject(readText()).put("refModes", JSONArray(listOf("캐릭터", "캐릭터+스타일", "스타일", "이제 없는 것"))).also { writeText(it.toString()) } }
        assertEquals(listOf("char", "char_style", "style", "이제 없는 것"), HistoryStore(dir).apply { load() }.entries.value.single().info.refModes)
        File(dir, "${saved.id}.json").writeText(names.put("refModes", JSONArray(info.refModes)).toString())
        suspend fun old(mode: String?): Pair<List<String>, Boolean> {
            val file = File(dir, "${saved.id}.json")
            val o = JSONObject(file.readText()).putOpt("refMode", mode)
            o.remove("refModes")
            o.remove("twoCharacters")
            if (mode == null) o.remove("refMode")
            file.writeText(o.toString())
            return HistoryStore(dir).apply { load() }.entries.value.single().info.let { it.refModes to it.twoCharacters }
        }
        assertEquals(info, HistoryStore(dir).apply { load() }.entries.value.single().info)
        assertEquals(listOf("char", "char") to true, old("두 캐릭터"))
        assertEquals(listOf("style") to false, old("스타일"))
        assertEquals(emptyList<String>() to false, old(null))
    }

    @Test fun `결과를 저장하고 예전 결과도 읽는다`() = runBlocking {
        val dir = File(context.filesDir, "store-test")
        val info = ResultInfo("a", "lowres", 7, "sp8", "기본", listOf("char"), listOf(UsedLora("face", 0.8f)), mapOf(Stage.SAMPLE to 5L), promptCut = true, modelId = "turbo-v1.2b", modelLabel = "터보 1.2b")
        val saved = HistoryStore(dir).add(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888), info)
        suspend fun reload() = HistoryStore(dir).apply { load() }.entries.value.single()
        assertEquals(saved, reload())

        val file = File(dir, "${saved.id}.json")
        val old = JSONObject(file.readText())
        assertTrue(old.remove("negativePrompt") != null)
        assertTrue(old.remove("promptCut") != null)
        assertTrue(old.remove("modelId") != null && old.remove("modelLabel") != null)
        old.put("seed", (3L shl 32) + 7) // 32비트를 넘는 예전 시드는 엔진이 실제로 쓴 값으로 읽는다
        file.writeText(old.toString())
        assertEquals(saved.copy(info = info.copy(negativePrompt = "", promptCut = false, modelId = "turbo-v0.2", modelLabel = "")), reload())
        assertEquals("터보 0.2", Names.model("turbo-v0.2").shown)
    }
}
