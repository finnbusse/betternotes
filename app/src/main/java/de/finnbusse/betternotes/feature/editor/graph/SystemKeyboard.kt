package de.finnbusse.betternotes.feature.editor.graph

import android.view.View
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat

/**
 * How the keyboard of the system moves on this device, as it was seen last by any window of the app.
 * The formula keyboard takes its place and moves alike. Main thread.
 */
internal object SystemKeyboard {
    var curve by mutableStateOf(KeyboardCurve.UNSEEN)
        private set

    /** Tells of [animation]; one that a finger leads, or that is over at once, has no curve of its own. */
    fun seen(animation: WindowInsetsAnimationCompat) {
        val easing = animation.interpolator ?: return
        if (animation.typeMask and WindowInsetsCompat.Type.ime() == 0 || animation.durationMillis <= 0) return
        curve = KeyboardCurve(animation.durationMillis.toInt(), Easing { easing.getInterpolation(it) })
    }

    /** Nobody has seen it yet. */
    fun forget() {
        curve = KeyboardCurve.UNSEEN
    }
}

/** Watches the keyboard of the system in this window for [SystemKeyboard]. It changes nothing on its way. */
@Composable
internal fun WatchSystemKeyboard() {
    val view = LocalView.current
    DisposableEffect(view) {
        // Compose watches its own view; there is room for one who watches at each
        val content: View? = view.rootView.findViewById(android.R.id.content)
        if (content != null && content !== view) {
            ViewCompat.setWindowInsetsAnimationCallback(
                content,
                object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                    override fun onStart(animation: WindowInsetsAnimationCompat, bounds: WindowInsetsAnimationCompat.BoundsCompat): WindowInsetsAnimationCompat.BoundsCompat {
                        SystemKeyboard.seen(animation)
                        return bounds
                    }

                    override fun onProgress(insets: WindowInsetsCompat, running: List<WindowInsetsAnimationCompat>) = insets
                },
            )
        }
        onDispose { if (content != null && content !== view) ViewCompat.setWindowInsetsAnimationCallback(content, null) }
    }
}
