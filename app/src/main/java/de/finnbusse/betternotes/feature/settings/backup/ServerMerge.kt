package de.finnbusse.betternotes.feature.settings.backup

import kotlin.math.abs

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
 * - **Clocks.** Server times are only compared while the server's clock and the device's went on
 *   alike since the index was written ([onClock]); otherwise every retention time starts anew.
 * - **Damaged pages.** When a page cannot be read any more, the archive that still holds it goes
 *   to the kept versions, and their time only starts once the notebook is whole again.
 * - **Missing notebooks** are marked deleted only when the server's entry is exactly the version
 *   this device had and the user deleted them, and stay restorable for [RETENTION_MS]. Everything
 *   else is carried over.
 *   While the user is asked about many, the folders and tags they were in stay as well.
 */
internal object ServerMerge {
    /** How long deleted notebooks and kept versions stay restorable (server time). */
    const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    /** This many notebooks missing at once always needs the user's confirmation. */
    const val MANY_MISSING = 10

    /** The clocks of server and device may drift apart by this much between two syncs. */
    const val CLOCK_TOLERANCE_MS = 2L * 24 * 60 * 60 * 1000

    /**
     * The [index] found, with times that can be compared with [now]. A server clock that was, or
     * is, wrong for a while would end every retention time at once: when it did not go on by as
     * much as this device's clock ([deviceNow]) since the index was written, they all start anew.
     */
    fun onClock(index: RemoteIndex, now: Long?, deviceNow: Long): RemoteIndex {
        val passed = deviceNow - index.createdAt
        if (now == null) return index.copy(serverTime = index.serverTime?.plus(passed))
        val agree = index.serverTime != null && abs(now - index.serverTime - passed) <= CLOCK_TOLERANCE_MS
        if (agree) return index.copy(serverTime = now)
        fun List<RemoteVersion>.anew() = map { it.copy(keptSince = now) }
        return index.copy(
            serverTime = now,
            library = index.library.copy(kept = index.library.kept.anew()),
            documents = index.documents.map { it.copy(kept = it.kept.anew(), deletedAt = if (it.deleted) now else null) },
        )
    }

    /**
     * The [index] (see [onClock]) without the versions and deleted notebooks whose time is over:
     * what can leave a full server before anything new is uploaded. Archives in [needed] stay,
     * and so does all of the notebooks in [held] and of the library part with [holdLibrary].
     */
    fun expire(index: RemoteIndex, needed: Set<String>, held: Set<String>, holdLibrary: Boolean, now: Long?): RemoteIndex {
        fun List<RemoteVersion>.left() = filterNot { expired(it.keptSince, now) && it.archive !in needed }
        return index.copy(
            library = if (holdLibrary || index.library.damaged.isNotEmpty()) index.library else index.library.copy(kept = index.library.kept.left()),
            documents = index.documents.mapNotNull { doc ->
                val entry = if (doc.id in held || doc.damaged.isNotEmpty()) doc else doc.copy(kept = doc.kept.left())
                entry.takeUnless { it.deleted && it.id !in held && expired(it.deletedAt, now) && it.kept.isEmpty() && it.archive !in needed }
            },
        )
    }

