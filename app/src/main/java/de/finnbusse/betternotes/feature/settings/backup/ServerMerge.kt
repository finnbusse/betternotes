package de.finnbusse.betternotes.feature.settings.backup

/**
 * What a sync makes of the index it found: pure functions, no server and no files. Together with
 * the clean-up (which deletes only what an index named and the new one no longer names) they
 * decide what survives on the server.
 *
 * - **Update or conflict.** Uploading over the archive this device last wrote or restored (its
 *   *base*) is an update: the archive before becomes [RemoteDocument.previous]. Over any other
 *   archive it is a conflict: the server's version, the one before it and this device's version
 *   all go to [RemoteDocument.kept]; the newer one is current.
 * - **Kept versions** leave only when [RETENTION_MS] of server time have passed since they were
 *   last needed there. No upload pushes them out.
 * - **Damaged pages.** When a page cannot be read any more, the archive that still holds it goes
 *   to the kept versions, and their time only starts once the notebook is whole again.
 * - **Missing notebooks** are marked deleted only when the server's entry is exactly the version
 *   this device had, and stay restorable for [RETENTION_MS]. Everything else is carried over.
 */
internal object ServerMerge {
    /** How long deleted notebooks and kept versions stay restorable (server time). */
    const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    /** This many notebooks missing at once always needs the user's confirmation. */
    const val MANY_MISSING = 10

    /**
     * The entry of a notebook this device has. [mine] is its version as it is on the server now;
     * [before] the entry found there, [base] the archive this device last wrote or restored.
     * [ownIndex]: the index found was written by this device, so it has dealt with [before] once.
     */
    fun notebook(before: RemoteDocument?, mine: RemoteDocument, base: String?, ownIndex: Boolean, now: Long?): RemoteDocument {
        if (before == null) return mine
        if (before.archive == mine.archive) {
            return mine.copy(previous = before.previous, previousSize = before.previousSize, previousModifiedAt = before.previousModifiedAt, kept = before.kept).aged(now)
        }
        val conflict = before.archive != base
        // This device's version lost against this very entry before, and the user went on writing
        // here since: that is newer than both, even if the other device's clock was ahead.
        val wentOn = ownIndex && before.kept.any { it.archive == base } && before.kept.none { it.archive == mine.archive }
        val wins = !conflict || wentOn || mine.modifiedAt >= before.modifiedAt
        val kept = before.kept.keeping(
            when {
                conflict -> listOfNotNull(before.current, before.previousVersion, mine.current)
                mine.damaged.any { it !in before.damaged } -> listOf(before.current)
                else -> emptyList()
            },
            now,
        )
        val entry = if (wins) {
            mine.copy(previous = before.archive, previousSize = before.size, previousModifiedAt = before.modifiedAt, kept = kept)
        } else {
            before.copy(kept = kept, deleted = false, deletedAt = null)
        }
        return entry.aged(now)
    }

    /** The entry of the library part, see [notebook]; this device's folders are always the current ones. */
    fun library(before: RemoteArchive?, mine: RemoteArchive, base: String?, now: Long?): RemoteArchive {
        if (before == null || before.archive.isEmpty()) return mine.copy(kept = before?.kept.orEmpty().aged(now))
        if (before.archive == mine.archive) return mine.copy(previous = before.previous, previousSize = before.previousSize, kept = before.kept.aged(now))
        val kept = before.kept.keeping(if (before.archive != base) listOfNotNull(before.current, before.previousVersion) else emptyList(), now)
        return mine.copy(previous = before.archive, previousSize = before.size, kept = kept.aged(now))
    }

    /** Entries of notebooks this device does not have, and the ids the user has to be asked about. */
    class Elsewhere(val documents: List<RemoteDocument>, val asked: Set<String>)

    /**
     * What the server has and this device lacks. Notebooks this device had in exactly the
     * server's version are gone from here: deleted through the trash, or confirmed by the user,
     * they are marked. Many others at once are more likely a damaged database than the user's
     * wish: they stay as they are until the user answers ([asked]: the question is open already).
     * The rest is not this device's to judge.
     */
    fun elsewhere(
        before: List<RemoteDocument>,
        local: Set<String>,
        base: Map<String, String>,
        asked: Set<String>,
        confirmed: Set<String>,
        now: Long?,
    ): Elsewhere {
        val absent = before.filter { it.id !in local }
        val gone = absent.filter { !it.deleted && base[it.id] == it.archive }
        val vanished = gone.filter { !it.trashed && it.id !in confirmed }.mapTo(HashSet()) { it.id }
        val live = before.count { !it.deleted && !it.trashed }
        val many = vanished.size >= 2 && (vanished.size * 2 > live || vanished.size >= MANY_MISSING)
        val question = if (many || vanished.any { it in asked }) vanished else emptySet()
        val marked = gone.mapTo(HashSet()) { it.id } - question
        val documents = absent.mapNotNull { doc ->
            val entry = (if (doc.id in marked) doc.copy(deleted = true, deletedAt = now, trashed = false, damaged = emptyList()) else doc).aged(now)
            when {
                !entry.deleted -> entry
                entry.deletedAt == null -> entry.copy(deletedAt = now)
                expired(entry.deletedAt, now) && entry.kept.isEmpty() -> null
                else -> entry
            }
        }
        return Elsewhere(documents, question)
    }

    /**
     * Takes archives into the index that lie in the folder but are not named in it: all of them
     * when the index was lost, otherwise what another device could not finish. [notebooks] and
     * [libraries] (newest first) are described from the archives themselves. A notebook that was
     * in the trash counts as deleted; everything stays for the retention time at least.
     */
    fun adopt(index: RemoteIndex, notebooks: List<RemoteDocument>, libraries: List<RemoteArchive>, now: Long?): RemoteIndex {
        val documents = index.documents.associateByTo(LinkedHashMap()) { it.id }
        for ((id, found) in notebooks.groupBy { it.id }) {
            val known = documents[id]
            // Moving a notebook to the trash does not change its time: of two alike, that is the later one.
            val versions = found.sortedWith(compareByDescending<RemoteDocument> { it.modifiedAt }.thenByDescending { it.trashed })
            documents[id] = if (known != null) {
                known.copy(kept = known.kept.keeping(versions.map { it.current }, now))
            } else {
                val newest = versions.first()
                newest.copy(kept = emptyList<RemoteVersion>().keeping(versions.drop(1).map { it.current }, now)).let {
                    if (it.trashed) it.copy(trashed = false, deleted = true, deletedAt = now) else it
                }
            }
        }
        val library = if (index.library.archive.isEmpty()) libraries.firstOrNull() ?: index.library else index.library
        val others = libraries.filter { it.archive != library.archive }.map { it.current }
        return index.copy(documents = documents.values.toList(), library = library.copy(kept = library.kept.keeping(others, now)))
    }

    private fun expired(since: Long?, now: Long?) = since != null && now != null && now - since >= RETENTION_MS

    /** These versions, with [versions] kept anew from [now] on. */
    private fun List<RemoteVersion>.keeping(versions: List<RemoteVersion>, now: Long?): List<RemoteVersion> =
        filter { old -> versions.none { it.archive == old.archive } } + versions.map { it.copy(keptSince = now) }

    private fun List<RemoteVersion>.aged(now: Long?): List<RemoteVersion> =
        filterNot { expired(it.keptSince, now) }.map { if (it.keptSince == null) it.copy(keptSince = now) else it }

    private fun RemoteDocument.aged(now: Long?): RemoteDocument =
        copy(kept = if (damaged.isEmpty()) kept.aged(now) else kept.map { it.copy(keptSince = now ?: it.keptSince) })
}
