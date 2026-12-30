package de.finnbusse.betternotes.feature.news.tryout

/** The features that one tries oneself instead of seeing a film about them, by their names. */
internal object Tryouts {
    private val all: Map<String, () -> Trial> = mapOf(
        "einrasten" to ::Snapping,
        "aendern" to ::Changing,
        "regler" to ::Sliding,
        "anpassen" to ::Papering,
        "kritzeln" to ::Scribbling,
    )

    val ids: Set<String> get() = all.keys

    /** A new try-out of the feature [id], or null when it has a film. */
    fun of(id: String): Trial? = all[id]?.invoke()
}
