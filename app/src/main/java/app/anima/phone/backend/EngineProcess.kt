package app.anima.phone.backend

import android.os.Build
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.channels.Channel

/**
 * NPU 엔진(runner/engine.cpp) 프로세스 하나. 그림 한 장을 그리고 끝난다. 앱이 죽으면 표준 입력이 끊겨 엔진도 스스로 끝난다.
 * [lines]는 엔진이 보낸 줄이고, 엔진이 끝나면 닫힌다.
 */
internal class EngineProcess(libs: File, models: File, work: File, job: File, private val log: (String) -> Unit) {
    val lines = Channel<String>(Channel.UNLIMITED)
    private val process: Process
    @Volatile private var pid = 0

    init {
        // 퀄컴 라이브러리가 찾는 libcdsprpc.so는 폰의 /vendor/lib64에 있다. 매니페스트의 uses-native-library는 앱 프로세스에만 통한다.
        process = ProcessBuilder("$libs/libanima_engine.so", models.path, work.path, job.path).redirectErrorStream(true).apply {
            environment()["LD_LIBRARY_PATH"] = libraryPath(libs, Build.VERSION.SDK_INT)
            environment()["ADSP_LIBRARY_PATH"] = libs.path
        }.start()
        thread(name = "anima-engine") {
            try {
                process.inputStream.bufferedReader().forEachLine {
                    if (it.startsWith("@pid ")) pid = it.substring(5).toInt()
                    log(it)
                    lines.trySend(it)
                }
            } catch (_: IOException) {
                // 강제로 끝낼 때 스트림이 먼저 닫힌다
            }
            log("exit ${process.waitFor()}")
            lines.close()
        }
    }

    /** 아직 돌고 있으면 취소하고, 끝날 때까지 기다린다. 대답이 없으면 강제로 끝낸다. */
    fun stop() {
        try {
            process.outputStream.run { write("cancel\n".toByteArray()); flush() }
        } catch (_: IOException) {
            // 이미 끝났다
        }
        if (process.waitFor(10, TimeUnit.SECONDS)) return
        // Process.destroyForcibly는 안드로이드에서 SIGTERM이라 멈춘 엔진에는 듣지 않고, 읽는 중인 출력을 닫으려다 같이 멈춘다(폰에서 확인)
        if (pid > 0) android.os.Process.killProcess(pid) else process.destroy()
        process.waitFor(2, TimeUnit.SECONDS)
    }
}

/** 안드로이드 17부터는 /vendor/lib64의 libc++.so가 시스템의 liblog.so와 맞지 않아, 시스템 것을 먼저 찾게 한다. */
internal fun libraryPath(libs: File, sdk: Int) = if (sdk >= 37) "$libs:/system/lib64:/vendor/lib64" else "$libs:/vendor/lib64"
