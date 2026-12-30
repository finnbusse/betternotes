package de.finnbusse.betternotes.feature.news

import androidx.annotation.DrawableRes
import de.finnbusse.betternotes.feature.news.stage.signScene

/** All films, by the name of the feature they show. Each is made when it is first asked for. */
internal object Scenes {
    private val films = films15 + films142 + films14 + films13 + films123 + films122 + films121 + films12 + films11 + films10
    private val made = HashMap<String, Scene>()
    private val signs = HashMap<Int, Scene>()

    /** The names of all features that have a film. */
    val ids: Set<String> get() = films.keys

    /** The film of the feature [id], or null when it has none. */
    @Synchronized
    fun of(id: String): Scene? = made[id] ?: films[id]?.invoke()?.also { made[id] = it }

    /** A calm picture for a feature without a film: its [icon], drawn on a page. */
    @Synchronized
    fun sign(@DrawableRes icon: Int): Scene = signs.getOrPut(icon) { signScene(icon) }
}
