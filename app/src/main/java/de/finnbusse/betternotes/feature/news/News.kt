package de.finnbusse.betternotes.feature.news

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import java.time.LocalDate

/** The number of a version of the app. "1.4" and "1.4.0" are the same one, said the short way. */
internal data class Version(val major: Int, val minor: Int, val patch: Int = 0) : Comparable<Version> {
    override fun compareTo(other: Version): Int = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)

    override fun toString(): String = if (patch == 0) "$major.$minor" else "$major.$minor.$patch"

    companion object {
        /** What [name] says, or null when that is no version. A word behind the number, as the preview has one, does not count. */
        fun of(name: String): Version? {
            val numbers = name.substringBefore('-').split('.').map { it.toIntOrNull() ?: return null }
            return if (numbers.size in 2..3) Version(numbers[0], numbers[1], numbers.getOrElse(2) { 0 }) else null
        }

        /** The version that is running. */
        val now: Version get() = checkNotNull(of(BuildConfig.VERSION_NAME))
    }
}

/** Something new that one notices: its [name], one short [line], and a [text] that says what it does and where it is. By its [id] the stage knows the film that shows it. */
internal class Feature(
    val id: String,
    @StringRes val name: Int,
    @StringRes val line: Int,
    @StringRes val text: Int,
    @DrawableRes val icon: Int,
    /** Where one can go through it oneself, for what is not in the film alone. */
    val way: Way? = null,
)

/** A way out of the news to what they tell of: the [word] on its button, and how the app goes there once they are closed. */
internal class Way(@StringRes val word: Int, val go: (AppContainer) -> Unit)

/** What one [version] brought: its [features], the most important ones first, and in one quiet line what there was [also]. */
internal class Release(
    val version: Version,
    val day: LocalDate,
    @StringRes val also: Int? = null,
    val features: List<Feature> = emptyList(),
)

/**
 * What is new in every version, the newest first. The list in the settings, the window that shows a
 * feature and the steps after an update all follow from it: a new version is one more [Release] here,
 * with its texts in `strings_news.xml`; a film can follow later. It can be written while the version is being
 * made, it is not seen before the app has that number (docs/DESIGN.md, "What is new").
 */
