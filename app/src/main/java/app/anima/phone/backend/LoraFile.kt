package app.anima.phone.backend

import android.annotation.SuppressLint
import android.util.Half
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONException
import org.json.JSONObject

/** safetensors 머리말을 읽어, 엔진이 쓸 표(블록·모듈마다 A·B의 위치와 랭크, alpha)를 만든다. */
internal class LoraFile private constructor(val table: String, val rank: Int, val problem: String?) {
    private class Tensor(val type: String, val shape: List<Long>, val offset: Long)
    private class Parts(var down: Tensor? = null, var up: Tensor? = null, var alpha: Tensor? = null)

    companion object {
        private const val MAX_HEADER = 32L * 1024 * 1024
        private const val BLOCKS = 28

        // 순서는 runner/core.h의 RKS·IN·OU와 같다
        private val MODULES = listOf(
            "self_attn_q_proj", "self_attn_k_proj", "self_attn_v_proj", "self_attn_output_proj",
            "cross_attn_q_proj", "cross_attn_k_proj", "cross_attn_v_proj", "cross_attn_output_proj",
            "mlp_layer1", "mlp_layer2",
        )
        private val INPUTS = listOf(2048, 2048, 2048, 2048, 2048, 1024, 1024, 2048, 2048, 8192)
        private val OUTPUTS = listOf(2048, 2048, 2048, 2048, 2048, 2048, 2048, 2048, 8192, 2048)
        private val KEY = Regex(
            """^(?:lora_unet_|(?:base_model\.model\.)?(?:diffusion_model\.|transformer\.|model\.)?)blocks[._](\d+)[._](.+?)""" +
                """\.(lora_down|lora_A|lora_up|lora_B|alpha)(?:\.default)?(?:\.weight)?$""",
        )

        /** @throws IOException safetensors가 아닐 때 */
        fun read(file: File): LoraFile = RandomAccessFile(file, "r").use { f ->
            if (f.length() < 10) throw IOException("너무 짧음")
            val length = java.lang.Long.reverseBytes(f.readLong())
            if (length !in 2..minOf(MAX_HEADER, f.length() - 8)) throw IOException("머리말 길이가 이상함")
            val header = ByteArray(length.toInt()).also(f::readFully).toString(Charsets.UTF_8)
            try {
                parse(JSONObject(header), 8 + length) { scalar(f, it) }
            } catch (e: JSONException) {
                throw IOException(e)
            }
        }

        @SuppressLint("HalfFloat")
        private fun scalar(f: RandomAccessFile, t: Tensor): Float {
            f.seek(t.offset)
            val b = ByteBuffer.wrap(ByteArray(bytes(t.type)).also(f::readFully)).order(ByteOrder.LITTLE_ENDIAN)
            return when (t.type) {
                "F64" -> b.double.toFloat()
                "F32" -> b.float
                "BF16" -> Float.fromBits(b.short.toInt() shl 16)
                else -> Half.toFloat(b.short)
            }
        }

        private fun bytes(type: String) = when (type) {
            "F64" -> 8
            "F32" -> 4
            "F16", "BF16" -> 2
            else -> throw IOException("모르는 자료형 $type")
        }

        private fun parse(json: JSONObject, base: Long, scalar: (Tensor) -> Float): LoraFile {
            val parts = sortedMapOf<Pair<Int, Int>, Parts>(compareBy({ it.first }, { it.second }))
            var adaln = false
            var foreign = false
            for (key in json.keys()) {
                if (key == "__metadata__" || key.startsWith("lora_te") || key.startsWith("text_encoder")) continue
                val m = KEY.find(key)
                val block = m?.groupValues?.get(1)?.toInt()
                if (m == null || block == null || block >= BLOCKS) { foreign = true; continue }
                val module = MODULES.indexOf(m.groupValues[2].replace('.', '_'))
                if (module < 0) {
                    if (m.groupValues[2].startsWith("adaln")) adaln = true else foreign = true
                    continue
                }
                val o = json.getJSONObject(key)
                val shape = o.getJSONArray("shape").let { a -> List(a.length()) { a.getLong(it) } }
                val tensor = Tensor(o.getString("dtype"), shape, base + o.getJSONArray("data_offsets").getLong(0))
                val part = parts.getOrPut(block to module) { Parts() }
                when (m.groupValues[3]) {
                    "lora_down", "lora_A" -> part.down = tensor
                    "lora_up", "lora_B" -> part.up = tensor
                    else -> part.alpha = tensor
                }
            }
            val usable = parts.filterValues { it.down != null || it.up != null }
            val rank = usable.values.maxOfOrNull { it.down?.shape?.firstOrNull()?.toInt() ?: 0 } ?: 0
            fun no(why: String) = LoraFile("", rank, why)
            if (usable.isEmpty()) return no("이 모델(Anima 2B)에 맞는 LoRA 가중치가 없습니다.")
            if (foreign) return no("이 모델(Anima 2B)과 층 구조가 다르거나, 일반 LoRA가 아닌 형식입니다.")
            if (adaln) return no("adaln 층까지 학습한 LoRA는 아직 쓸 수 없습니다.")
            val table = StringBuilder()
            for ((at, p) in usable) {
                val (block, module) = at
                val a = p.down
                val b = p.up
                val r = a?.shape?.firstOrNull() ?: 0
                if (a == null || b == null || r < 1 || a.shape != listOf(r, INPUTS[module].toLong()) || b.shape != listOf(OUTPUTS[module].toLong(), r)) {
                    return no("LoRA 가중치의 크기가 이 모델과 맞지 않습니다.")
                }
                if (listOf(a, b).any { it.type !in setOf("F32", "F16", "BF16") }) return no("이 LoRA의 자료형은 읽을 수 없습니다.")
                val alpha = p.alpha?.let(scalar) ?: r.toFloat()
                table.append("$block $module ${a.type} ${a.offset} ${b.type} ${b.offset} $r $alpha\n")
            }
            return LoraFile(table.toString(), rank, null)
        }
    }
}
