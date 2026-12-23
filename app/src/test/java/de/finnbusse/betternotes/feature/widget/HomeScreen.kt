package de.finnbusse.betternotes.feature.widget

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.robolectric.shadows.ShadowLooper
import kotlin.math.sin

/** A home screen to put widgets on: a wallpaper painted here, and app icons to compare sizes with. */
internal class HomeScreen(private val activity: Activity, night: Boolean) {
    private val density = activity.resources.displayMetrics.density
    private val root = FrameLayout(activity).also { it.background = null }

    init {
        root.addView(Wallpaper(activity, night), FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(root)
    }

    /** Places what [views] draw for a widget of [w] x [h] dp at ([x], [y]) dp, the way a launcher does. */
    fun place(views: RemoteViews, x: Int, y: Int, w: Int, h: Int): View {
        val host = FrameLayout(activity)
        root.addView(host, FrameLayout.LayoutParams(px(w), px(h)).apply { setMargins(px(x), px(y), 0, 0) })
        val view = views.apply(activity, host)
        host.addView(view, FrameLayout.LayoutParams(-1, -1))
        return view
    }

    fun icon(x: Int, y: Int, color: Int, size: Int = 60) {
        val icon = View(activity)
        icon.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        root.addView(icon, FrameLayout.LayoutParams(px(size), px(size)).apply { setMargins(px(x), px(y), 0, 0) })
    }

    private fun px(dp: Int) = (dp * density).toInt()

    /** Dunes under a wide sky, by day or by night. */
    class Wallpaper(context: Context, private val night: Boolean) : View(context) {
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val sky = if (night) intArrayOf(0xFF0E1626.toInt(), 0xFF26304A.toInt(), 0xFF5A4A58.toInt()) else intArrayOf(0xFF7FA6BC.toInt(), 0xFFC9D3CF.toInt(), 0xFFF0D9BC.toInt())
            paint.shader = LinearGradient(0f, 0f, 0f, h * 0.7f, sky, null, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = RadialGradient(w * 0.72f, h * 0.3f, h * 0.4f, if (night) 0x55E8E2D0 else 0x99FFF6E0.toInt(), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, paint)
            val dunes = if (night) intArrayOf(0xFF3A3440.toInt(), 0xFF2B2833.toInt(), 0xFF1B1A22.toInt()) else intArrayOf(0xFFD9B48C.toInt(), 0xFFC4946A.toInt(), 0xFFA8744F.toInt())
            dunes.forEachIndexed { i, color ->
                val top = h * (0.52f + 0.16f * i)
                val path = Path().apply {
                    moveTo(0f, h)
                    for (s in 0..60) {
                        val x = w * s / 60f
                        lineTo(x, top + h * 0.07f * sin(s / 60f * (4f + i) + i * 1.9f) + h * 0.02f * sin(s / 9f + i))
                    }
                    lineTo(w, h)
                    close()
                }
                paint.shader = LinearGradient(0f, top - h * 0.1f, 0f, top + h * 0.35f, color, Color.rgb(Color.red(color) * 4 / 5, Color.green(color) * 4 / 5, Color.blue(color) * 4 / 5), Shader.TileMode.CLAMP)
                canvas.drawPath(path, paint)
            }
        }
    }

    companion object {
        /** Draws a home screen and writes it to `build/outputs/roborazzi/<name>.png`. */
        fun picture(name: String, night: Boolean = false, build: HomeScreen.() -> Unit) {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { HomeScreen(it, night).build() }
                ShadowLooper.idleMainLooper()
                captureScreenRoboImage("build/outputs/roborazzi/$name.png")
            }
        }
    }
}
