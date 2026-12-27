package app.anima.phone.backend

import android.content.Context
import android.content.res.Configuration
import app.anima.phone.Msg
import app.anima.phone.R
import java.util.Locale

/** 엔진(runner/engine.cpp, prep.h)이 `@fail`로 알리는 까닭 전부 */
private val ENGINE_WORDS = listOf(
    R.string.engine_load_died, R.string.fail_died, R.string.engine_load_failed, R.string.engine_npu_failed, R.string.engine_low_memory,
    R.string.engine_job, R.string.engine_model_name, R.string.engine_path, R.string.engine_references, R.string.engine_work_folder,
    R.string.engine_reference_cache, R.string.engine_reference_tokens, R.string.engine_plan, R.string.engine_plan_file, R.string.engine_size,
    R.string.engine_values, R.string.engine_reference_shape, R.string.fail_reference, R.string.engine_lora_type, R.string.engine_lora_size,
    R.string.engine_lora_space, R.string.engine_lora_rank, R.string.engine_lora_store,
)

private val ARG = Regex("""%\d\$[ds]""")

/** 엔진은 한국어로만 알리므로 같은 한국어 문구를 찾아 화면의 언어로 보인다. 모르는 글(C++ 예외 등)은 그대로 둔다. */
internal fun engineMsg(context: Context, said: String): Msg {
    val korean = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.KOREAN) }).resources
    for (id in ENGINE_WORDS) {
        val pattern = korean.getString(id).split(ARG).joinToString("(.+)") { Regex.escape(it) }
        val found = Regex(pattern).matchEntire(said) ?: continue
        return Msg.Res(id, found.groupValues.drop(1))
    }
    return Msg.Raw(said)
}
