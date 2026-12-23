package app.anima.phone.backend

import android.content.Context

/** 백엔드를 고르는 유일한 자리. [FakeBackend]는 NPU 없이 화면을 볼 때와 시험에서 쓴다. */
object BackendProvider {
    fun create(context: Context): AnimaBackend = NpuBackend(context)
}
