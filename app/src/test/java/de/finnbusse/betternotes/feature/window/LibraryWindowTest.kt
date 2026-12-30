package de.finnbusse.betternotes.feature.window

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.LibraryLayout
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.share.OtherApp
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The library in every state it rests in: start, notes, folders, menus, choosing, moving, creating, importing, and what was deleted. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Windows.TABLET)
internal class LibraryWindowTest : WindowWalk() {
    @Test
    fun tablet() {
        library.fill()
        walk("tablet", area = "library") {
            start()
            notes()
            folders()
            choosing()
            dragging()
            documentDialogs()
            folderDialogs()
            creating()
            importing()
            deleted()
        }
    }

    @Test
    fun emptyTablet() = walk("tablet", area = "library_empty") { empty() }

    @Test
    @Config(qualifiers = Windows.PHONE)
    fun phone() {
        library.fill()
        walk("phone", area = "library") {
            start()
            notes()
            folders()
            choosing()
            dragging()
            documentDialogs()
            folderDialogs()
            creating()
            importing()
            deleted()
        }
    }

    @Test
    @Config(qualifiers = Windows.PHONE)
    fun emptyPhone() = walk("phone", area = "library_empty") { empty() }

    @Test
    @Config(qualifiers = Windows.SMALL_UPRIGHT)
    fun smallUpright() {
        library.fill()
        walk("small_upright", dark = false, area = "library") { mainScreens() }
    }

    @Test
    @Config(qualifiers = Windows.SMALL_LYING)
    fun smallLying() {
        library.fill()
        walk("small_lying", dark = false, area = "library") { mainScreens() }
    }

    @Test
    @Config(qualifiers = Windows.TABLET_ENGLISH)
    fun tabletEnglish() {
        library.fill()
        walk("tablet_english_large", fontScale = 1.3f, area = "library") { mainScreens() }
    }

    private fun mainScreens() {
        start()
        notes()
        folders()
        choosing()
        creating()
        deleted()
    }

    // ----------------------------------------------------------------- places

    private fun home() {
        closeAll()
        if (!isThere(R.string.library_nav_home)) hand(notesIntent())
        tap(R.string.library_nav_home)
    }

    private fun notesIntent(folder: String? = null) = if (folder == null) start(MainActivity.ACTION_NOTES) else start(MainActivity.ACTION_NOTES, MainActivity.EXTRA_FOLDER_ID to library.folder(folder))

    /** The notes or a folder of them, as cards, in the order they were changed. */
    private fun open(folder: String? = null, layout: LibraryLayout = LibraryLayout.GRID) {
        closeAll()
        if (isThere(R.string.library_selection_close)) tap(R.string.library_selection_close)
        runBlocking { app.settings.update { it.copy(libraryLayout = layout, librarySort = LibrarySort.MODIFIED) } }
        hand(notesIntent(folder))
    }

    // ------------------------------------------------------------------ the walk

    private fun start() {
        part("start", ::home) {
            await(R.string.library_new_notebook.takeIf { !isPhone } ?: R.string.library_options)
            keep(101, "start")
            tap(R.string.library_options)
            keep(102, "start_options")
            tap(R.string.library_filter)
            keep(108, "start_filter")
            tap(R.string.library_filter_pdfs)
            closeAll()
            keep(103, "start_only_pdfs")
            tap(R.string.library_filter_pdfs)
        }
        part("the menu of a card on start", ::home) {
            hold(card(PupilsLibrary.PHYSICS), first = true)
            keep(104, "start_card_menu")
        }
        part("the end of start", ::home) {
            toTheEnd()
            keep(105, "start_scrolled")
        }
        if (isPhone) {
            part("the drawer", { open() }) {
                tap(R.string.library_nav_open)
                keep(106, "drawer")
                tap(R.string.library_nav_unfold)
                keep(107, "drawer_folder_unfolded")
                back()
            }
        } else {
            part("the column", ::home) {
                if (isThere(R.string.library_nav_expand)) tap(R.string.library_nav_expand)
                tap(R.string.library_nav_unfold)
                keep(106, "column_folder_unfolded")
                tap(R.string.library_nav_collapse)
                keep(107, "column_closed")
                tap(R.string.library_nav_expand)
                if (isThere(R.string.library_nav_fold)) tap(R.string.library_nav_fold)
            }
        }
    }