    /**
     * The entry of a notebook this device has. [mine] is its version as it is on the server now;
     * [before] the entry found there, [base] the archive this device last wrote or restored.
     * [ownIndex]: the index found was written by this device, so it has dealt with [before] once.
     * [unnamed] are complete versions this device brought to the server that no index names (its
     * sync was interrupted): they count when a page got damaged, one of them may hold it whole.
     */
    fun notebook(
        before: RemoteDocument?,
        mine: RemoteDocument,
        base: String?,
        ownIndex: Boolean,
        now: Long?,
        unnamed: List<RemoteVersion> = emptyList(),
    ): RemoteDocument {
        if (before == null) return mine.copy(kept = emptyList<RemoteVersion>().keeping(unnamed, now))
        val held = mine.damaged.isNotEmpty()
        if (before.archive == mine.archive) {
            val kept = before.kept.keeping(unnamed, now)
            return mine.copy(previous = before.previous, previousSize = before.previousSize, previousModifiedAt = before.previousModifiedAt, kept = kept).aged(now, held)
        }
        val conflict = before.archive != base
        // This device's version lost against this very entry before, and the user went on writing
        // here since: that is newer than both, even if the other device's clock was ahead. A
        // favourite, a tag or another folder is no writing and does not move the time.
        val lost = before.kept.firstOrNull { it.archive == base }
        val wentOn = ownIndex && lost != null && mine.modifiedAt > lost.modifiedAt && before.kept.none { it.archive == mine.archive }
        val wins = !conflict || wentOn || mine.modifiedAt >= before.modifiedAt
        val kept = before.kept.keeping(
            unnamed + when {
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
        return entry.aged(now, held)
    }

    /**
     * The entry of the library part, see [notebook]; this device's folders are always the current
     * ones. While the user is [asked] about missing notebooks, the folders and tags they were in
     * when that began ([wasAsked] false) stay too, and nothing expires.
     */
    fun library(before: RemoteArchive?, mine: RemoteArchive, base: String?, now: Long?, asked: Boolean = false, wasAsked: Boolean = false): RemoteArchive {
        if (before == null || before.archive.isEmpty()) return mine.copy(kept = before?.kept.orEmpty().aged(now))
        val same = before.archive == mine.archive
        val kept = before.kept.keeping(
            when {
                !same && before.archive != base -> listOfNotNull(before.current, before.previousVersion)
                (asked && !wasAsked) || (!same && mine.damaged.any { it !in before.damaged }) -> listOf(before.current)
                else -> emptyList()
            },
            now,
        ).let { if (asked || mine.damaged.isNotEmpty()) it.held(now) else it.aged(now) }
        return if (same) {
            mine.copy(previous = before.previous, previousSize = before.previousSize, kept = kept)
        } else {
            mine.copy(previous = before.archive, previousSize = before.size, kept = kept)
        }
    }

    /** Entries of notebooks this device does not have, and the ids the user has to be asked about. */
    class Elsewhere(val documents: List<RemoteDocument>, val asked: Set<String>)

    /**
     * What the server has and this device lacks. Notebooks this device had in exactly the
     * server's version are gone from here: deleted through the trash, or confirmed by the user,
     * they are marked. Many others at once, measured by what this device had, or all of them are
     * more likely a damaged database than the user's wish: they stay as they are until the user
     * answers ([asked]: the question is open already). The rest is not this device's to judge.
     *
     * [noted] are the notebooks the library itself knows to be deleted on purpose
     * (`DeletionNotes`): one that is gone without being noted got lost, and is asked about even
     * when it is a single one. Null when nobody can say.
     */
    fun elsewhere(
        before: List<RemoteDocument>,
        local: Set<String>,
        base: Map<String, String>,
        asked: Set<String>,
        confirmed: Set<String>,
        now: Long?,
        noted: Set<String>? = null,
    ): Elsewhere {
        val absent = before.filter { it.id !in local }
        val gone = absent.filter { !it.deleted && base[it.id] == it.archive }
        val vanished = gone.filter { !it.trashed && it.id !in confirmed }.mapTo(HashSet()) { it.id }
        val had = before.filter { !it.deleted && !it.trashed && it.id !in confirmed && (it.id in base || it.id in local) }
        val many = vanished.isNotEmpty() &&
            (had.none { it.id in local } || (vanished.size >= 2 && vanished.size * 2 > had.size) || vanished.size >= MANY_MISSING)
        val question = when {
            many -> vanished
            noted != null -> vanished.filterTo(HashSet()) { it in asked || it !in noted }
            vanished.any { it in asked } -> vanished
            else -> emptySet()
        }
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
     * when the index was lost, otherwise what another device could not finish. [notebooks] are
     * described from the archives themselves; they and [libraries] come in the order in which they
     * reached the server, latest first. One that was written later than the version the index
     * names becomes the current one. A notebook that was in the trash counts as deleted;
     * everything stays for the retention time at least.
     */
    fun adopt(index: RemoteIndex, notebooks: List<RemoteDocument>, libraries: List<RemoteArchive>, now: Long?): RemoteIndex {
        val documents = index.documents.associateByTo(LinkedHashMap()) { it.id }
        for ((id, found) in notebooks.groupBy { it.id }) {
            val known = documents[id]
            // Not every change moves its time (the trash, tags): of two alike the later upload counts.
            val versions = found.sortedByDescending { it.modifiedAt }
            documents[id] = if (known != null && versions.first().modifiedAt > known.modifiedAt) {
                val others = listOfNotNull(known.current, known.previousVersion) + versions.drop(1).map { it.current }
                versions.first().copy(
                    previous = known.archive,
                    previousSize = known.size,
                    previousModifiedAt = known.modifiedAt,
                    kept = known.kept.keeping(others, now),
                )
            } else if (known != null) {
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

    /**
     * The [index] as far as its archives are really there ([present]): the best version left of a
     * notebook is its current one; one with none left is not in it. The library part likewise.
     */
    fun present(index: RemoteIndex, present: (RemoteVersion) -> Boolean): RemoteIndex = index.copy(
        library = index.library.let { library ->
            val (current, others) = library.versions.filter(present).let { it.firstOrNull() to it.drop(1) }
            when (current?.archive) {
                library.archive -> library.copy(previous = library.previousVersion?.takeIf(present)?.archive, kept = library.kept.filter(present))
                null -> RemoteArchive()
                else -> RemoteArchive(current.archive, current.fingerprint, current.size, kept = others)
            }
        },
        documents = index.documents.mapNotNull { present(it, present) },
    )

    /** One entry of [present]; null when nothing of the notebook is left. */
    fun present(entry: RemoteDocument, present: (RemoteVersion) -> Boolean): RemoteDocument? {
        val previous = entry.previousVersion?.takeIf(present)
        val kept = entry.kept.filter(present)
        if (present(entry.current)) {
            return if (previous == null) entry.copy(previous = null, previousSize = 0, previousModifiedAt = null, kept = kept) else entry.copy(kept = kept)
        }
        val current = entry.versions.firstOrNull(present) ?: return null
        return entry.copy(
            archive = current.archive,
            fingerprint = current.fingerprint,
            size = current.size,
            modifiedAt = current.modifiedAt,
            previous = null,
            previousSize = 0,
            previousModifiedAt = null,
            kept = kept.filter { it.archive != current.archive },
        )
    }

    private fun expired(since: Long?, now: Long?) = since != null && now != null && now - since >= RETENTION_MS

    /** These versions, with [versions] kept anew from [now] on. */
    private fun List<RemoteVersion>.keeping(versions: List<RemoteVersion>, now: Long?): List<RemoteVersion> =
        filter { old -> versions.none { it.archive == old.archive } } + versions.map { it.copy(keptSince = now) }

    private fun List<RemoteVersion>.aged(now: Long?): List<RemoteVersion> =
        filterNot { expired(it.keptSince, now) }.map { if (it.keptSince == null) it.copy(keptSince = now) else it }

    /** These versions while nothing may expire: their time starts when that is over. */
    private fun List<RemoteVersion>.held(now: Long?): List<RemoteVersion> = map { it.copy(keptSince = now ?: it.keptSince) }

    /** [held]: this device has a damaged page, whatever version is the current one. */
    private fun RemoteDocument.aged(now: Long?, held: Boolean = false): RemoteDocument =
        copy(kept = if (held || damaged.isNotEmpty()) kept.held(now) else kept.aged(now))
}
