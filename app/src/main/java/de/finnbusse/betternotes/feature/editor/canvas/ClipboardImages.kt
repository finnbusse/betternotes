package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.feature.editor.render.BoxItem

/**
 * Which image files belong to what lies on the engine's clipboard. The engine keeps the elements;
 * their files are in the folder of the notebook they were copied from, so pasting into another
 * notebook has to bring them along. One per process, like the clipboard. Main thread.
 */
internal object ClipboardImages {
    /** The notebook the clipboard was filled from. */
    var docId: String? = null
        private set
    private var assets: Set<String> = emptySet()

    /** The selected ones of [boxes], elements of a page of [docId], were just copied. */
    fun set(docId: String, boxes: List<BoxItem>) {
        this.docId = docId
        assets = boxes.filter { it.element.sel }.mapNotNullTo(LinkedHashSet()) { box -> box.image?.takeUnless { it.isBuiltInSticker }?.asset }
    }

    /** The files a paste into [target] has to bring along: none within the same notebook. */
    fun toBring(target: String): Set<String> = if (docId == target) emptySet() else assets
}
