package de.finnbusse.betternotes.feature.window

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.settings.FakeCipher
import de.finnbusse.betternotes.feature.settings.FakeWebDav
import de.finnbusse.betternotes.feature.settings.backup.ReplacedLibraries
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.share.OtherApp
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The settings with every sheet and dialog they lead to. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Windows.TABLET)
internal class SettingsWindowTest : WindowWalk() {
    private lateinit var server: FakeWebDav

    @Before
    fun fillTablet() {
        server = FakeWebDav()
        put("serverBackup", ServerBackup(app, FakeCipher(), server.client))
        library.fill()
        Robolectric.setupContentProvider(OtherApp::class.java, OtherApp.AUTHORITY)
        OtherApp.reset()
    }

    @After
    fun closeServer() = server.close()

    @Test
    fun tablet() = walk("tablet", "settings") { everything() }

    @Test
    @Config(qualifiers = Windows.PHONE)
    fun phone() = walk("phone", "settings") { everything() }

    @Test
    @Config(qualifiers = Windows.SMALL_UPRIGHT)
    fun smallUpright() = walk("small_upright", "settings", dark = false) { mainScreens() }

    @Test
    @Config(qualifiers = Windows.SMALL_LYING)
    fun smallLying() = walk("small_lying", "settings", dark = false) { mainScreens() }

    @Test
    @Config(qualifiers = Windows.TABLET_ENGLISH)
    fun tabletEnglish() = walk("tablet_english_large", "settings", fontScale = 1.3f) { mainScreens() }

    private fun mainScreens() {
        list()
        paperAndLanguage()
        server()
    }

    private fun everything() {
        list()
        paperAndLanguage()
        personal()
        copies()
        server()
        about()
        backupFile()
    }

    private fun settings() {
        closeAll()
        if (isPhone) {
            hand(start(MainActivity.ACTION_NOTES))
            tap(R.string.library_nav_open)
        }
        tap(R.string.library_nav_settings)
    }

    /** The page [point] of the menu; on a tablet it stands beside it. */
    private fun page(point: Int) {
        settings()
        tap(point)
    }

    private fun list() {
        part("the menu", ::settings) {
            keep(300, "menu")
        }
        part("pen", { page(R.string.settings_input) }) {
            keep(301, "pen")
            scrollTo(said(R.string.settings_keep_on))
            keep(302, "pen_end")
        }
        part("handwriting", { page(R.string.settings_handwriting_short) }) {
            keep(303, "handwriting")
        }
        part("the look of the app", { page(R.string.settings_appearance) }) {
            tap(R.string.settings_dynamic)
            keep(304, "look")
            tap(R.string.settings_theme_light)
            keep(305, "look_light")
            tap(R.string.settings_theme_dark)
            tap(R.string.settings_dynamic)
        }
        part("data", { page(R.string.settings_data) }) {
            keep(306, "data")
            scrollTo(said(R.string.settings_storage))
            keep(307, "data_end")
        }
        part("the news", { page(R.string.news_title) }) {
            keep(308, "news")
        }
    }

    private fun paperAndLanguage() {
        part("paper", { page(R.string.settings_paper) }) {
            keep(310, "paper")
            if (isPhone) {
                scrollTo(said(R.string.settings_scroll_horizontal))
                keep(311, "paper_scrolled")
            }
        }
        part("language", { page(R.string.settings_handwriting_short) }) {
            scrollTo(said(R.string.settings_hwr_language))
            tap(R.string.settings_hwr_language)
            keep(312, "language")
        }
        part("no model", { page(R.string.settings_handwriting_short) }) {
            scrollTo(said(R.string.settings_hwr_model))
            tap(R.string.settings_hwr_delete)
            keep(313, "model_missing")
            backend.downloadedTags += "de-DE"
            app.handwriting.refreshStatus()
        }
    }

    private fun personal() {
        part("the name", { page(R.string.settings_appearance) }) {
            scrollTo(said(R.string.settings_name))
            tap(R.string.settings_name)
            keep(315, "name")
            keyboard(320)
            keep(316, "name_with_keyboard")
            keyboard(0)
        }
        part("widgets", ::settings) {
            scrollTo(said(R.string.settings_widgets))
            tap(R.string.settings_widgets)
            keep(317, "widgets")
            tap(R.string.widget_notebook)
            keep(318, "widget_notebook")
        }
        part("the widget of a folder", ::settings) {
            scrollTo(said(R.string.settings_widgets))
            tap(R.string.settings_widgets)
            tap(R.string.widget_folder)
            keep(319, "widget_folder")
        }
    }

