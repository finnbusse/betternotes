package de.finnbusse.betternotes.feature.library

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import de.finnbusse.betternotes.core.data.TrashItem
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.model.DocumentType

/**
 * Where the user is inside the library: section, the folder open in the notes browser and its
 * filter. Saved across process death; rotation and window resizes keep it anyway.
 */
@Stable
class LibraryNavigator(
    section: LibrarySection = LibrarySection.HOME,
    folderId: String? = null,
    filter: DocumentFilter = DocumentFilter(),
) {
    var section by mutableStateOf(section)
        private set
    var folderId by mutableStateOf(folderId)
        private set
    var filter by mutableStateOf(filter)

    fun open(section: LibrarySection) {
        this.section = section
    }

    /** Shows [folderId] (null = top level) in the notes browser. */
    fun openFolder(folderId: String?) {
        this.folderId = folderId
        section = LibrarySection.NOTES
    }

    /** Shows everything carrying [tagId], across all folders. */
    fun openTag(tagId: String) {
        folderId = null
        filter = DocumentFilter(tagIds = setOf(tagId))
        section = LibrarySection.NOTES
    }

    /** One step back; false when already at the start (the system then handles back). */
    fun back(foldersById: Map<String, FolderEntity>): Boolean = when {
        section == LibrarySection.NOTES && folderId != null -> {
            folderId = foldersById[folderId]?.parentId
            true
        }
        section != LibrarySection.HOME -> {
            section = LibrarySection.HOME
            true
        }
        else -> false
    }

    val canGoBack: Boolean get() = section != LibrarySection.HOME

    companion object {
        val Saver: Saver<LibraryNavigator, Any> = listSaver(
            save = { listOf(it.section.name, it.folderId, it.filter.type?.name, ArrayList(it.filter.tagIds)) },
            restore = { saved ->
                @Suppress("UNCHECKED_CAST")
                LibraryNavigator(
                    section = LibrarySection.valueOf(saved[0] as String),
                    folderId = saved[1] as String?,
                    filter = DocumentFilter(
                        type = (saved[2] as String?)?.let(DocumentType::valueOf),
                        tagIds = (saved[3] as List<String>).toSet(),
                    ),
                )
            },
        )
    }
}

/** Sheets and dialogs the shell can show on top of any section. */
sealed interface Overlay {
    data class NewNotebook(val folderId: String?) : Overlay
    data class NewWhiteboard(val folderId: String?) : Overlay
    data class NewFolder(val parentId: String?) : Overlay
    data class RenameDocument(val doc: DocumentEntity) : Overlay
    data class RenameFolder(val folder: FolderEntity) : Overlay
    data class MoveDocuments(val ids: Set<String>, val currentFolderId: String?) : Overlay
    data class MoveFolder(val folder: FolderEntity) : Overlay
    data class EditTags(val ids: Set<String>) : Overlay
    data object ManageTags : Overlay
    data class CoverColor(val ids: Set<String>, val current: Int?) : Overlay
    data class FolderColor(val folder: FolderEntity) : Overlay
    data class Export(val doc: DocumentEntity) : Overlay
    data class DeleteFolder(val folder: FolderEntity) : Overlay
    data class DeleteForever(val ids: Set<String>) : Overlay
    data class DeleteItems(val items: List<TrashItem>) : Overlay
    data object EmptyTrash : Overlay
}

/** Everything a library screen can ask the shell to do. */
@Stable
class LibraryActions(
    val vm: LibraryViewModel,
    val nav: LibraryNavigator,
    val show: (Overlay) -> Unit,
    val openDocument: (DocumentEntity) -> Unit,
    /** Opens the system file picker and imports the chosen PDF into the given folder. */
    val importPdf: (folderId: String?) -> Unit,
    /** Opens the "Import from GoodNotes" sheet. */
    val importGoodNotes: () -> Unit = {},
    /** Opens the sheet that brings notebooks back from a copy on this tablet. */
    val bringBackNotebooks: () -> Unit = {},
    /** Drag of documents onto folders; screens leave it unused in compact windows (no folder column there). */
    val drag: LibraryDragState? = null,
)
