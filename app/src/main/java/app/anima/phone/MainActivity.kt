package app.anima.phone

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.anima.phone.gen.GenerationService
import app.anima.phone.ui.AnimaApp
import app.anima.phone.ui.AnimaTheme

class MainActivity : ComponentActivity() {
    private val app get() = application as AnimaApplication

    /** 창 전체의 단축키(ui/Wide.kt의 OnKey). 뒤의 것이 먼저 받는다. */
    val keys = mutableListOf<(KeyEvent) -> Boolean>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lockPhone()
        enableEdgeToEdge()
        setContent { AnimaTheme { AnimaApp() } }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        lockPhone()
    }

    /** 폰 화면에서는 세로로만 쓴다. DeX처럼 큰 화면에서는 창을 마음대로 늘리게 둔다. 창이 아니라 화면의 크기로 가른다. */
    private fun lockPhone() {
        val screen = windowManager.maximumWindowMetrics.bounds
        val phone = minOf(screen.width(), screen.height()) / resources.displayMetrics.density < 600
        requestedOrientation = if (phone) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    @SuppressLint("RestrictedApi") // Activity의 공개 함수인데 androidx가 재정의한 것에 붙은 표시 때문에 걸린다
    override fun dispatchKeyEvent(event: KeyEvent) = keys.toList().asReversed().any { it(event) } || super.dispatchKeyEvent(event)

    override fun onStart() {
        super.onStart()
        app.inForeground = true
        getSystemService(NotificationManager::class.java).cancel(GenerationService.RESULT_ID)
    }

    override fun onStop() {
        app.inForeground = false
        super.onStop()
    }
}
