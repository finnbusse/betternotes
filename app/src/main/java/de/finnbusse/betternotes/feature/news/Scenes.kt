package de.finnbusse.betternotes.feature.news

import androidx.annotation.DrawableRes
import de.finnbusse.betternotes.feature.news.stage.signScene

/** All films, by the name of the feature they show. Each is made when it is first asked for. */
internal object Scenes {
    private val films = films16 + films151 + films15 + films142 + films14 + films13 + films123 + films122 + films121 + films12 + films11 + films10
    private val made = HashMap<String, Scene>()
    private val signs = HashMap<Int, Scene>()

    /** The names of all features that have a film. */
    val ids: Set<String> get() = films.keys

    /** The film of the feature [id], or null when it has none or it cannot be made. */
    @Synchronized
    fun of(id: String): Scene? = made[id] ?: runCatching { films[id]?.invoke() }.getOrNull()?.also { made[id] = it }

    /** What shows [feature]: its film or else its icon. */
    fun of(feature: Feature): Scene = of(feature.id) ?: sign(feature.icon)

    /** A calm picture for a feature without a film: its [icon], drawn on a page. */
    @Synchronized
    fun sign(@DrawableRes icon: Int): Scene = signs.getOrPut(icon) { signScene(icon) }
}
