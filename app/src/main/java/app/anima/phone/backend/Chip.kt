package app.anima.phone.backend

/**
 * 모델은 Snapdragon 8 Gen 2(SM8550)의 NPU(HTP v73)에 맞춰 컴파일되어 있다. 더 새로운 NPU는 이전 세대용으로 컴파일한 것도 돌리므로,
 * 그보다 새로운 스냅드래곤 8 시리즈에서는 시험하지 않았다고 알리고 그대로 돌려 본다(호환 모드).
 */
enum class Chip {
    TESTED, COMPATIBLE, UNSUPPORTED;

    companion object {
        /** 8s Gen 3. fp16 연산이 모두 거절된다(PORTING.md) */
        private const val NO_FP16 = 8635
        private const val HOME = 8550

        /** [model] = `Build.SOC_MODEL`. `SM8850-AC`처럼 뒤에 글자가 붙기도 한다 */
        fun of(model: String): Chip {
            val number = Regex("""SM(8\d{3})(?!\d).*""").matchEntire(model)?.groupValues?.get(1)?.toInt() ?: return UNSUPPORTED
            return when {
                number == HOME -> TESTED
                number > HOME && number != NO_FP16 -> COMPATIBLE
                else -> UNSUPPORTED
            }
        }
    }
}
