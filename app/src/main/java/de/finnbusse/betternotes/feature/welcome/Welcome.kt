package de.finnbusse.betternotes.feature.welcome

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.news.newsRoom
import de.finnbusse.betternotes.feature.welcome.ink.InkStage
import de.finnbusse.betternotes.feature.welcome.ink.InkWell
import de.finnbusse.betternotes.feature.welcome.ink.moves
import de.finnbusse.betternotes.feature.welcome.ink.rememberInkColors
import de.finnbusse.betternotes.feature.welcome.lander.Fountain
import de.finnbusse.betternotes.feature.welcome.lander.LanderControls
import de.finnbusse.betternotes.feature.welcome.lander.LanderForm
import de.finnbusse.betternotes.feature.welcome.lander.LanderPage
import de.finnbusse.betternotes.feature.welcome.lander.LanderPlay
import de.finnbusse.betternotes.feature.welcome.lander.Things
import de.finnbusse.betternotes.feature.welcome.setup.SetupControls
import de.finnbusse.betternotes.feature.welcome.setup.SetupForm
import de.finnbusse.betternotes.feature.welcome.setup.SetupPage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where the welcome leads. */
internal enum class WelcomeEnd {
    /** Into the library. */
    LIBRARY,

    /** Onto the first page of the first notebook, where the tour begins. */
    TOUR,

    /** Into the settings, where notebooks are brought back. */
    BRING_BACK,
}

/**
 * The welcome: the opening, the steps with one question each, and the way into the app. One body of ink goes through all of it.
 *
 * @param isAgain somebody goes through it once more: it begins over the app ([InkWell.isOpen]). Everything after that is the same.
 * @param onCovered the ink is over the app for the first time then, and nothing of it is seen any more
 * @param onEnd everything is ink: writes down what was chosen and puts the app behind the welcome where [WelcomeEnd] says. It comes
 *   back when that may be seen; then the ink drains and uncovers it.
 * @param onGone there is nothing left of the welcome
 */
