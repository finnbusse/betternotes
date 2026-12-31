package de.finnbusse.betternotes.feature.library

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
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
    place: LibrarySection = if (section.isPlace) section else LibrarySection.HOME,
    settingsPage: SettingsPage? = null,
) {
    var section by mutableStateOf(section)
        private set

    /** Start or notes: where the user is, or came from to search, trash or settings. */
    var place by mutableStateOf(place)
        private set
    var folderId by mutableStateOf(folderId)
        private set
    private var narrowedBy by mutableStateOf(filter)
    var filter: DocumentFilter
        get() = narrowedBy
        set(value) {
            showsFilter = value.isActive && (showsFilter || value.addsTo(narrowedBy))
            narrowedBy = value
        }

    /**
     * The list is to begin at its chips: its filter is new, or one comes back to it from another section. Never a silent
     * filter. Back from an open notebook the list stands where it was.
     */
    var showsFilter by mutableStateOf(false)
        internal set

    /** The page of the settings that was opened, a level below their menu; null = the menu. */
    var settingsPage by mutableStateOf(settingsPage)
        private set

    /** Whether the menu of the settings stands beside its pages: no page is a level below it then. Set by the screen. */
    var settingsSideBySide by mutableStateOf(false)
        internal set

    fun open(section: LibrarySection) {
        // What is left goes as it was.
        if (section == LibrarySection.SETTINGS) settingsPage = null
        if (section == LibrarySection.NOTES && this.section != section && filter.isActive) showsFilter = true
        this.section = section
        if (section.isPlace) place = section
    }

    /**
     * Shows [folderId] (null = top level) in the notes browser. An earlier filter ends here:
     * notebooks missing for no visible reason would look lost.
     */
    fun openFolder(folderId: String?, filter: DocumentFilter = DocumentFilter()) {
        this.folderId = folderId
        this.filter = filter
        showsFilter = filter.isActive
        open(LibrarySection.NOTES)
    }

    /** Shows everything carrying [tagId], across all folders. */
    fun openTag(tagId: String) = openFolder(null, DocumentFilter(tagIds = setOf(tagId)))

    fun openSettings(page: SettingsPage?) {
        open(LibrarySection.SETTINGS)
        settingsPage = page
    }

    /** Whether the search was opened from outside of the app: it starts anew, ready to type. */
    var searchesAnew by mutableStateOf(false)

    /** One step back; false when already at the start (the system then handles back). */
    fun back(foldersById: Map<String, FolderEntity>): Boolean = when {
        section == LibrarySection.NOTES && filter.isActive -> {
            filter = DocumentFilter()
            true
        }
        section == LibrarySection.NOTES && folderId != null -> {
            folderId = foldersById[folderId]?.parentId
            true
        }
        section == LibrarySection.SETTINGS && settingsPage != null && !settingsSideBySide -> {
            settingsPage = null
            true
        }
        section != LibrarySection.HOME -> {
            open(if (section.isPlace) LibrarySection.HOME else place)
            true
        }
        else -> false
    }

    val canGoBack: Boolean get() = section != LibrarySection.HOME

    companion object {
        val Saver: Saver<LibraryNavigator, Any> = listSaver(
            save = { listOf(it.section.name, it.folderId, it.filter.type?.name, ArrayList(it.filter.tagIds), it.place.name, it.settingsPage?.name) },
            restore = { saved ->
                @Suppress("UNCHECKED_CAST")
                LibraryNavigator(
                    section = section(saved[0]),
                    folderId = saved[1] as String?,
                    filter = DocumentFilter(
                        type = (saved[2] as String?)?.let(DocumentType::valueOf),
                        tagIds = (saved[3] as List<String>).toSet(),
                    ),
                    place = section(saved[4]).takeIf { it.isPlace } ?: LibrarySection.HOME,
                    settingsPage = SettingsPage.entries.firstOrNull { it.name == saved.getOrNull(5) },
                )
            },
        )

        /** What an older version saved may name a section that is gone. */
        private fun section(name: Any?) = LibrarySection.entries.firstOrNull { it.name == name } ?: LibrarySection.HOME
    }
}

/** What a widget, a launcher shortcut or the welcome asks of the library. */
sealed interface LibraryRequest {
    /** The notebooks of [folderId] (null = all). */
    data class Notes(val folderId: String? = null) : LibraryRequest

    /** The system's file picker, for everything that can be imported. */
    data object Import : LibraryRequest

    /** The search, ready to type. */
    data object Search : LibraryRequest

    /** A page of the settings. */
    data class Settings(val page: SettingsPage) : LibraryRequest
}

/** Sheets and dialogs the shell can show on top of any section. */
sealed interface Overlay {
    data class NewNotebook(val folderId: String?) : Overlay
    data class NewWhiteboard(val folderId: String?) : Overlay
    data class NewFolder(val parentId: String?) : Overlay
    data class RenameDocument(val doc: DocumentEntity) : Overlay
    data class RenameFolder(val folder: FolderEntity) : Overlay
    /** [currentFolderId] is where all of them are; [apart] says that they are not all at one place. */
    data class MoveDocuments(val ids: Set<String>, val currentFolderId: String?, val apart: Boolean = false) : Overlay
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
    /** Opens the system file picker and imports what is chosen, of any supported kind, into the given folder. */
    val importFiles: (folderId: String?) -> Unit,
    /** Shows how the import that runs in the background is doing. */
    val showImport: () -> Unit = {},
    /** Opens the sheet that brings notebooks back from a copy on this tablet. */
    val bringBackNotebooks: () -> Unit = {},
    /** Notebooks and folders being dragged into folders. */
    val drag: LibraryDragState? = null,
) {
    private var touched by mutableStateOf(emptySet<String>())

    /** Notes what is about to change its place because it was pinned or brought back. */
    fun touch(ids: Collection<String>) {
        touched = ids.toSet()
    }

    fun setPinned(ids: Collection<String>, pinned: Boolean) {
        touch(ids)
        vm.setPinned(ids, pinned)
    }

    /** What was touched last flies above the others; goes outside of `moving()`. */
    fun above(id: String): Modifier = Modifier.zIndex(if (id in touched) 1f else 0f)
}
