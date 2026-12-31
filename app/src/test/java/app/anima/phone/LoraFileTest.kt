package app.anima.phone

import app.anima.phone.backend.LoraFile
import app.anima.phone.backend.LoraProblem
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LoraFileTest {
    private fun file(vararg tensors: Triple<String, List<Int>, ByteArray?>): File {
        var at = 0
        val head = tensors.joinToString(",", "{", "}") { (name, shape, data) ->
            val size = data?.size ?: (shape.fold(1, Int::times) * 2)
            """"$name":{"dtype":"${if (data == null) "BF16" else "F32"}","shape":$shape,"data_offsets":[$at,${at + size}]}""".also { at += size }
        }.toByteArray()
        return File.createTempFile("lora", ".safetensors").apply {
            deleteOnExit()
            outputStream().use { o ->
                o.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(head.size.toLong()).array())
                o.write(head)
                tensors.forEach { (_, shape, data) -> o.write(data ?: ByteArray(shape.fold(1, Int::times) * 2)) }
            }
        }
    }

    private fun f32(v: Float) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array()

    @Test fun `두 가지 이름 규칙과 alpha를 읽는다`() {
        val kohya = LoraFile.read(
            file(
                Triple("lora_unet_blocks_3_cross_attn_k_proj.lora_down.weight", listOf(4, 1024), null),
                Triple("lora_unet_blocks_3_cross_attn_k_proj.lora_up.weight", listOf(2048, 4), null),
                Triple("lora_unet_blocks_3_cross_attn_k_proj.alpha", emptyList(), f32(2f)),
                Triple("lora_te_layers_0_mlp_down_proj.lora_down.weight", listOf(4, 1024), null),
            ),
        )
        assertNull(kohya.problem)
        assertEquals(4, kohya.rank)
        assertEquals(listOf("3", "5", "BF16"), kohya.table.trim().split(" ").take(3))
        assertEquals(listOf("4", "2.0"), kohya.table.trim().split(" ").takeLast(2))
        val peft = LoraFile.read(
            file(
                Triple("diffusion_model.blocks.27.mlp.layer2.lora_A.weight", listOf(8, 8192), null),
                Triple("diffusion_model.blocks.27.mlp.layer2.lora_B.weight", listOf(2048, 8), null),
            ),
        )
        assertNull(peft.problem)
        assertEquals("27 9", peft.table.take(4))
        assertEquals("8.0", peft.table.trim().split(" ").last())
    }

    @Test fun `못 쓰는 파일은 이유를 댄다`() {
        val down = Triple("diffusion_model.blocks.0.mlp.layer1.lora_A.weight", listOf(8, 2048), null)
        val up = Triple("diffusion_model.blocks.0.mlp.layer1.lora_B.weight", listOf(8192, 8), null)
        assertNull(LoraFile.read(file(down, up)).problem)
        assertNotNull(LoraFile.read(file(down)).problem) // 짝이 없음
        assertNotNull(LoraFile.read(file(down, up, Triple("diffusion_model.blocks.39.mlp.layer1.lora_A.weight", listOf(8, 2048), null))).problem) // 40블록 모델용
        assertNotNull(LoraFile.read(file(down, up, Triple("diffusion_model.blocks.0.adaln_modulation_mlp.1.lora_A.weight", listOf(8, 2048), null))).problem) // 짝이 없음
        assertEquals(LoraProblem.OTHER_LAYERS, LoraFile.read(file(down, up, Triple("diffusion_model.blocks.0.adaln_modulation_mlp.3.lora_A.weight", listOf(8, 2048), null))).problem)
        assertNotNull(LoraFile.read(file(Triple("layers.0.attn.lora_A.weight", listOf(8, 2048), null))).problem)
        assertThrows(IOException::class.java) { LoraFile.read(File.createTempFile("other", ".png").apply { writeBytes(ByteArray(100) { 0x55 }) }) }
    }

    @Test fun `adaln 층은 두 이름 규칙 모두 읽고 랭크 상한에는 넣지 않는다`() {
        val peft = LoraFile.read(
            file(
                Triple("diffusion_model.blocks.0.mlp.layer1.lora_A.weight", listOf(8, 2048), null),
                Triple("diffusion_model.blocks.0.mlp.layer1.lora_B.weight", listOf(8192, 8), null),
                Triple("diffusion_model.blocks.0.adaln_modulation_self_attn.1.lora_A.weight", listOf(100, 2048), null),
                Triple("diffusion_model.blocks.0.adaln_modulation_self_attn.1.lora_B.weight", listOf(256, 100), null),
            ),
        )
        assertNull(peft.problem)
        assertEquals("adaln은 그래프의 자리를 쓰지 않는다", 8, peft.rank)
        assertEquals(listOf("0 8", "0 10"), peft.table.trim().lines().map { it.split(" ").take(2).joinToString(" ") })
        val kohya = LoraFile.read(
            file(
                Triple("lora_unet_blocks_3_adaln_modulation_mlp_2.lora_down.weight", listOf(16, 256), null),
                Triple("lora_unet_blocks_3_adaln_modulation_mlp_2.lora_up.weight", listOf(6144, 16), null),
            ),
        )
        assertNull(kohya.problem)
        assertEquals(16, kohya.rank)
        assertEquals("3 15", kohya.table.take(4))
    }

    /** PC에 시험용 LoRA가 있을 때만: 파이썬(uni/preptest.py)이 만든 표와 같은지 본다. */
    @Test fun `진짜 파일의 표가 PC에서 만든 표와 같다`() {
        fun rows(t: String) = t.trim().lines().map { it.split(" ") }.map { it.dropLast(1) + it.last().toFloat().toString() }
        for (name in listOf("blue", "qing")) {
            val dir = File("../work/app/prep")
            assumeTrue(File(dir, "$name.safetensors").exists())
            assertEquals(rows(File(dir, "$name.tab").readText()), rows(LoraFile.read(File(dir, "$name.safetensors")).table))
        }
        for ((name, path) in listOf("suoming" to "suoming_anima_v2", "lily" to "lily/lily_e24")) { // adaln이 든 것(uni/adalntest.py)
            val table = File("../work/adaln/test/$name.tab")
            val file = File("F:/ComfyUI/models/loras/anima/$path.safetensors")
            if (table.exists() && file.exists()) assertEquals(rows(table.readText()), rows(LoraFile.read(file).table))
        }
    }

    /** 0.3까지는 까닭을 글로 바꾸다가 자기를 끝없이 불러 앱이 꺼졌다 */
    @Test fun `못 쓰는 까닭마다 보여 줄 글이 있다`() {
        val res = RuntimeEnvironment.getApplication().resources
        for (p in LoraProblem.entries) assertTrue(p.name, p.msg(64).get(res).isNotBlank())
        assertTrue(LoraProblem.RANK.msg(64).get(res).contains("64"))
    }
}
