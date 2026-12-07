package de.finnbusse.betternotes.feature.pdf

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Hands an exported PDF to the system print dialog. The adapter reports the page count so the
 * dialog can offer page ranges; it writes the whole file and the print framework picks the
 * requested pages.
 */
class PdfPrintAdapter internal constructor(
    private val file: File,
    private val jobName: String,
    private val pageCount: Int,
) : PrintDocumentAdapter() {

    private val writer = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "pdf-print").apply { isDaemon = true } }

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onLayoutCancelled()
            return
        }
        val info = PrintDocumentInfo.Builder(printFileName(jobName))
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(if (pageCount > 0) pageCount else PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
            .build()
        // The content does not depend on the paper chosen in the dialog: only the first layout changes anything.
        callback.onLayoutFinished(info, oldAttributes == null)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        writer.execute {
            try {
                file.inputStream().use { input ->
                    FileOutputStream(destination.fileDescriptor).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (cancellationSignal?.isCanceled == true) {
                                callback.onWriteCancelled()
                                return@execute
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                // Anything that goes wrong (the file vanished, the descriptor was closed, …) must end
                // the request, or the print dialog waits forever.
                callback.onWriteFailed(e.message)
            }
        }
    }

    override fun onFinish() {
        writer.shutdown()
    }

    companion object {
        /** `Lecture notes.pdf`; a blank title falls back to the app name. */
        fun printFileName(title: String): String {
            val base = title.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "BetterNotes" }
            return if (base.endsWith(".pdf", ignoreCase = true)) base else "$base.pdf"
        }
    }
}

/**
 * Opens the system print dialog for the PDF [file]. [context] must belong to an activity (the
 * print dialog is a window of it). Returns false when printing is not available.
 */
suspend fun printPdf(context: Context, file: File, title: String): Boolean {
    val activityContext = context.findActivityContext() ?: return false
    val manager = activityContext.getSystemService(PrintManager::class.java) ?: return false
    val pages = withContext(Dispatchers.IO) {
        try {
            NativePdfToolkit.inspect(file.absolutePath).pageCount
        } catch (e: Exception) {
            0
        } catch (e: LinkageError) {
            0
        }
    }
    return try {
        manager.print(title.ifBlank { "BetterNotes" }, PdfPrintAdapter(file, title, pages), null)
        true
    } catch (e: RuntimeException) {
        false
    }
}

private fun Context.findActivityContext(): Context? {
    var current: Context? = this
    while (current != null) {
        if (current is android.app.Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}
