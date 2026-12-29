package org.lineageos.pcviewer

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lineageos.pcviewer.core.OcrLanguages
import org.lineageos.pcviewer.core.OcrPage
import org.lineageos.pcviewer.core.PixelSize
import org.lineageos.pcviewer.core.WordRange

/** Where "Select text" is: off, asking to download the language files, downloading, reading, or showing the words. */
sealed interface TextMode {
    data object Off : TextMode
    data class AskDownload(val megabytes: Int) : TextMode
    data class Downloading(val percent: Int) : TextMode
    data object Reading : TextMode
    data class Ready(val page: OcrPage, val range: WordRange? = null) : TextMode
}

/** The picture whose text is read: the file, its bitmap and its full size. */
private data class TextSource(val uri: Uri, val bitmap: Bitmap, val original: PixelSize)

/**
 * "Select text" on a still picture: offline text recognition (Tesseract), words drawn over the picture, drag to
 * select, copy. Nothing is downloaded or read until the person asks; the language files are downloaded once, after
 * a question.
 */
class TextSelection(private val app: Application, private val scope: CoroutineScope, private val message: (Int) -> Unit) {
    private val data = OcrData(app)
    private val engine = OcrEngine(data)
    private var job: Job? = null
    private var source: TextSource? = null

    var mode by mutableStateOf<TextMode>(TextMode.Off)
        private set

    val isAvailable: Boolean get() = OcrNative.isAvailable

    val isOn: Boolean get() = mode != TextMode.Off

    val hasLanguageFiles: Boolean get() = data.hasAny

    fun start(uri: Uri, bitmap: Bitmap, original: PixelSize) {
        if (!isAvailable) return
        val wanted = TextSource(uri, bitmap, original)
        val ready = mode as? TextMode.Ready
        if (ready != null && source == wanted) return
        source = wanted
        if (!data.isReady) {
            mode = TextMode.AskDownload(OcrLanguages.megabytes(OcrLanguages.totalBytes))
            return
        }
        read(wanted)
    }

    fun confirmDownload() {
        val wanted = source ?: return close()
        mode = TextMode.Downloading(0)
        job?.cancel()
        job = scope.launch {
            val total = OcrLanguages.totalBytes
            val downloaded = withContext(Dispatchers.IO) {
                runCatching {
                    data.download(isCancelled = { !isActive }) { done ->
                        scope.launch(Dispatchers.Main) { updateProgress((done * 100 / total).toInt()) }
                    }
                }.isSuccess
            }
            if (!isActive) return@launch
            if (!downloaded) return@launch fail(R.string.ocr_download_failed)
            read(wanted)
        }
    }

    /** Leaves "Select text"; a download or a reading in progress stops. */
    fun close() {
        job?.cancel()
        job = null
        source = null
        mode = TextMode.Off
    }

    fun removeLanguageFiles() {
        close()
        scope.launch(Dispatchers.IO) {
            engine.close()
            data.remove()
        }
        message(R.string.ocr_files_removed)
    }

    /** Frees the engine when the viewer goes away; off the main thread, since a reading may still be running. */
    fun release() {
        close()
        thread(name = "ocr-close") { engine.close() }
    }

    // Selecting

    fun anchorAt(x: Float, y: Float) = withPage { page ->
        val index = page.nearestWord(x, y) ?: return@withPage null
        WordRange(index, index)
    }

    fun extendTo(x: Float, y: Float) = withPage { page ->
        val current = (mode as? TextMode.Ready)?.range ?: return@withPage null
        WordRange(current.anchor, page.nearestWord(x, y) ?: current.focus)
    }

    /** A click selects the word under it, or clears the selection off the words. */
    fun clickAt(x: Float, y: Float) = withPage { page -> page.wordAt(x, y)?.let { WordRange(it, it) } }

    fun selectAll() = withPage { page -> WordRange(0, page.words.lastIndex).takeIf { page.words.isNotEmpty() } }

    val hasSelection: Boolean get() = (mode as? TextMode.Ready)?.range != null

    fun copySelection() {
        val ready = mode as? TextMode.Ready ?: return
        val range = ready.range ?: return
        copy(ready.page.textOf(range))
    }

    fun copyAll() {
        val ready = mode as? TextMode.Ready ?: return
        copy(ready.page.allText)
    }

    private fun withPage(select: (OcrPage) -> WordRange?) {
        val ready = mode as? TextMode.Ready ?: return
        mode = ready.copy(range = select(ready.page))
    }

    private fun copy(text: String) {
        if (text.isEmpty()) return
        val clipboard = app.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(app.getString(R.string.ocr_clip_label), text))
        message(R.string.ocr_copied)
    }

    private fun read(wanted: TextSource) {
        mode = TextMode.Reading
        job?.cancel()
        job = scope.launch {
            val page = withContext(Dispatchers.Default) { runCatching { engine.read(wanted.bitmap, wanted.original) }.getOrNull() }
            if (!isActive || source != wanted) return@launch
            page ?: return@launch fail(R.string.ocr_failed)
            if (page.isEmpty) return@launch fail(R.string.ocr_no_text)
            mode = TextMode.Ready(page)
        }
    }

    private fun updateProgress(percent: Int) {
        if (mode is TextMode.Downloading) mode = TextMode.Downloading(percent.coerceIn(0, 100))
    }

    private fun fail(@StringRes text: Int) {
        source = null
        mode = TextMode.Off
        message(text)
    }

    companion object {
        /** Opens an image straight in "Select text" (for the screenshot's "Copy text" button). */
        const val ACTION_SELECT_TEXT = "org.lineageos.pcviewer.action.SELECT_TEXT"
    }
}
