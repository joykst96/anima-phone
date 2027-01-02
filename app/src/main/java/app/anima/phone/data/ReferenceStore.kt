package app.anima.phone.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 고른 그림(참조, 구도 제어, 인페인트)을 앱 안으로 복사한다. 사진 선택기가 준 읽기 권한은 앱이 다시 켜지면 사라지기 때문이다.
 * 백엔드에는 file:// 주소가 간다.
 */
class ReferenceStore(private val context: Context) {
    private val dir = File(context.filesDir, "refs")

    /** @throws IOException 그림으로 읽을 수 없을 때 */
    suspend fun import(source: Uri): Uri = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val target = File(dir, UUID.randomUUID().toString())
        try {
            val input = context.contentResolver.openInputStream(source) ?: throw IOException("열 수 없음: $source")
            input.use { from -> target.outputStream().use(from::copyTo) }
            if (imageSize(target) == null) throw IOException("그림이 아님: $source")
        } catch (e: Exception) { // 제공 앱이 SecurityException을 내기도 한다
            target.delete()
            throw e as? IOException ?: IOException(e)
        }
        Uri.fromFile(target)
    }

    /** 만든 그림을 png로 남긴다. @throws IOException */
    suspend fun save(image: Bitmap): Uri = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val target = File(dir, UUID.randomUUID().toString())
        try {
            target.outputStream().use { if (!image.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("그림을 쓰지 못함: $target") }
        } catch (e: IOException) {
            target.delete()
            throw e
        }
        Uri.fromFile(target)
    }

    /** 글을 [suffix]로 끝나는 파일로 남긴다. @throws IOException */
    suspend fun save(text: String, suffix: String): Uri = withContext(Dispatchers.IO) {
        dir.mkdirs()
        Uri.fromFile(File(dir, UUID.randomUUID().toString() + suffix).apply { writeText(text) })
    }

    /** [keep] 말고는 지운다. 생성 중에는 부르지 않는다(그 그림을 백엔드가 읽고 있을 수 있다). */
    suspend fun deleteExcept(keep: List<Uri>) = withContext(Dispatchers.IO) {
        val kept = keep.mapNotNull { it.path }.map(::File)
        dir.listFiles()?.filter { it !in kept }?.forEach { it.delete() }
        Unit
    }
}
