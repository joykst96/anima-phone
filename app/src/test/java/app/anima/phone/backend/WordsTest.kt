package app.anima.phone.backend

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.Msg
import app.anima.phone.shown
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 백엔드가 주는 id와 글이 화면의 언어로 바뀌는지 */
@RunWith(RobolectricTestRunner::class)
class WordsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `엔진이 알리는 까닭은 모두 아는 문구다`() {
        // 소스의 한글 글은 모두 까닭이다. "글" + 값 + "글"은 값을 12로 채운다
        val said = File("../runner").listFiles { f -> f.extension in listOf("cpp", "h") }!!.flatMap { file ->
            val code = file.readText().replace(Regex("""(^|\s)//.*"""), "").replace(Regex("""/\*.*?\*/"""), "").replace(Regex("""(?<=[가-힣(] ?)" \+ [^+;"]+ \+ "(?=[^"]*[가-힣)])"""), "12")
            Regex(""""([^"]*[가-힣][^"]*)"""").findAll(code).map { it.groupValues[1] }
        }.toSet()
        assertEquals("$said", 23, said.size)
        for (text in said) {
            val msg = engineMsg(context, text)
            assertTrue("strings.xml에 없는 글: $text", msg is Msg.Res)
            assertEquals(text, msg.shown)
        }
        assertEquals(Msg.Raw("bad alloc"), engineMsg(context, "bad alloc"))
    }

    @Test fun `이제 없는 판이나 방식은 그때 적어 둔 이름으로 보인다`() {
        assertEquals(listOf("터보 1.2b", "옛 판", "x"), listOf(Names.model("turbo-v1.2b", "옛 이름"), Names.model("x", "옛 판"), Names.model("x")).map { it.shown })
        assertEquals(listOf("켬", "빠르게"), listOf(Names.plan("sp8", "빠르게"), Names.plan("p", "빠르게")).map { it.shown })
        assertEquals(listOf("캐릭터+스타일", "두 사람"), listOf(Names.mode("char_style"), Names.mode("두 사람")).map { it.shown })
    }
}
