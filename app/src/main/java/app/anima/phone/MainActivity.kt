package app.anima.phone

import android.app.NotificationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.anima.phone.gen.GenerationService
import app.anima.phone.ui.AnimaApp
import app.anima.phone.ui.AnimaTheme

class MainActivity : ComponentActivity() {
    private val app get() = application as AnimaApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AnimaTheme { AnimaApp() } }
    }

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
