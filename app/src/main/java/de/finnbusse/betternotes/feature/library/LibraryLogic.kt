package de.finnbusse.betternotes.feature.library

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.core.model.StartSort
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Pure helpers behind the library screens: folder tree, filtering, sorting, naming and time. */
object LibraryLogic {

    /** Days a document stays in the trash before it is deleted for good. */
    const val TRASH_RETENTION_DAYS = 30
    const val TRASH_RETENTION_MS = TRASH_RETENTION_DAYS * 86_400_000L

    // ------------------------------------------------------------------ folders

    /**
     * Builds the folder tree. Folders whose parent no longer exists are shown at the top level so
     * nothing can become unreachable; siblings are sorted by name with [nameOrder].
     */
    fun buildFolderTree(
        folders: List<FolderEntity>,
        documents: List<DocumentEntity>,
        nameOrder: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): List<FolderNode> {
        val ids = folders.mapTo(HashSet()) { it.id }
        val byParent = folders.groupBy { it.parentId?.takeIf(ids::contains) }
        val direct = documents.groupingBy { it.folderId }.eachCount()
        val visiting = HashSet<String>()

        fun build(parentId: String?, depth: Int): List<FolderNode> =
            byParent[parentId].orEmpty()
                .sortedWith(compareBy(nameOrder) { it.name })
                .mapNotNull { folder ->
                    // Guards against cycles in damaged data.
                    if (!visiting.add(folder.id)) return@mapNotNull null
                    val children = build(folder.id, depth + 1)
                    visiting.remove(folder.id)
                    val own = direct[folder.id] ?: 0
                    FolderNode(folder, depth, children, own, own + children.sumOf { it.totalCount })
                }
        return build(null, 0)
    }

    /** Depth-first list of the tree; children of folders not in [expanded] are skipped (null = all open). */
    fun flatten(nodes: List<FolderNode>, expanded: Set<String>? = null): List<FolderNode> {
        val out = ArrayList<FolderNode>()
        fun visit(list: List<FolderNode>) {
            for (node in list) {
                out += node
                if (expanded == null || node.folder.id in expanded) visit(node.children)
            }
        }
        visit(nodes)
        return out
    }

    fun findNode(nodes: List<FolderNode>, id: String): FolderNode? {
        for (node in nodes) {
            if (node.folder.id == id) return node
            findNode(node.children, id)?.let { return it }
        }
        return null
    }

    /** Path from the top level down to [folderId] (inclusive); empty for the library root. */
    fun folderPath(folderId: String?, foldersById: Map<String, FolderEntity>): List<FolderEntity> {
        val path = ArrayList<FolderEntity>()
        var cursor = folderId
        val seen = HashSet<String>()
        while (cursor != null && seen.add(cursor)) {
            val folder = foldersById[cursor] ?: break
            path += folder
            cursor = folder.parentId
        }
        return path.asReversed()
    }

