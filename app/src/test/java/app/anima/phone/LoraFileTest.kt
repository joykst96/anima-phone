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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
        assertNotNull(LoraFile.read(file(down, up, Triple("diffusion_model.blocks.0.adaln_modulation_mlp.1.lora_A.weight", listOf(8, 2048), null))).problem)
        assertNotNull(LoraFile.read(file(Triple("layers.0.attn.lora_A.weight", listOf(8, 2048), null))).problem)
        assertThrows(IOException::class.java) { LoraFile.read(File.createTempFile("other", ".png").apply { writeBytes(ByteArray(100) { 0x55 }) }) }
    }

    /** PC에 시험용 LoRA가 있을 때만: 파이썬(uni/preptest.py)이 만든 표와 같은지 본다. */
    @Test fun `진짜 파일의 표가 PC에서 만든 표와 같다`() {
        for (name in listOf("blue", "qing")) {
            val dir = File("../work/app/prep")
            assumeTrue(File(dir, "$name.safetensors").exists())
            fun rows(t: String) = t.trim().lines().map { it.split(" ") }.map { it.dropLast(1) + it.last().toFloat().toString() }
            assertEquals(rows(File(dir, "$name.tab").readText()), rows(LoraFile.read(File(dir, "$name.safetensors")).table))
        }
        val adaln = File("F:/ComfyUI/models/loras/anima/suoming_anima_v2.safetensors")
        if (adaln.exists()) assertEquals(LoraProblem.ADALN, LoraFile.read(adaln).problem)
    }
}
