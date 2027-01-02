package app.anima.phone

import app.anima.phone.backend.libraryPath
import android.os.Build
import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.Size
import android.view.WindowManager
import android.widget.TextView
import app.anima.phone.backend.GenRequest
import app.anima.phone.backend.LoraUse
import app.anima.phone.backend.ModelDownload
import app.anima.phone.backend.ModelStore
import app.anima.phone.backend.Reference
import app.anima.phone.gen.GenJob
import app.anima.phone.gen.GenState
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 디버그 빌드에만 있는 시험용. 결과는 로그(AnimaProbe)로 본다.
 * cmd = 엔진 실행 파일을 앱 권한으로 돌린다. prompt = 앱과 같은 길(생성 관리자 + 포그라운드 서비스)로 한 장 그린다(neg·mode·refs·loras·seed·cancel·size(가로x세로)·model은 선택, 여러 개는 쉼표로).
 */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return finish() // 앱이 종료됐다가 시스템이 되살린 것. 시험을 다시 돌리지 않는다
        // 잠긴 폰에서도 "앱이 보이는 상태"를 시험할 수 있게 잠금 화면 위에 뜬다. show=0이면 보통 화면처럼 가려진다
        if (intent.getStringExtra("show") != "0") {
            setShowWhenLocked(true)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        setContentView(TextView(this).apply { text = "NPU 시험 중" })
        intent.getStringExtra("cmd")?.let { return run(it.split(" ")) }
        intent.getStringExtra("prompt")?.let { return draw(it) }
        intent.getStringExtra("download")?.let { return download(it) }
        intent.getStringExtra("fetch")?.let { return models(it, remove = false) }
        intent.getStringExtra("remove")?.let { return models(it, remove = true) }
        finish()
    }

    private fun run(cmd: List<String>) {
        val lib = applicationInfo.nativeLibraryDir
        thread {
            try {
                val p = ProcessBuilder(listOf("$lib/libanima_${cmd[0]}.so") + cmd.drop(1)).redirectErrorStream(true)
                    .apply { environment()["LD_LIBRARY_PATH"] = libraryPath(File(lib), Build.VERSION.SDK_INT); environment()["ADSP_LIBRARY_PATH"] = lib }.start()
                p.inputStream.bufferedReader().forEachLine { log(it) }
                log("exit=${p.waitFor()}")
            } catch (e: Exception) {
                Log.e(TAG, "failed", e)
            }
        }
    }

    /** 앱의 모델은 건드리지 않고 받기만 시험한다. "주소 해시 크기 경로"를 캐시 폴더로 받는다. */
    private fun download(what: String) {
        val (base, sha, size, path) = what.split(" ")
        val dir = File(cacheDir, "download-test")
        val store = ModelStore(dir, listOf(ModelStore.Entry(sha, size.toLong(), path)))
        (application as AnimaApplication).scope.launch {
            val t = System.nanoTime()
            withTimeoutOrNull(intent.getStringExtra("cancel")?.toLong()?.times(1000) ?: Long.MAX_VALUE) { store.download(ModelDownload(base)).collect { log("$it") } } ?: log("cancelled")
            log("%.1f s missing=%d parts=%s".format((System.nanoTime() - t) / 1e9, store.missing().size, dir.walk().filter { it.name.endsWith(".part") }.map { it.length() }.toList()))
            if (intent.getStringExtra("keep") != "1") dir.deleteRecursively()
            log("exit=0")
        }
    }

    /** 앱의 모델 폴더에 판 하나를 실제 주소에서 받거나(fetch) 지운다(remove). */
    private fun models(id: String, remove: Boolean) {
        val backend = (application as AnimaApplication).backend
        (application as AnimaApplication).scope.launch {
            val t = System.nanoTime()
            if (remove) log("removed=${backend.deleteModel(id)}")
            else backend.downloadModels(id).collect { log("$it") }
            log("%.1f s".format((System.nanoTime() - t) / 1e9))
            backend.capabilities().models.forEach { log("${it.id} ready=${it.ready} missing=${it.missingBytes}") }
            log("exit=0")
        }
    }

    private fun draw(prompt: String) {
        val app = application as AnimaApplication
        fun files(key: String) = intent.getStringExtra(key)?.split(",").orEmpty().map { Uri.fromFile(File(it)) }
        val modes = intent.getStringExtra("mode")?.split(",").orEmpty() // refs와 순서가 같다. 하나만 주면 모두에 쓴다
        val refs = files("refs").mapIndexed { i, uri -> Reference(uri, modes.getOrElse(i) { modes.last() }) }
        val request = GenRequest(
            prompt, intent.getStringExtra("seed")?.toLong() ?: 42, Size.parseSize(intent.getStringExtra("size") ?: "1024x1024"), "sp8",
            refs, files("loras").map { LoraUse(it, 1f) },
            intent.getStringExtra("neg").orEmpty(), intent.getStringExtra("two") == "1", intent.getStringExtra("model").orEmpty(),
        )
        app.scope.launch {
            val caps = app.backend.capabilities()
            log("ready=${caps.modelReady} missing=${caps.missingFiles.size}")
            request.loras.forEach { log("${app.backend.inspectLora(it.file)}") }
            val seconds = app.backend.estimateSeconds(request)
            log("estimate $seconds s")
            app.controller.start(GenJob(request, caps.plans.first(), refs.mapNotNull { r -> caps.refModes.find { it.id == r.mode } }, emptyList(), seconds))
            intent.getStringExtra("cancel")?.let { s -> launch { delay(s.toLong() * 1000); log("cancel"); app.controller.cancel() } }
            val end = app.controller.state.first { state ->
                (state as? GenState.Running)?.progress?.let { log("$it") }
                state !is GenState.Running
            }
            log("$end")
            // 시험 그림은 앱의 이전 결과에 남기지 않는다
            if (end is GenState.Done) {
                app.history.imageFile(end.entry.id).copyTo(File(filesDir, "probe.png"), overwrite = true)
                app.history.delete(end.entry.id)
            }
            app.controller.acknowledge()
            log("exit=0")
        }
    }

    private fun log(line: String) {
        Log.i(TAG, line)
    }

    private companion object {
        const val TAG = "AnimaProbe"
    }
}
