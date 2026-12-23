package de.finnbusse.betternotes.feature.settings.backup

import java.io.OutputStream

/** Nobody waits for the archive any more. No [java.io.IOException]: it says nothing about any file. */
internal class ExportStopped : RuntimeException()

/** Asks before every block whether writing may go on, and throws [ExportStopped] when it may not. Closes nothing. */
internal class StoppableOutput(private val output: OutputStream, private val mayGoOn: () -> Boolean) : OutputStream() {
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (!mayGoOn()) throw ExportStopped()
        output.write(b, off, len)
    }

    override fun flush() = output.flush()
}