    private fun notes() {
        part("notes", { open() }) {
            keep(110, "notes")
            tap(R.string.library_options)
            keep(111, "notes_options")
            tap(R.string.library_layout_list)
            keep(112, "notes_list")
            tap(R.string.library_options)
            keep(113, "notes_list_options")
            tap(R.string.library_layout_grid)
        }
        // As cards all of them have room in the window of the tablet.
        part("the end of the notes", { open(layout = if (isPhone) LibraryLayout.GRID else LibraryLayout.LIST) }) {
            toTheEnd()
            keep(114, "notes_scrolled")
        }
        part("filters", { open() }) {
            tap(R.string.library_options)
            tap(R.string.library_filter)
            keep(109, "notes_filter")
            tap("Klausur")
            keep(115, "notes_with_a_tag")
            tap(R.string.library_options)
            tap(R.string.library_filter)
            tap(R.string.library_filter_whiteboards)
            keep(116, "notes_nothing_found")
            tap(R.string.library_filter_reset, first = false)
        }
        part("tags", { open() }) {
            tap(R.string.library_options)
            tap(R.string.library_filter)
            tap(R.string.library_tags_manage)
            keep(117, "tags")
            tap(R.string.library_tags_edit, first = true)
            keep(118, "tag_edit")
            tap(R.string.library_tags_delete)
            keep(119, "tag_delete")
        }
    }

    private fun folders() {
        part("a folder", { open() }) {
            tap(card("Physik"))
            keep(120, "folder")
            tap(R.string.library_options)
            keep(121, "folder_options")
            tap(R.string.library_field_folder)
            keep(122, "folder_options_folder")
        }
        part("a folder in a folder", { open("Physik") }) {
            tap(card(PupilsLibrary.INNER))
            keep(123, "folder_in_folder")
            tap(R.string.library_options)
            tap(R.string.library_layout_list)
            keep(124, "folder_in_folder_list")
        }
        part("an empty folder", { open() }) {
            tap(card(PupilsLibrary.EMPTY))
            keep(125, "folder_empty")
        }
        part("the menu of a folder", { open() }) {
            hold(card("Physik"))
            keep(126, "folder_menu")
        }
        part("the menu of a notebook", { open() }) {
            hold(card(PupilsLibrary.PHYSICS))
            keep(127, "notes_card_menu")
        }
        part("menus of the list", { open(layout = LibraryLayout.LIST) }) {
            hold(card(PupilsLibrary.PHYSICS))
            keep(128, "notes_list_menu")
        }
    }

    private fun choosing() {
        part("choosing", { open() }) {
            tap(R.string.library_options)
            tap(R.string.library_action_select)
            keep(130, "choosing_none")
            tap(card(PupilsLibrary.PHYSICS))
            keep(131, "choosing_one")
            tap(R.string.action_more)
            keep(132, "choosing_one_more")
            closeAll()
            tap(card(WidgetTestLibrary.ANALYSIS))
            tap(card(WidgetTestLibrary.BIOLOGY))
            keep(133, "choosing_three")
            tap(R.string.action_more)
            keep(134, "choosing_three_more")
            tap(R.string.library_select_all)
            keep(135, "choosing_all")
            tap(R.string.library_selection_close)
        }
        part("choosing in the list", { open(layout = LibraryLayout.LIST) }) {
            hold(card(PupilsLibrary.PHYSICS))
            tap(R.string.library_action_select)
            tap(card(PupilsLibrary.SINGLE))
            keep(136, "choosing_in_the_list")
            tap(R.string.library_selection_close)
        }
    }