    private fun copies() {
        fun copy() {
            page(R.string.settings_data)
            scrollTo(said(R.string.copy_title))
            tap(R.string.copy_title)
        }
        part("no copy on the tablet", {
            runBlocking { app.tabletCopy.setEnabled(false) }
            copy()
        }) {
            keep(320, "tablet_copy_off")
        }
        part("the copy on the tablet", {
            runBlocking {
                app.tabletCopy.setEnabled(true)
                app.tabletCopy.run()
            }
            copy()
        }) {
            keep(321, "tablet_copy")
            tap(R.string.copy_restore)
            await(R.string.settings_server_restore_all)
            keep(322, "tablet_copy_notebooks")
            tap(containing(PupilsLibrary.SINGLE))
            keep(323, "tablet_copy_versions")
            back()
            tap(R.string.settings_server_restore_all)
            keep(324, "tablet_copy_replace")
        }
        part("no earlier copy", ::copy) {
            tap(R.string.copy_earlier)
            keep(325, "tablet_copy_earlier_none")
        }
        part("the backup into a folder", { page(R.string.settings_data) }) {
            scrollTo(said(R.string.settings_folder_backup))
            tap(R.string.settings_folder_backup)
            keep(326, "folder_backup")
        }
        part("notebooks of GoodNotes", { page(R.string.settings_data) }) {
            scrollTo(said(R.string.library_goodnotes_entry))
            tap(R.string.library_goodnotes_entry)
            keep(327, "goodnotes")
        }
    }

    private fun server() {
        fun sheet() {
            page(R.string.settings_data)
            scrollTo(said(R.string.settings_server_backup))
            tap(R.string.settings_server_backup)
        }
        part("a server", ::sheet) {
            keep(330, "server_account")
            tap(R.string.settings_server_kind_webdav)
            keep(331, "server_account_webdav")
            type(server.url, into = 0)
            type("anna", into = 1)
            type("geheim", into = 2)
            tap(R.string.action_save)
            await(R.string.settings_server_problem_wrong_password)
            keep(332, "server_account_wrong_password")
            keyboard(320)
            keep(333, "server_account_with_keyboard")
            keyboard(0)
        }
        part("the server is known", {
            app.serverBackup.saveAccount(server.url, "anna", "BetterNotes-Backup", server.password)
            sheet()
        }) {
            keep(334, "server_pending")
            tap(R.string.settings_server_account)
            keep(335, "server_change")
            scrollTo(said(R.string.settings_server_remove))
            tap(R.string.settings_server_remove)
            keep(336, "server_remove")
        }
        part("the backup on the server", {
            runBlocking { app.serverBackup.sync() }
            sheet()
        }) {
            keep(337, "server")
            tap(R.string.settings_server_restore)
            await(R.string.settings_server_restore_all)
            keep(338, "server_notebooks")
            tap(containing(PupilsLibrary.SINGLE))
            keep(339, "server_versions")
            back()
            tap(R.string.settings_server_restore_all)
            keep(340, "server_replace")
        }
        part("the server is gone", {
            server.password = "changed"
            runBlocking { app.serverBackup.sync() }
            settings()
        }) {
            keep(342, "menu_server_problem")
            tap(R.string.settings_data)
            scrollTo(said(R.string.settings_server_backup))
            keep(341, "server_problem")
        }
    }

    private fun about() {
        part("a library that was replaced", {
            closeAll()
            hand(start(MainActivity.ACTION_NOTES))
            ReplacedLibraries(context.filesDir).run {
                prepare("one") { it.write(ByteArray(4_000)) }
                take("one", emptyMap(), { 19 }, System.currentTimeMillis() - 26 * 3_600_000L)
            }
            page(R.string.settings_data)
        }) {
            scrollTo(said(R.string.copy_replaced))
            tap(R.string.copy_replaced)
            keep(346, "replaced")
            tap(containing(text(R.string.copy_replaced_before, "").trim()))
            keep(347, "replaced_go_back")
            closeAll()
            tap(R.string.copy_replaced)
            tap(R.string.copy_replaced_delete)
            keep(348, "replaced_delete")
        }
        part("licences", ::settings) {
            scrollTo(said(R.string.settings_licenses))
            tap(R.string.settings_licenses)
            keep(345, "licenses")
        }
    }

    /** Writes the backup file and reads it again; what comes after that is the end of this app. */
    private fun backupFile() {
        val written = ByteArrayOutputStream()
        part("a backup file", { page(R.string.settings_data) }) {
            scrollTo(said(R.string.settings_backup_export))
            val uri = OtherApp.uri("BetterNotes.zip")
            shadowOf(context.contentResolver).registerOutputStream(uri, written)
            tap(R.string.settings_backup_export)
            picked(uri)
            await(R.string.settings_backup_done_title)
            keep(350, "backup_done")
        }
        part("no backup file", { page(R.string.settings_data) }) {
            scrollTo(said(R.string.settings_backup_import))
            tap(R.string.settings_backup_import)
            picked(OtherApp.offer("Referat.zip", PdfFixtures.copy("fixture.pdf").readBytes()))
            await(R.string.settings_restore_failed_title)
            keep(351, "backup_unreadable")
        }
        part("reading a backup file", { page(R.string.settings_data) }) {
            scrollTo(said(R.string.settings_backup_import))
            tap(R.string.settings_backup_import)
            picked(OtherApp.offer("BetterNotes.zip", written.toByteArray()))
            await(R.string.settings_restore_confirm_title)
            keep(352, "backup_replace")
            tap(R.string.settings_restore_confirm_action)
            await(R.string.settings_restore_restart)
            keep(353, "backup_restored")
        }
    }
}
