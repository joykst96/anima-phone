package app.anima.phone

import android.Manifest
import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import app.anima.phone.backend.AnimaBackend
import app.anima.phone.backend.FakeBackend
import app.anima.phone.gen.Connection
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNetworkCapabilities

/** 시험마다 다른 백엔드를 끼울 수 있는 앱 */
class TestApplication : AnimaApplication() {
    override fun onCreate() {
        super.onCreate()
        shadowOf(this).grantPermissions(Manifest.permission.POST_NOTIFICATIONS) // 권한 창은 그것만 보는 시험에서 다룬다
        connect(this, Connection.FREE)
    }

    override fun createBackend(): AnimaBackend = nextBackend?.invoke(this) ?: FakeBackend(this)

    override val wildcardServer get() = wakaaka
    override val updateServer get() = releases

    companion object {
        /** 시험이 띄운 서버. 안 띄웠으면 아무도 없는 주소라 실제 서버를 부르는 일이 없다 */
        var wakaaka = NOWHERE
        var releases = NOWHERE
        const val NOWHERE = "http://127.0.0.1:1"
        var nextBackend: ((TestApplication) -> AnimaBackend)? = null
    }
}

/** 인터넷 연결을 바꾼다. */
fun connect(context: Context, connection: Connection) {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    shadowOf(manager).setDefaultNetworkActive(connection != Connection.NONE)
    if (connection == Connection.NONE) return
    val caps = ShadowNetworkCapabilities.newInstance()
    shadowOf(caps).run {
        addTransportType(if (connection == Connection.MOBILE) NetworkCapabilities.TRANSPORT_CELLULAR else NetworkCapabilities.TRANSPORT_WIFI)
        addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (connection == Connection.FREE) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        else removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
    shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, caps)
}

/** 갤러리(MediaStore) 대신 받은 파일을 그대로 남긴다. */
class FakeGallery : ContentProvider() {
    class Item(val values: ContentValues, val file: File)

    val items = linkedMapOf<Uri, Item>()

    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val item = Uri.withAppendedPath(uri, "${items.size + 1}")
        items[item] = Item(ContentValues(values), File.createTempFile("gallery", ".png"))
        return item
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(items.getValue(uri).file, ParcelFileDescriptor.parseMode(mode))

    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int {
        items.getValue(uri).values.putAll(values)
        return 1
    }

    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = if (items.remove(uri) != null) 1 else 0
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri) = "image/png"
}

/** 윈도에서도 기기와 같은 모양(/로 나뉜)의 주소를 만든다. */
fun fileUri(file: File): Uri = Uri.parse("file:///" + file.absolutePath.replace('\\', '/').trimStart('/'))

/**
 * FileProvider는 경로를 '/'로만 비교해서 윈도 경로를 늘 거절한다. PC에서 도는 시험에서만 이걸로 대신한다.
 * 그래서 공유 주소가 실제로 열리는지는 기기에서 확인해야 한다.
 */
@Implements(FileProvider::class)
class WindowsFileProvider {
    companion object {
        @JvmStatic @Implementation
        fun getUriForFile(context: Context, authority: String, file: File, displayName: String): Uri =
            Uri.parse("content://$authority/history/${file.name}?displayName=$displayName")
    }
}

/** 머리말만 진짜인 작은 LoRA 파일 */
fun safetensors(name: String, rank: Int): File {
    val header = """{"blocks.0.attn.lora_down.weight":{"dtype":"F16","shape":[$rank,64],"data_offsets":[0,0]},""" +
        """"blocks.0.attn.lora_up.weight":{"dtype":"F16","shape":[64,$rank],"data_offsets":[0,0]}}"""
    val dir = File(System.getProperty("java.io.tmpdir"), "lora-test").apply { mkdirs() }
    return File(dir, "$name.safetensors").apply {
        writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(header.length.toLong()).array() + header.toByteArray())
    }
}

/** 메인 스레드의 가짜 시계를 돌린다. IO 스레드의 일도 끝날 수 있게 조금씩 쉰다. */
fun advance(millis: Long) {
    var left = millis
    while (left > 0) {
        val step = minOf(left, 100)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
        Thread.sleep(1)
        left -= step
    }
}

fun screenshot(activity: Activity, name: String) = screenshot(activity.window.decorView, name)

fun screenshot(view: View, name: String) {
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(bitmap))
    val file = File(System.getProperty("anima.screenshots")!!, "$name.png")
    file.parentFile!!.mkdirs()
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** 화면에 보이는 글. 시험은 한국어로 돈다(robolectric.properties). */
val Msg.shown get() = get(ApplicationProvider.getApplicationContext<Context>().resources)
