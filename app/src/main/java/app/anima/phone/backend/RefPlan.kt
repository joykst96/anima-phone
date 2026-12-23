package app.anima.phone.backend

/**
 * 참조 그림 하나를 엔진이 어떻게 읽을지. [tokens] = 쓸 자리(그림 크기를 정한다), [bias] = 어텐션 점수에 더할 값(ln 2면 자리가 두 배인 것과 같다).
 * 자리는 모델을 컴파일할 때 정해진 [TOTAL]개를 모든 참조가 나눠 쓴다.
 */
internal data class RefShare(val tokens: Int, val bias: Float)

internal object RefPlan {
    const val TOTAL = 1024
    const val MAX_IMAGES = 3
    const val MAX_CHARACTERS = 2 // '두 캐릭터'일 때 캐릭터를 맡는 그림 수

    /**
     * [style] = 그림마다 스타일만 따라 하는가.
     * 한 종류뿐이면 똑같이 나눈다. 섞이면 스타일에 절반 이상을 주고 더 세게 읽는다: 캐릭터는 자리가 줄어도 유지되지만 스타일은 바로 약해진다.
     * 스타일을 세게 읽는 만큼 캐릭터도 올려야 옷 색이 바뀌지 않는다
     */
    fun shares(style: List<Boolean>): List<RefShare> {
        val styles = style.count { it }
        val characters = style.size - styles
        if (styles == 0 || characters == 0) return style.map { RefShare(TOTAL / style.size, 0f) }
        val forStyle = RefShare((if (styles == 1) TOTAL / 2 else TOTAL * 3 / 4) / styles, 1.1f)
        val rest = (TOTAL - forStyle.tokens * styles) / characters
        val forCharacter = RefShare(rest, if (rest < TOTAL / 2) 0.69f else 0f)
        return style.map { if (it) forStyle else forCharacter }
    }
}
