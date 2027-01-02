package app.anima.phone.backend

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class ChipTest {
    @Test fun `8 Gen 2보다 새로운 스냅드래곤 8은 호환 모드로 돌린다`() {
        fun all(chip: Chip, vararg models: String) = models.forEach { assertEquals(it, chip, Chip.of(it)) }
        all(Chip.TESTED, "SM8550", "SM8550-AC")
        all(Chip.COMPATIBLE, "SM8650", "SM8650-AC", "SM8735", "SM8750", "SM8750P", "SM8850-AC", "SM8950")
        all(Chip.UNSUPPORTED, "SM8635", "SM8475", "SM8450", "SM7675", "SM85500", "s5e9945", "MT6989", "Tensor G4", "unknown", "")
    }

    @Test fun `안드로이드 17부터만 시스템 라이브러리를 먼저 찾는다`() {
        val libs = File("libs")
        assertEquals("libs:/vendor/lib64", libraryPath(libs, 36))
        assertEquals("libs:/system/lib64:/vendor/lib64", libraryPath(libs, 37))
    }
}