    /** [folderId] and every folder below it. */
    fun descendantIds(folderId: String, folders: List<FolderEntity>): Set<String> {
        val byParent = folders.groupBy { it.parentId }
        val result = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf(folderId))
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (!result.add(id)) continue
            byParent[id]?.forEach { queue += it.id }
        }
        return result
    }

    /**
     * The notebooks that show in the picture of each folder: the first [count] of [documents] that
     * lie in it or anywhere below it.
     */
    fun folderPapers(foldersById: Map<String, FolderEntity>, documents: List<DocumentEntity>, count: Int = 3): Map<String, List<DocumentEntity>> {
        val papers = HashMap<String, MutableList<DocumentEntity>>()
        for (doc in documents) {
            for (folder in folderPath(doc.folderId, foldersById)) {
                val own = papers.getOrPut(folder.id) { ArrayList(count) }
                if (own.size < count) own += doc
            }
        }
        return papers
    }

    // ---------------------------------------------------------------- documents

    fun sort(
        documents: List<DocumentEntity>,
        sort: LibrarySort,
        nameOrder: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): List<DocumentEntity> = when (sort) {
        LibrarySort.MODIFIED -> documents.sortedByDescending { it.modifiedAt }
        LibrarySort.CREATED -> documents.sortedByDescending { it.createdAt }
        LibrarySort.TITLE -> documents.sortedWith(
            Comparator<DocumentEntity> { a, b -> nameOrder.compare(a.title, b.title) }.thenByDescending { it.modifiedAt },
        )
    }

    /** Pinned documents come first; the order among them and among the others stays. */
    fun pinnedFirst(documents: List<DocumentEntity>): List<DocumentEntity> = documents.sortedByDescending { it.favorite }

    /**
     * What Start shows in a grid with [columns]. The first shelf has [rows] rows; pinned notebooks
     * open it, and it grows by a row before they crowd out what was opened last. The folders and the notebooks outside of
     * them follow, as at the top level of the notes. With a [type] there is only the first shelf.
     */
    fun startShelves(
        data: LibraryData,
        type: DocumentType?,
        sort: StartSort,
        columns: Int,
        rows: Int,
        nameOrder: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): StartShelves {
        val candidates = pinnedFirst(startDocuments(data.documents, type, sort, nameOrder))
        val pinned = candidates.count { it.favorite }
        val others = (candidates.size - pinned).coerceAtMost(1)
        val lines = maxOf(rows, (pinned + others + columns - 1) / columns)
        val next = candidates.take(lines * columns)
        if (type != null) return StartShelves(next)
        val shown = next.mapTo(HashSet()) { it.id }
        val loose = candidates.filter { doc -> doc.id !in shown && (doc.folderId == null || doc.folderId !in data.foldersById) }
        return StartShelves(next, buildFolderTree(data.folders, data.documents, nameOrder), loose)
    }

    /** The documents Start offers to go on with; [type] narrows them to one kind (null = all). */
    fun startDocuments(
        documents: List<DocumentEntity>,
        type: DocumentType?,
        sort: StartSort,
        nameOrder: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): List<DocumentEntity> {
        val shown = if (type == null) documents else documents.filter { it.type == type }
        return when (sort) {
            // Never opened ones (fresh import, restored backup) follow, latest change first.
            StartSort.OPENED -> shown.sortedWith(compareByDescending<DocumentEntity> { it.lastOpenedAt ?: Long.MIN_VALUE }.thenByDescending { it.modifiedAt })
            StartSort.TITLE -> sort(shown, LibrarySort.TITLE, nameOrder)
        }
    }

    /**
     * Documents the notes browser shows for [folderId]. Without a filter these are the documents
     * directly in the folder; with an active filter the folder is searched including all of its
     * sub folders (so "all PDFs tagged Mathe" works from anywhere). Pinned ones come first.
     */
    fun visibleDocuments(
        data: LibraryData,
        folderId: String?,
        filter: DocumentFilter,
        sort: LibrarySort,
        nameOrder: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): List<DocumentEntity> {
        val known = data.foldersById
        val scope: Set<String> = if (filter.isActive && folderId != null) descendantIds(folderId, data.folders) else emptySet()
        val matching = data.documents.filter { doc ->
            // Documents pointing at a folder that no longer exists belong to the root.
            val home = doc.folderId?.takeIf(known::containsKey)
            val inPlace = when {
                !filter.isActive -> home == folderId
                folderId == null -> true
                else -> home != null && home in scope
            }
            inPlace && matches(doc, data.documentTags[doc.id].orEmpty(), filter)
        }
        return pinnedFirst(sort(matching, sort, nameOrder))
    }

    fun matches(document: DocumentEntity, tags: List<TagEntity>, filter: DocumentFilter): Boolean {
        if (filter.type != null && document.type != filter.type) return false
        if (filter.tagIds.isEmpty()) return true
        val own = tags.mapTo(HashSet()) { it.id }
        return own.containsAll(filter.tagIds)
    }

    /**
     * A free title for a new document: [base], then "[base] 2", "[base] 3", … – the first that
     * no existing document uses (ignoring case).
     */
    fun nextTitle(base: String, existing: Collection<String>): String {
        val taken = existing.mapTo(HashSet()) { it.trim().lowercase() }
        if (base.lowercase() !in taken) return base
        var n = 2
        while ("$base $n".lowercase() in taken) n++
        return "$base $n"
    }

    /** Ids of trashed documents whose retention period is over. */
    fun expiredTrash(trash: List<DocumentEntity>, now: Long, retentionDays: Int = TRASH_RETENTION_DAYS): List<String> {
        val limit = trashLimit(now, retentionDays)
        return trash.filter { (it.trashedAt ?: Long.MAX_VALUE) < limit }.map { it.id }
    }

    /** Documents trashed before this time are past their retention period. */
    fun trashLimit(now: Long, retentionDays: Int = TRASH_RETENTION_DAYS): Long = now - retentionDays * DAY_MS

    /** Full days left before a trashed document is deleted for good (never negative). */
    fun trashDaysLeft(trashedAt: Long, now: Long, retentionDays: Int = TRASH_RETENTION_DAYS): Int {
        val elapsed = ((now - trashedAt) / DAY_MS).toInt()
        return (retentionDays - elapsed).coerceIn(0, retentionDays)
    }

    // --------------------------------------------------------------------- time

    fun dayPart(hour: Int): DayPart = when (hour) {
        in 5..10 -> DayPart.MORNING
        in 11..17 -> DayPart.DAY
        in 18..22 -> DayPart.EVENING
        else -> DayPart.NIGHT
    }

    /** Describes [then] relative to [now] ("just now", "5 min ago", "yesterday", a date). */
    fun relativeTime(then: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): RelativeTime {
        val diff = now - then
        if (diff < MINUTE_MS) return RelativeTime.JustNow
        if (diff < HOUR_MS) return RelativeTime.Minutes((diff / MINUTE_MS).toInt())
        val thenDate = Instant.ofEpochMilli(then).atZone(zone).toLocalDate()
        val nowDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(thenDate, nowDate).toInt()
        val hours = (diff / HOUR_MS).toInt().coerceAtLeast(1)
        return when {
            days <= 0 -> RelativeTime.Hours(hours)
            // "Yesterday" only once it really feels like it: late-evening work seen at 1 am stays "3 h ago".
            days == 1 && hours < 6 -> RelativeTime.Hours(hours)
            days == 1 -> RelativeTime.Yesterday
            days < 7 -> RelativeTime.Days(days)
            else -> RelativeTime.Date(then, thenDate.year == nowDate.year)
        }
    }

    /**
     * When something the library says about time reads differently next, after [now]: the age of a
     * document [changed] or [trashed] then, the days a trashed one has left, or, with the full hour,
     * the greeting and the date. Until then nobody has to look at the clock.
     */
    fun nextTimeLabel(now: Long, changed: List<Long>, trashed: List<Long>, zone: ZoneId = ZoneId.systemDefault()): Long {
        /** The first full [step] after [then] that is still to come. */
        fun next(then: Long, step: Long): Long = then + (Math.floorDiv(now - then, step) + 1) * step
        fun nextAge(then: Long): Long = when {
            now - then < HOUR_MS -> next(then, MINUTE_MS)
            now - then < DAY_MS -> next(then, HOUR_MS)
            // "Yesterday", days and dates change at midnight, a full hour.
            else -> Long.MAX_VALUE
        }
        val hour = Instant.ofEpochMilli(now).atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
        return minOf(hour, changed.minOfOrNull(::nextAge) ?: hour, trashed.minOfOrNull { minOf(nextAge(it), next(it, DAY_MS)) } ?: hour)
    }

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS
}
