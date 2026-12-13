package cc.loc.hussein.notes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.View
import java.io.File

/** Small quality-of-life helpers: haptics and downsampled image loading. */
object Haptics {

    /** Light tap for primary actions (create, copy, pin, restore…). */
    fun tap(view: View?) {
        try {
            view?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        } catch (e: Exception) {
            // Haptics unavailable: ignore.
        }
    }

    /** Stronger confirmation for destructive / unlock actions. */
    fun confirm(view: View?) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                view?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            } else {
                view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        } catch (e: Exception) {
            // Haptics unavailable: ignore.
        }
    }
}

/**
 * Decodes note images downsampled to roughly the display size and keeps a
 * small memory cache, so list thumbnails and reading mode stay fast and
 * never decode multi-megapixel photos at full size.
 */
object ImageLoader {

    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /**
     * Bitmap for [file] with its largest side at most [maxSize] px
     * (approximately), or null when the file is missing/unreadable.
     */
    fun load(file: File, maxSize: Int): Bitmap? {
        if (!file.exists()) return null
        val key = "${file.absolutePath}|${file.lastModified()}|$maxSize"
        cache.get(key)?.let { return it }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            var w = bounds.outWidth
            var h = bounds.outHeight
            while (w / 2 >= maxSize && h / 2 >= maxSize) {
                w /= 2
                h /= 2
                sample *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, options)
            if (bitmap != null) cache.put(key, bitmap)
            bitmap
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }
}
