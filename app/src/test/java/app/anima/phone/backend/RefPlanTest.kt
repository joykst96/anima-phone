package app.anima.phone.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RefPlanTest {
    @Test fun `한 종류면 똑같이 나누고 세기를 건드리지 않는다`() {
        assertEquals(listOf(RefShare(1024, 0f)), RefPlan.shares(listOf(false)))
        assertEquals(listOf(RefShare(1024, 0f)), RefPlan.shares(listOf(true)))
        assertEquals(List(2) { RefShare(512, 0f) }, RefPlan.shares(listOf(false, false)))
        assertEquals(List(3) { RefShare(341, 0f) }, RefPlan.shares(List(3) { false }))
        assertTrue(RefPlan.shares(emptyList()).isEmpty())
    }

    @Test fun `섞이면 스타일에 더 주고 순서를 지킨다`() {
        assertEquals(listOf(RefShare(512, 1.1f), RefShare(512, 0f)), RefPlan.shares(listOf(true, false)))
        assertEquals(listOf(RefShare(256, 0.69f), RefShare(512, 1.1f), RefShare(256, 0.69f)), RefPlan.shares(listOf(false, true, false)))
        assertEquals(listOf(RefShare(384, 1.1f), RefShare(384, 1.1f), RefShare(256, 0.69f)), RefPlan.shares(listOf(true, true, false)))
    }

    @Test fun `어떤 조합도 자리를 넘지 않는다`() {
        for (n in 1..RefPlan.MAX_IMAGES) for (bits in 0 until (1 shl n)) {
            assertTrue(RefPlan.shares(List(n) { bits shr it and 1 == 1 }).sumOf { it.tokens } <= RefPlan.TOTAL)
        }
    }
}
