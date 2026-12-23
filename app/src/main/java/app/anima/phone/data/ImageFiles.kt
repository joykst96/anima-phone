package app.anima.phone.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.IOException

/** 그림의 (가로, 세로). 그림이 아니면 null */
fun imageSize(file: File): Pair<Int, Int>? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        file.inputStream().use { BitmapFactory.decodeStream(it, null, o) }
    } catch (_: IOException) {
        return null
    }
    return if (o.outWidth > 0) o.outWidth to o.outHeight else null
}

/** 긴 변이 [target]의 두 배 이상이면 줄여 읽어 램을 아낀다. 읽을 수 없으면 null */
fun decodeImage(file: File, target: Int): Bitmap? {
    val (width, height) = imageSize(file) ?: return null
    val o = BitmapFactory.Options().apply { inSampleSize = 1 }
    while (maxOf(width, height) / (o.inSampleSize * 2) >= target) o.inSampleSize *= 2
    return try {
        file.inputStream().use { BitmapFactory.decodeStream(it, null, o) }
    } catch (_: IOException) {
        null
    }
}
