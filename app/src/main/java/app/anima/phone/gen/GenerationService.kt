package app.anima.phone.gen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.anima.phone.AnimaApplication
import app.anima.phone.MainActivity
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.counted
import app.anima.phone.join
import app.anima.phone.msg
import app.anima.phone.sentences
import app.anima.phone.ui.importLabel
import app.anima.phone.ui.importTitle
import app.anima.phone.ui.paceLabel
import app.anima.phone.ui.progressLabel
import app.anima.phone.ui.queueTitle
import app.anima.phone.ui.title
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 생성이나 모델 준비(받기·넣기)가 도는 동안 프로세스와 CPU를 붙잡고 진행 알림을 띄운다. 일 자체는 [GenerationController]와 [ModelImporter]가 한다.
 * 둘은 동시에 돌지 않아서 서비스와 알림을 같이 쓴다.
 */
class GenerationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as AnimaApplication
    private var watching: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeUntil = 0L
    private var wifiLock: WifiManager.WifiLock? = null
    private var importing = false // 이번에 맡은 일이 모델 받기나 넣기인가
    private var shown: Any? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_CANCEL) importing = intent?.action == ACTION_IMPORT
        // 일이 이미 끝났더라도, 포그라운드로 시작된 서비스는 알림을 한 번은 띄워야 한다.
        ServiceCompat.startForeground(
            this, PROGRESS_ID, progressNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        if (intent?.action == ACTION_CANCEL) {
            app.controller.cancel()
            app.importer.cancel()
        }
        if (watching == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anima:generate").apply { setReferenceCounted(false) }
            stayAwake()
            watching = scope.launch { combine(app.controller.state, app.importer.state, ::Pair).collect { (gen, models) -> onState(gen, models) } }
        }
        return START_NOT_STICKY
    }

    /** 일이 멎은 채 배터리를 쓰지 않게 한도를 두고, 여러 장을 그리거나 받는 일은 더 길 수 있어 진행이 있을 때마다 늘린다. */
    private fun stayAwake() {
        val now = SystemClock.elapsedRealtime()
        if (now < wakeUntil - WAKE_LIMIT_MILLIS + WAKE_RENEW_MILLIS) return
        wakeUntil = now + WAKE_LIMIT_MILLIS
        wakeLock?.acquire(WAKE_LIMIT_MILLIS)
    }

    /** 안드로이드 14부터는 화면이 꺼지면 듣지 않을 수 있다. 그때 연결이 끊겨도 백엔드가 이어 받는다. */
    @Suppress("DEPRECATION")
    private fun holdWifi() {
        if (wifiLock != null) return
        wifiLock = getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "anima:download").apply { setReferenceCounted(false); acquire() }
    }

    private fun onState(gen: GenState, models: ImportState) {
        val manager = getSystemService(NotificationManager::class.java)
        if (gen is GenState.Running) {
            stayAwake()
            manager.notify(PROGRESS_ID, progressNotification())
            return
        }
        if (models is ImportState.Running) {
            stayAwake()
            if (models.downloading) holdWifi()
            // 복사는 1초에 수십 번 알려 온다. 시스템이 알림을 버리지 않게 눈에 보이게 바뀔 때만 띄운다.
            val next = Triple(models.cancelling, (models.fraction * 100).toInt(), models.secondsLeft?.div(60))
            if (next != shown) manager.notify(PROGRESS_ID, progressNotification())
            shown = next
            return
        }
        if (!app.inForeground) {
            val result = if (importing) when (models) {
                is ImportState.Done -> msg(if (models.downloaded) R.string.downloaded_model else R.string.added_model) to msg(R.string.can_generate)
                is ImportState.Failed -> models.title to models.message
                else -> null
            } else app.controller.queue.value.let { queue ->
                when (gen) {
                    is GenState.Done -> when {
                        queue.failed > 0 -> counted(R.plurals.notify_done_many, queue.done) to counted(R.plurals.notify_failed_some, queue.failed)
                        queue.done > 1 -> counted(R.plurals.notify_done_many, queue.done) to Msg.Raw(gen.entry.info.prompt)
                        else -> msg(R.string.notify_done) to Msg.Raw(gen.entry.info.prompt)
                    }
                    is GenState.Failed -> gen.code.title to sentences(gen.message, if (queue.waiting > 0) counted(R.plurals.queue_left, queue.waiting) else null)
                    else -> null
                }
            }
            if (result != null) manager.notify(RESULT_ID, resultNotification(result.first.get(resources), result.second.get(resources)))
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun progressNotification(): Notification {
        val running = app.controller.state.value as? GenState.Running
        val models = app.importer.state.value as? ImportState.Running
        val fraction = if (importing) models?.fraction else running?.progress?.fraction
        val builder = base(PROGRESS_CHANNEL)
            .setContentTitle(
                (if (importing) models?.let { importTitle(it) } ?: msg(R.string.notify_model) else queueTitle(msg(R.string.notify_drawing), app.controller.queue.value))
                    .get(resources),
            )
            .setContentText(if (importing) models?.let { listOfNotNull(importLabel(it), paceLabel(it)).join(", ") }?.get(resources) else running?.let(::progressLabel)?.get(resources))
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val waiting = if (importing) 0 else app.controller.queue.value.waiting
        if ((running?.cancelling != true || waiting > 0) && models?.cancelling != true) {
            val cancel = Intent(this, GenerationService::class.java).setAction(ACTION_CANCEL)
            builder.addAction(0, getString(if (waiting > 0) R.string.cancel_all else R.string.cancel), PendingIntent.getService(this, 1, cancel, PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    private fun resultNotification(title: String, text: String): Notification =
        base(RESULT_CHANNEL).setContentTitle(title).setContentText(text).setAutoCancel(true).build()

    private fun base(channel: String): NotificationCompat.Builder {
        val open = Intent(this, MainActivity::class.java)
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
    }

    companion object {
        const val ACTION_CANCEL = "app.anima.phone.CANCEL"
        private const val ACTION_IMPORT = "app.anima.phone.IMPORT"
        const val PROGRESS_ID = 1
        const val RESULT_ID = 2
        private const val PROGRESS_CHANNEL = "progress"
        private const val RESULT_CHANNEL = "result"
        private const val WAKE_LIMIT_MILLIS = 10 * 60 * 1000L
        private const val WAKE_RENEW_MILLIS = 60 * 1000L

        /** 언어가 바뀌었을 때 다시 부르면 이름만 바뀐다. */
        fun createChannels(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannels(
                listOf(
                    NotificationChannel(PROGRESS_CHANNEL, context.getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW),
                    NotificationChannel(RESULT_CHANNEL, context.getString(R.string.channel_result), NotificationManager.IMPORTANCE_DEFAULT),
                ),
            )
        }

        fun start(context: Context, importing: Boolean = false) {
            try {
                val action = if (importing) ACTION_IMPORT else null
                ContextCompat.startForegroundService(context, Intent(context, GenerationService::class.java).setAction(action))
            } catch (e: IllegalStateException) {
                // 앱이 뒤에 있으면 시스템이 막는다. 일은 계속하되 화면을 벗어나면 끊길 수 있다.
                Log.w("AnimaGeneration", "포그라운드 서비스를 시작하지 못함", e)
            }
        }
    }
}