internal object News {
    val all: List<Release> = listOf(
        Release(
            Version(1, 6), LocalDate.of(2026, 12, 31),
            features = listOf(
                Feature(
                    "willkommen", R.string.news_welcome, R.string.news_welcome_line, R.string.news_welcome_text, R.drawable.ms_book,
                    Way(R.string.news_welcome_go) { it.welcome.again() },
                ),
            ),
        ),
        Release(
            Version(1, 5, 1), LocalDate.of(2026, 12, 31),
            features = listOf(Feature("einstellungen", R.string.news_settings, R.string.news_settings_line, R.string.news_settings_text, R.drawable.ms_settings)),
        ),
        Release(
            Version(1, 5), LocalDate.of(2026, 12, 31), also = R.string.news_1_5_also,
            features = listOf(
                Feature("einrasten", R.string.news_shapes_snap, R.string.news_shapes_snap_line, R.string.news_shapes_snap_text, R.drawable.ms_shapes),
                Feature("aendern", R.string.news_shapes_edit, R.string.news_shapes_edit_line, R.string.news_shapes_edit_text, R.drawable.ms_touch_app),
                Feature("anpassen", R.string.news_paper_adapt, R.string.news_paper_adapt_line, R.string.news_paper_adapt_text, R.drawable.ms_tune),
                Feature("pdfpapier", R.string.news_paper_pdf, R.string.news_paper_pdf_line, R.string.news_paper_pdf_text, R.drawable.ms_picture_as_pdf),
                Feature("menues", R.string.news_menus, R.string.news_menus_line, R.string.news_menus_text, R.drawable.ms_view_list),
            ),
        ),
        Release(
            Version(1, 4, 2), LocalDate.of(2026, 12, 30), also = R.string.news_1_4_2_also,
            features = listOf(
                Feature("neuerungen", R.string.news_changelog, R.string.news_changelog_line, R.string.news_changelog_text, R.drawable.ms_info),
            ),
        ),
        Release(Version(1, 4, 1), LocalDate.of(2026, 12, 30), also = R.string.news_1_4_1_also),
        Release(
            Version(1, 4), LocalDate.of(2026, 12, 27), also = R.string.news_1_4_also,
            features = listOf(
                Feature("kritzeln", R.string.news_scratch_out, R.string.news_scratch_out_line, R.string.news_scratch_out_text, R.drawable.ms_ink_eraser),
                Feature("einkreisen", R.string.news_encircle, R.string.news_encircle_line, R.string.news_encircle_text, R.drawable.ms_lasso_select),
                Feature("auswahl", R.string.news_pull_selection, R.string.news_pull_selection_line, R.string.news_pull_selection_text, R.drawable.ms_swipe),
                Feature("ecken", R.string.news_shape_corners, R.string.news_shape_corners_line, R.string.news_shape_corners_text, R.drawable.ms_change_history),
            ),
        ),
        Release(
            Version(1, 3), LocalDate.of(2026, 12, 26), also = R.string.news_1_3_also,
            features = listOf(
                Feature("regler", R.string.news_sliders, R.string.news_sliders_line, R.string.news_sliders_text, R.drawable.ms_linear_scale),
                Feature("tastatur", R.string.news_formula_keys, R.string.news_formula_keys_line, R.string.news_formula_keys_text, R.drawable.ms_keyboard),
                Feature("kurve", R.string.news_along_curve, R.string.news_along_curve_line, R.string.news_along_curve_text, R.drawable.ms_trending_up),
                Feature("wieder", R.string.news_graph_again, R.string.news_graph_again_line, R.string.news_graph_again_text, R.drawable.ms_edit),
            ),
        ),
        Release(
            Version(1, 2, 3), LocalDate.of(2026, 12, 25), also = R.string.news_1_2_3_also,
            features = listOf(
                Feature("tabs", R.string.news_tabs_aside, R.string.news_tabs_aside_line, R.string.news_tabs_aside_text, R.drawable.ms_tabs),
                Feature("geodreieck", R.string.news_set_square, R.string.news_set_square_line, R.string.news_set_square_text, R.drawable.ms_square_foot),
                Feature("koordinaten", R.string.news_coordinates, R.string.news_coordinates_line, R.string.news_coordinates_text, R.drawable.ms_insights),
                Feature("platz", R.string.news_make_room, R.string.news_make_room_line, R.string.news_make_room_text, R.drawable.ms_height),
                Feature("teilen", R.string.news_share_into, R.string.news_share_into_line, R.string.news_share_into_text, R.drawable.ms_ios_share),
                Feature("marker", R.string.news_line_marker, R.string.news_line_marker_line, R.string.news_line_marker_text, R.drawable.ms_ink_highlighter),
            ),
        ),
        Release(
            Version(1, 2, 2), LocalDate.of(2026, 12, 25), also = R.string.news_1_2_2_also,
            features = listOf(
                Feature("widget", R.string.news_widget, R.string.news_widget_line, R.string.news_widget_text, R.drawable.ms_widgets),
                Feature("schnell", R.string.news_quick_access, R.string.news_quick_access_line, R.string.news_quick_access_text, R.drawable.ms_bolt),
                Feature("karte", R.string.news_out_of_card, R.string.news_out_of_card_line, R.string.news_out_of_card_text, R.drawable.ms_open_in_full),
            ),
        ),
        Release(
            Version(1, 2, 1), LocalDate.of(2026, 12, 24), also = R.string.news_1_2_1_also,
            features = listOf(
                Feature("zwei", R.string.news_two_notebooks, R.string.news_two_notebooks_line, R.string.news_two_notebooks_text, R.drawable.ms_splitscreen_right),
                Feature("staende", R.string.news_earlier, R.string.news_earlier_line, R.string.news_earlier_text, R.drawable.ms_history),
                Feature("korb", R.string.news_page_trash, R.string.news_page_trash_line, R.string.news_page_trash_text, R.drawable.ms_restore_from_trash),
                Feature("kopie", R.string.news_device_copy, R.string.news_device_copy_line, R.string.news_device_copy_text, R.drawable.ms_folder_copy),
                Feature("lesbar", R.string.news_readable_ink, R.string.news_readable_ink_line, R.string.news_readable_ink_text, R.drawable.ms_contrast),
                Feature("pin", R.string.news_pin, R.string.news_pin_line, R.string.news_pin_text, R.drawable.ms_keep),
            ),
        ),
        Release(
            Version(1, 2), LocalDate.of(2026, 12, 9), also = R.string.news_1_2_also,
            features = listOf(
                Feature("ziehen", R.string.news_pull_page, R.string.news_pull_page_line, R.string.news_pull_page_text, R.drawable.ms_note_add),
                Feature("seiten", R.string.news_page_panel, R.string.news_page_panel_line, R.string.news_page_panel_text, R.drawable.ms_side_navigation),
                Feature("scannen", R.string.news_scan, R.string.news_scan_line, R.string.news_scan_text, R.drawable.ms_document_scanner),
                Feature("goodnotes", R.string.news_goodnotes, R.string.news_goodnotes_line, R.string.news_goodnotes_text, R.drawable.ms_move_to_inbox),
                Feature("server", R.string.news_server, R.string.news_server_line, R.string.news_server_text, R.drawable.ms_dns),
                Feature("ordner", R.string.news_into_folder, R.string.news_into_folder_line, R.string.news_into_folder_text, R.drawable.ms_drive_file_move),
            ),
        ),
        Release(
            Version(1, 1), LocalDate.of(2026, 12, 7), also = R.string.news_1_1_also,
            features = listOf(
                Feature("bleistift", R.string.news_pencil, R.string.news_pencil_line, R.string.news_pencil_text, R.drawable.ms_stylus_pencil),
                Feature("seitentext", R.string.news_page_text, R.string.news_page_text_line, R.string.news_page_text_text, R.drawable.ms_text_fields),
                Feature("inhalt", R.string.news_pdf_contents, R.string.news_pdf_contents_line, R.string.news_pdf_contents_text, R.drawable.ms_toc),
                Feature("lesen", R.string.news_read_mode, R.string.news_read_mode_line, R.string.news_read_mode_text, R.drawable.ms_auto_stories),
                Feature("sichern", R.string.news_folder_backup, R.string.news_folder_backup_line, R.string.news_folder_backup_text, R.drawable.ms_backup),
            ),
        ),
        Release(
            Version(1, 0), LocalDate.of(2026, 12, 5), also = R.string.news_1_0_also,
            features = listOf(
                Feature("schreiben", R.string.news_pens, R.string.news_pens_line, R.string.news_pens_text, R.drawable.ms_stylus_fountain_pen),
                Feature("halten", R.string.news_hold_shape, R.string.news_hold_shape_line, R.string.news_hold_shape_text, R.drawable.ms_gesture),
                Feature("pdf", R.string.news_pdf_ink, R.string.news_pdf_ink_line, R.string.news_pdf_ink_text, R.drawable.ms_edit_document),
                Feature("aufnahmen", R.string.news_recordings, R.string.news_recordings_line, R.string.news_recordings_text, R.drawable.ms_mic),
                Feature("whiteboard", R.string.news_whiteboard, R.string.news_whiteboard_line, R.string.news_whiteboard_text, R.drawable.ms_draw_abstract),
                Feature("suche", R.string.news_search, R.string.news_search_line, R.string.news_search_text, R.drawable.ms_search),
            ),
        ),
    )

    /** Everything up to the version [now]. */
    fun until(now: Version): List<Release> = all.filter { it.version <= now }

    /**
     * What somebody who knows everything up to [seen] has not been shown yet, up to [now]: the newest
     * version, and those before it for as long as all of them stay within [MOST_STEPS]. A version is
     * shown whole or not at all.
     */
    fun since(seen: Version, now: Version): List<Release> {
        val unseen = until(now).filter { it.version > seen && it.features.isNotEmpty() }
        var steps = 0
        return unseen.takeWhile { release ->
            steps += release.features.size
            release === unseen.first() || steps <= MOST_STEPS
        }
    }

    /** More than that nobody looks at in one go. */
    private const val MOST_STEPS = 6
}
