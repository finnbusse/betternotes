package de.finnbusse.betternotes.core.data.safety

/**
 * The one order in which the parts give way when storage runs low (`docs/DATA-SAFETY.md`, "When
 * storage runs low"): what can be made again first, then earlier states, then older versions, each
 * the oldest first. After every step it is asked whether there is enough, so nothing goes that
 * would not have had to.
 *
 * What is never in this list: page files and their logs, the trash, a library that a restore
 * replaced, and the newest copy of anything. Each of them can be the only copy there is.
 */
internal class StorageOrder(private val freeBytes: () -> Long, private val steps: List<Step>) {
    /** One part. [giveWay] frees what the part can spare, or stops early once it is told there is enough. Blocking. */
    class Step(val name: String, val giveWay: (enough: () -> Boolean) -> Unit)

    /** Goes through the steps until [below] bytes are free. Returns whether they are. Never throws. */
    fun makeRoom(below: Long): Boolean {
        val enough = { freeBytes() >= below }
        for (step in steps) {
            if (enough()) return true
            // A part that cannot give anything must not keep the next one from doing so.
            runCatching { step.giveWay(enough) }
        }
        return enough()
    }
}
