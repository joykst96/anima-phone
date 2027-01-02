package app.anima.phone

import android.app.Application
import android.content.res.Configuration
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.BackendProvider
import app.anima.phone.data.DraftStore
import app.anima.phone.data.HistoryStore
import app.anima.phone.data.ImageExporter
import app.anima.phone.data.LicenseStore
import app.anima.phone.data.ReferenceStore
import app.anima.phone.data.SettingsStore
import app.anima.phone.data.TagStore
import app.anima.phone.data.UpdateCheck
import app.anima.phone.gen.Connection
import app.anima.phone.gen.GenerationController
import app.anima.phone.gen.GenerationService
import app.anima.phone.gen.ModelImporter
import app.anima.phone.wildcard.Wildcards
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 화면보다 오래 사는 것들을 여기 둔다. */
open class AnimaApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val backend: AnimaBackend by lazy { createBackend() }
    val history by lazy { HistoryStore(File(filesDir, "history")) }
    val exporter by lazy { ImageExporter(this, history) }
    val drafts by lazy { DraftStore(this) }
    val references by lazy { ReferenceStore(this) }
    val licenses by lazy { LicenseStore(assets) }
    val tags by lazy { TagStore(assets) { getString(R.string.language) != "ko" } }
    val settings by lazy { SettingsStore(this) }
    val wildcards by lazy { Wildcards(scope, File(filesDir, "wildcards"), wildcardServer) { settings.wakaakaUser } }
    val updates by lazy { UpdateCheck(updateServer, packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()) }
    val controller by lazy { GenerationController(scope, backend, history, File(filesDir, "generating")) { GenerationService.start(this) } }
    val importer by lazy {
        ModelImporter(scope, backend, contentResolver, File(filesDir, "downloading"), { Connection.now(this) }) {
            GenerationService.start(this, importing = true)
        }
    }

    /** 화면이 보이는 동안은 완료 알림을 띄우지 않는다. */
    var inForeground = false

    protected open val wildcardServer get() = Wildcards.SITE
    protected open val updateServer get() = UpdateCheck.SERVER
    protected open fun createBackend(): AnimaBackend = BackendProvider.create(this)

    override fun onCreate() {
        super.onCreate()
        GenerationService.createChannels(this)
        scope.launch { history.load() }
    }

    /** 시스템 설정에 보이는 알림 채널의 이름도 바뀐 언어를 따르게 한다. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        GenerationService.createChannels(this)
    }
}
