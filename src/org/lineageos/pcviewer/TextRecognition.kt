package org.lineageos.pcviewer

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.lineageos.pcviewer.core.OcrLanguage
import org.lineageos.pcviewer.core.OcrLanguages
import org.lineageos.pcviewer.core.OcrPage
import org.lineageos.pcviewer.core.OcrResults
import org.lineageos.pcviewer.core.OcrScale
import org.lineageos.pcviewer.core.PixelSize

/**
 * Tesseract through jni/ocr_jni.cpp. The library is part of the app only when the image was built with
 * external/tesseract and external/leptonica; without it [isAvailable] is false and "Select text" is not offered.
 */
object OcrNative {
    private const val TAG = "PcViewerOcr"

    val isAvailable: Boolean by lazy {
        runCatching { System.loadLibrary("pcviewer_ocr_jni") }
            .onFailure { Log.i(TAG, "text recognition is not part of this build: ${it.message}") }
            .isSuccess
    }

    /** An engine for [languages] ("eng+por") with the files in [dataDir]; 0 when they cannot be loaded. */
    @JvmStatic external fun nativeOpen(dataDir: String, languages: String): Long

    /** The words of an ARGB_8888 bitmap as tab separated lines (core OcrResults), UTF-8; null on failure. */
    @JvmStatic external fun nativeRead(handle: Long, bitmap: Bitmap): ByteArray?

    @JvmStatic external fun nativeClose(handle: Long)
}

/**
 * The language files, kept per user in the app's no-backup folder: downloaded only after the person agrees,
 * checked by size and SHA-256 before they are used, and removable from the menu.
 */
class OcrData(context: Context) {
    val dir = File(context.noBackupFilesDir, "tessdata")

    val isReady: Boolean get() = OcrLanguages.ALL.all(::isInstalled)

    val hasAny: Boolean get() = dir.listFiles().orEmpty().isNotEmpty()

    /** Downloads the missing files; [onProgress] gets the bytes done of all of them. Blocks: run it off the main thread. */
    fun download(isCancelled: () -> Boolean, onProgress: (Long) -> Unit) {
        dir.mkdirs()
        var done = OcrLanguages.ALL.filter(::isInstalled).sumOf { it.bytes }
        OcrLanguages.ALL.filterNot(::isInstalled).forEach { language ->
            fetch(language, isCancelled) { read -> onProgress(done + read) }
            done += language.bytes
        }
    }

    fun remove() {
        dir.deleteRecursively()
    }

    private fun isInstalled(language: OcrLanguage): Boolean = File(dir, language.fileName).length() == language.bytes

    private fun fetch(language: OcrLanguage, isCancelled: () -> Boolean, onProgress: (Long) -> Unit) {
        val part = File(dir, "${language.fileName}.part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val connection = URL(language.url).openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
                copy(connection, part, digest, language.bytes, isCancelled, onProgress)
            } finally {
                connection.disconnect()
            }
            val sum = digest.digest().joinToString("") { "%02x".format(it) }
            if (part.length() != language.bytes || sum != language.sha256) throw IOException("${language.fileName} does not match")
            if (!part.renameTo(File(dir, language.fileName))) throw IOException("cannot keep ${language.fileName}")
        } finally {
            part.delete()
        }
    }

    private fun copy(
        connection: HttpURLConnection,
        target: File,
        digest: MessageDigest,
        limit: Long,
        isCancelled: () -> Boolean,
        onProgress: (Long) -> Unit,
    ) {
        connection.inputStream.use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(BUFFER)
                var total = 0L
                while (true) {
                    if (isCancelled()) throw IOException("cancelled")
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw IOException("too large")
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                    onProgress(total)
                }
            }
        }
    }

    private companion object {
        const val BUFFER = 64 * 1024
        const val TIMEOUT_MILLIS = 30_000
    }
}

/** Reads the words of pictures. One engine stays open while the viewer runs; calls are serialized. */
class OcrEngine(private val data: OcrData) {
    private var handle = 0L

    /**
     * The words of [bitmap], with boxes in the pixels of the picture's [original] size (the bitmap may be a
     * smaller copy). Blocks for a second or more: run it off the main thread.
     */
    @Synchronized
    fun read(bitmap: Bitmap, original: PixelSize): OcrPage {
        val engine = open()
        val factor = OcrScale.factorFor(bitmap.width, bitmap.height)
        val prepared = prepare(bitmap, factor)
        val bytes = try {
            OcrNative.nativeRead(engine, prepared)
        } finally {
            if (prepared !== bitmap) prepared.recycle()
        }
        bytes ?: throw IOException("the text could not be read")
        val scale = factor * bitmap.width / original.width.coerceAtLeast(1)
        return OcrResults.parse(String(bytes, Charsets.UTF_8), scale, original.width, original.height)
    }

    @Synchronized
    fun close() {
        if (handle != 0L) OcrNative.nativeClose(handle)
        handle = 0L
    }

    private fun open(): Long {
        if (handle != 0L) return handle
        handle = OcrNative.nativeOpen(data.dir.path, OcrLanguages.codesOf(OcrLanguages.ALL))
        if (handle == 0L) throw IOException("the language files could not be loaded")
        return handle
    }

    /** A software ARGB_8888 copy at [factor] times the size: hardware bitmaps cannot be read from native code. */
    private fun prepare(bitmap: Bitmap, factor: Float): Bitmap {
        val software = bitmap.takeIf { it.config == Bitmap.Config.ARGB_8888 } ?: bitmap.copy(Bitmap.Config.ARGB_8888, false)
            ?: throw IOException("the picture cannot be copied")
        if (factor == 1f) return software
        val width = (bitmap.width * factor).toInt().coerceAtLeast(1)
        val height = (bitmap.height * factor).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(software, width, height, true)
        if (software !== bitmap && software !== scaled) software.recycle()
        return scaled
    }
}
