package android.print

/** What the print dialog hears of a file that is written for it. Only its own package can make one. */
internal class WrittenForPrint(private val done: (ok: Boolean) -> Unit) : PrintDocumentAdapter.WriteResultCallback() {
    override fun onWriteFinished(pages: Array<out PageRange>) = done(true)
    override fun onWriteFailed(error: CharSequence?) = done(false)
    override fun onWriteCancelled() = done(false)
}
