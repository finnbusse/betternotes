package de.finnbusse.betternotes.feature.welcome.tour

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The tour through the first page of a notebook. It runs on one document at a time and nowhere else; the editor that shows this document shows it. */
@Stable
class WelcomeTour {
    /** The document it runs on. */
    var docId by mutableStateOf<String?>(null)
        private set

    /** The notebook was made for the tour only and goes into the trash afterwards. */
    var isAgain = false
        private set

    /** So many editors show the document now. When a moment later there is none, somebody has left it, and the tour with it. */
    internal var editors = 0

    fun begin(docId: String, isAgain: Boolean = false) {
        this.isAgain = isAgain
        this.docId = docId
    }

    fun end() {
        docId = null
    }
}