@Composable
internal fun Welcome(
    state: WelcomeState,
    isAgain: Boolean,
    onEnd: suspend (WelcomeEnd) -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier,
    onCovered: suspend () -> Unit = {},
) {
    val ink = remember { InkWell() }
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val window = newsRoom()
    // A keyboard counts as there from the moment it sets out: all make room for it once, and not anew with every picture of it.
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.imeAnimationTarget).asPaddingValues()
    val top = insets.calculateTopPadding()
    val bottom = insets.calculateBottomPadding()
    val isLander = state.place == WelcomePlace.LANDER
    val form = remember(window, top, bottom, density.fontScale) { LanderForm(window, top, bottom, density.fontScale) }
    val steps = remember(window, top, bottom, density.fontScale) { SetupForm(window, top, bottom, density.fontScale) }
    val colors = rememberInkColors(ink, if (isLander) null else MaterialTheme.colorScheme.primary)
    val play = remember { LanderPlay(ink, Fountain(ink, Things.all)) }

    // One thing after another: while the ink covers everything, a second touch changes nothing.
    var isGoing by remember { mutableStateOf(false) }

    fun rest(): Float = if (state.place != WelcomePlace.LANDER) steps.level(state.place) else if (state.hasBegun) form.levelAfter else form.levelFirst

    remember {
        ink.onStretch = { haptics.tick() }
        ink.onTear = {
            haptics.confirm()
            state.hasBegun = true
        }
        ink.guest = play
        ink.isAlive = isLander
        if (state.hasBegun) play.showStill() else if (isAgain) {
            // From the first frame on the app is seen, until the ink is over it.
            ink.isOpen = true
            ink.snapTo(-.4f)
        }
    }

    // What is there when the window comes, and whenever it changes its size.
    var hasRisen by remember { mutableStateOf(false) }
    LaunchedEffect(form, steps, state.hasBegun, state.place) {
        if (isGoing) return@LaunchedEffect
        if (!hasRisen) {
            hasRisen = true
            if (state.hasBegun && isLander) ink.showFree()
            if (state.hasBegun || !isLander) ink.snapTo(rest()) else if (isAgain) {
                isGoing = true
                ink.flood()
                onCovered()
                ink.isOpen = false
                isGoing = false
            } else ink.snapTo(-.35f)
        }
        ink.rise(rest(), isRoom = !isLander)
    }
    // A keyboard that came while the ink drained is under it now.
    LaunchedEffect(isGoing) { if (!isGoing && hasRisen) ink.rise(rest(), isRoom = !isLander) }
    LaunchedEffect(state.hasBegun) { if (state.hasBegun) play.begin() }
    Tilt(ink)

    /** The ink rises over everything, [change] happens under it, and it drains again. */
    fun through(change: suspend () -> Unit) {
        if (isGoing) return
        isGoing = true
        scope.launch {
            try {
                ink.isAlive = true
                play.fountain.end()
                ink.flood()
                ink.takeDrop()
                change()
                // Back on the opening everything is there that had come out of the drop.
                if (state.place == WelcomePlace.LANDER && state.hasBegun) {
                    play.showStill()
                    ink.showFree()
                }
                ink.drain(rest())
            } finally {
                isGoing = false
                ink.isAlive = state.place == WelcomePlace.LANDER
            }
        }
    }

    // While the ink drains off the app, back is the app's again, as every touch is.
    var hasEnded by remember { mutableStateOf(false) }

    fun end(end: WelcomeEnd) {
        if (isGoing) return
        isGoing = true
        haptics.confirm()
        scope.launch {
            play.fountain.end()
            ink.flood()
            ink.takeDrop()
            onEnd(end)
            ink.isOpen = true
            hasEnded = true
            ink.drain()
            onGone()
        }
    }

    // The second touch of a double tap is not meant for the page that is only just coming.
    var coming by remember { mutableStateOf<Job?>(null) }
    fun isMeant() = coming?.isActive != true

    fun go(to: WelcomePlace) {
        if (isGoing) return
        haptics.tick()
        if (to == WelcomePlace.LANDER || isLander) through { state.go(to) } else {
            state.go(to)
            ink.ring(0f, ink.surface(0f), .9f)
            coming?.cancel()
            coming = scope.launch { delay(DOUBLE_TAP) }
        }
        // The steps lie still when nobody does anything.
        ink.isAlive = to == WelcomePlace.LANDER
    }

    BackHandler(enabled = !hasEnded && (!isLander || isAgain)) {
        if (isLander) end(WelcomeEnd.LIBRARY) else go(state.before())
    }

    InkStage(
        ink, colors, modifier, isPulled = isLander && !isGoing,
        onTap = {
            haptics.tick()
            scope.launch { ink.pullByItself() }
        },
        page = {
            if (!ink.isOpen) {
                if (isLander) LanderPage(play, ink, colors, form, window, state.hasBegun) else SetupPage(state, ink, colors, steps, { if (isMeant()) go(it) }, onSwipe = ::go)
            }
        },
        above = {
            if (!ink.isOpen && !isGoing) {
                if (isLander) {
                    LanderControls(
                        play, ink, form, bottom, state.hasBegun, stringResource(R.string.welcome_have),
                        onPull = { scope.launch { ink.pullByItself() } },
                        onStart = { go(WelcomePlace.NAME) },
                        onHave = { end(WelcomeEnd.BRING_BACK) },
                    )
                } else {
                    SetupControls(state, steps, { if (isMeant()) go(it) }, { if (isMeant()) end(it) })
                }
            }
        },
    )
}

/** ms in which a second touch belongs to the first. */
private const val DOUBLE_TAP = 300L

/** The page before this one. */
internal fun WelcomeState.before(): WelcomePlace = WelcomePlace.entries[(place.ordinal - 1).coerceAtLeast(0)]

/** The ink feels how the device is held, as long as the welcome is seen. */
@Composable
private fun Tilt(ink: InkWell) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(ink, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!moves()) return@repeatOnLifecycle
            val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return@repeatOnLifecycle
            val sensor = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return@repeatOnLifecycle
            val listener = object : SensorEventListener {
                private var lean = 0f

                override fun onSensorChanged(event: SensorEvent) {
                    val x = when (view.display?.rotation) {
                        Surface.ROTATION_90 -> -event.values[1]
                        Surface.ROTATION_180 -> -event.values[0]
                        Surface.ROTATION_270 -> event.values[1]
                        else -> event.values[0]
                    }
                    lean += (x / SensorManager.GRAVITY_EARTH - lean) * .12f
                    ink.tilt(lean)
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            try {
                awaitCancellation()
            } finally {
                sensors.unregisterListener(listener)
            }
        }
    }
}