    private fun dragging() {
        part("dragging a notebook", { open() }) {
            carry(card(if (isPhone) WidgetTestLibrary.FORMULAS else PupilsLibrary.SINGLE), card("Physik")) { keep(140, "dragging_over_a_folder") }
            keep(141, "dragged")
            letPass(15_000)
        }
        part("dragging several notebooks", { open() }) {
            tap(R.string.library_options)
            tap(R.string.library_action_select)
            tap(card(WidgetTestLibrary.ANALYSIS))
            tap(card(PupilsLibrary.PHYSICS))
            carry(card(PupilsLibrary.PHYSICS), card(if (isPhone) PupilsLibrary.FINALS else PupilsLibrary.LANGUAGES)) { keep(142, "dragging_two") }
            keep(143, "dragged_two")
            tap(R.string.action_undo)
            letPass(15_000)
        }
    }

    private fun documentDialogs() {
        fun menu() {
            open()
            hold(card(PupilsLibrary.PHYSICS))
        }
        part("renaming", ::menu) {
            tap(R.string.action_rename)
            keep(144, "rename")
            keyboard(320)
            keep(145, "rename_with_keyboard")
            keyboard(0)
        }
        part("moving", ::menu) {
            tap(R.string.library_action_move)
            keep(146, "move")
            tap(R.string.library_new_folder)
            keep(147, "move_new_folder")
        }
        part("tags of a notebook", ::menu) {
            tap(R.string.library_action_tags)
            keep(148, "notebook_tags")
        }
        part("the colour", ::menu) {
            tap(R.string.library_action_color)
            keep(149, "notebook_color")
        }
        part("sharing", ::menu) {
            tap(R.string.action_share)
            keep(150, "share")
            tap(R.string.editor_export_png)
            keep(151, "share_pictures")
        }
        part("a copy", ::menu) {
            tap(R.string.action_duplicate)
            keep(152, "duplicated")
            letPass(6_000)
        }
        part("into the bin", { open() }) {
            hold(card(text(R.string.library_copy_title, PupilsLibrary.PHYSICS)))
            tap(R.string.library_action_trash)
            keep(153, "thrown_away")
            letPass(15_000)
        }
    }

    private fun folderDialogs() {
        fun menu() {
            open()
            hold(card("Physik"))
        }
        part("renaming a folder", ::menu) {
            tap(R.string.action_rename)
            keep(155, "folder_rename")
        }
        part("moving a folder", ::menu) {
            tap(R.string.library_action_move)
            keep(156, "folder_move")
        }
        part("the colour of a folder", ::menu) {
            tap(R.string.library_action_color)
            keep(157, "folder_color")
        }
        part("deleting a folder", { open("Physik") }) {
            hold(card(PupilsLibrary.INNER))
            tap(R.string.action_delete)
            keep(158, "folder_delete")
            tap(R.string.action_delete)
            keep(159, "folder_deleted")
            letPass(6_000)
        }
    }

    private fun creating() {
        part("the plus", { open() }) {
            tap(R.string.library_create)
            keep(160, "create")
            tap(R.string.type_notebook)
            keep(161, "new_notebook")
            keyboard(320)
            keep(162, "new_notebook_with_keyboard")
            keyboard(0)
        }
        part("the folder of a new notebook", { open() }) {
            tap(R.string.library_create)
            tap(R.string.type_notebook)
            tap(R.string.library_folder_root)
            keep(163, "new_notebook_folder")
        }
        part("a whiteboard", { open() }) {
            tap(R.string.library_create)
            tap(R.string.type_whiteboard)
            keep(164, "new_whiteboard")
        }
        part("a folder", { open() }) {
            tap(R.string.library_create)
            tap(R.string.library_field_folder)
            keep(165, "new_folder")
        }
        part("a notebook from start", ::home) {
            tap(if (isPhone) R.string.type_notebook else R.string.library_new_notebook)
            keep(166, "new_notebook_from_start")
        }
    }

    /** Brings [uris] from the file picker of the system. */
    private fun pick(vararg uris: Uri) {
        tap(R.string.library_create)
        tap(R.string.library_import)
        picked(*uris)
    }

