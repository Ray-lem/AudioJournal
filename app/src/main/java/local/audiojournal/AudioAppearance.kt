package local.audiojournal

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import java.io.File
import androidx.core.graphics.ColorUtils

internal class AudioAppearance(val accent: Int, val blurCovers: Boolean) {
    companion object {
        val defaultAccent = Color.rgb(46, 113, 91)
        private const val preferences = "appearance"

        fun load(context: Context): AudioAppearance {
            val settings = context.getSharedPreferences(preferences, Context.MODE_PRIVATE)
            return AudioAppearance(settings.getInt("accent", defaultAccent), settings.getBoolean("blurCovers", false))
        }
    }

    fun save(context: Context) {
        context.getSharedPreferences(preferences, Context.MODE_PRIVATE).edit()
            .putInt("accent", accent).putBoolean("blurCovers", blurCovers).apply()
    }

    val ink = mix(0xFF192922.toInt(), accent, 0.12f)
    val muted = mix(0xFF52625B.toInt(), accent, 0.10f)
    val strong = mix(0xFF172720.toInt(), accent, if (Color.luminance(accent) > 0.40f) 0.29f else 0.56f)
    val pale = mix(Color.WHITE, accent, 0.15f)
    val paper = ColorUtils.setAlphaComponent(mix(Color.WHITE, accent, 0.07f), 208)
    val lightInk = mix(Color.WHITE, pale, 0.40f)
    val highlight = mix(0xFFF6EABD.toInt(), pale, 0.32f)

    fun backdrop() = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
        mix(0xFFF7FBF9.toInt(), accent, 0.32f),
        0xFFF7FBF8.toInt(),
        mix(0xFFF4F6FB.toInt(), accent, 0.23f)
    ))

    fun surface(color: Int, radius: Float, outline: Boolean = true) = GradientDrawable().apply {
        cornerRadius = radius
        if (outline && Color.alpha(color) > 0) {
            val alpha = Color.alpha(color)
            val base = ColorUtils.setAlphaComponent(color, 255)
            val light = Color.luminance(base) > 0.45f
            orientation = GradientDrawable.Orientation.TL_BR
            colors = intArrayOf(
                ColorUtils.setAlphaComponent(mix(base, Color.WHITE, if (light) 0.81f else 0.13f), minOf(255, alpha + 36)),
                color,
                ColorUtils.setAlphaComponent(mix(base, accent, if (light) 0.10f else 0.16f), maxOf(0, alpha - 29))
            )
            setStroke(1, if (light) 0xC9FFFFFF.toInt() else 0x59FFFFFF)
        } else {
            setColor(color)
        }
    }

    fun ripple(color: Int, radius: Float) =
        RippleDrawable(ColorStateList.valueOf(0x25809A89), surface(color, radius), null)

    fun cover(file: File, sample: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = if (blurCovers) maxOf(sample, 16) else sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
        if (!blurCovers) return bitmap

        // Downsample the actual image before any view receives it, including on older Android versions.
        val tiny = Bitmap.createScaledBitmap(bitmap, 6, 6, true)
        val blurred = Bitmap.createScaledBitmap(tiny, 96, 96, true)
        if (tiny !== bitmap) tiny.recycle()
        if (blurred !== bitmap) bitmap.recycle()
        return blurred
    }
}

internal fun mix(from: Int, to: Int, amount: Float): Int = ColorUtils.blendARGB(from, to, amount)
