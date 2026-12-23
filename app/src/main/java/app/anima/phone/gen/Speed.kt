package app.anima.phone.gen

/** 받는 속도. 최근 [WINDOW]ms의 평균이고, 첫 값은 전에 받아 둔 양이라 기준으로만 쓴다. */
internal class Speed {
    private class Seen(val at: Long, val bytes: Long)

    private val seen = ArrayDeque<Seen>()

    fun add(now: Long, bytes: Long) {
        // 파일을 처음부터 다시 받거나, 오래 끊겼다 이어지면 새로 잰다.
        seen.lastOrNull()?.let { if (bytes < it.bytes || now - it.at > WINDOW) seen.clear() }
        seen += Seen(now, bytes)
    }

    /** 초당 바이트. 아직 모르면 null, 한동안 하나도 못 받았으면 0 */
    fun at(now: Long): Long? {
        while (seen.size > 1 && now - seen[1].at >= WINDOW) seen.removeFirst()
        val first = seen.firstOrNull() ?: return null
        if (now - first.at < SETTLE) return null
        return (seen.last().bytes - first.bytes) * 1000 / (now - first.at)
    }

    private companion object {
        const val WINDOW = 8_000L
        const val SETTLE = 2_000L
    }
}