    private fun importing() {
        Robolectric.setupContentProvider(OtherApp::class.java, OtherApp.AUTHORITY)
        OtherApp.reset()
        fun pdf(name: String, fixture: String = "fixture.pdf") = OtherApp.offer(name, PdfFixtures.copy(fixture).readBytes())
        part("importing", { open() }) {
            val held = CountDownLatch(1)
            OtherApp.hold = held
            try {
                pick(pdf("Arbeitsblatt Optik.pdf"))
                keep(170, "import_running")
            } finally {
                held.countDown()
                OtherApp.hold = null
            }
            settle(20)
        }
        part("a locked file", { open() }) {
            pick(pdf("Klausur 2025.pdf", "locked.pdf"))
            await(R.string.library_import_locked_title)
            keep(171, "import_locked")
        }
        part("a broken file", { open() }) {
            pick(OtherApp.offer("Kaputt.pdf", "%PDF-1.7 nothing".toByteArray()))
            await(R.string.library_import_unreadable_title)
            keep(172, "import_unreadable")
        }
        part("a file of another kind", { open() }) {
            pick(OtherApp.offer("Referat.docx", ByteArray(4_000) { 7 }))
            await(R.string.library_import_unsupported_title)
            keep(173, "import_unsupported")
        }
        part("a notebook of GoodNotes", { open() }) {
            pick(OtherApp.offer("Chemie.goodnotes", ByteArray(4_000) { 7 }))
            await(R.string.library_import_goodnotes_title)
            keep(174, "import_goodnotes")
        }
        part("many files", { open() }) {
            val held = CountDownLatch(1)
            val files = arrayOf(pdf("Blatt 1.pdf"), pdf("Klausur 2025.pdf", "locked.pdf"), pdf("Blatt 3.pdf"))
            OtherApp.hold = held
            try {
                // Each is looked at once; what is held is the import itself.
                OtherApp.free = OtherApp.opens.get() + files.size
                pick(*files)
                await(R.string.library_goodnotes_running_title)
                keep(175, "import_many_running")
                closeAll()
                scrollTo(said(R.string.library_goodnotes_row_running))
                keep(176, "import_many_in_the_background")
            } finally {
                held.countDown()
                OtherApp.hold = null
            }
            await(R.string.library_goodnotes_row_done)
            keep(177, "import_many_done_row")
            tap(R.string.library_goodnotes_row_done)
            keep(178, "import_many_done")
        }
    }

    private fun trash() {
        closeAll()
        if (isPhone) {
            open()
            tap(R.string.library_nav_open)
        } else if (!isThere(R.string.library_nav_trash)) {
            open()
        }
        tap(R.string.library_nav_trash)
    }

    private fun deleted() {
        part("the bin", ::trash) {
            keep(180, "bin")
            tap("Scan 12")
            keep(181, "bin_notebook_menu")
            tap(R.string.library_delete_forever)
            keep(182, "bin_delete_forever")
        }
        part("pages in the bin", ::trash) {
            tap("Biologie LK")
            keep(183, "bin_group_menu")
            closeAll()
            tap(text(R.string.trash_page_number, 3))
            keep(184, "bin_page_menu")
        }
        part("restoring", ::trash) {
            tap(R.string.library_trash_restore, first = true)
            keep(185, "bin_restored")
            letPass(6_000)
        }
        part("emptying the bin", ::trash) {
            tap(R.string.library_trash_empty_action)
            keep(186, "bin_empty_question")
            tap(R.string.library_trash_empty_confirm)
            keep(187, "bin_empty")
        }
    }

    private fun empty() {
        part("the first start") {
            keep(190, "welcome")
        }
        part("no notes", { open() }) {
            keep(191, "notes_empty")
            tap(R.string.library_create)
            keep(192, "notes_empty_create")
            back()
        }
        part("no notes in the list", { open(layout = LibraryLayout.LIST) }) {
            tap(R.string.library_options)
            keep(193, "notes_empty_options")
        }
        part("an empty bin", ::trash) {
            keep(194, "bin_never_used")
        }
        part("nothing to search in", { closeAll() }) {
            hand(start(MainActivity.ACTION_SEARCH))
            keep(195, "search_empty")
        }
        part("one notebook", { open() }) {
            WidgetTestLibrary(app).add("Mathematik", 1, pages = 1, ink = WidgetTestLibrary::integrals)
            runBlocking { app.library.observeDocuments().first() }
            home()
            keep(196, "start_one_notebook")
        }
    }
}
