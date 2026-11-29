package local.audiojournal

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.text.TextUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.Player
import java.io.File
import java.util.Locale

internal enum class PlayerGlyph { SETTINGS, HOME, CLOSE, SLEEP, CAPTIONS, PLAY, PAUSE, BACK_TEN, FORWARD_TEN, PREVIOUS, NEXT, REPEAT, REPEAT_ONE }

internal class GlyphButton(context: Context, glyph: PlayerGlyph, description: String, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var symbol = glyph
        set(value) { if (field != value) { field = value; invalidate() } }
    var tint = color
        set(value) { if (field != value) { field = value; invalidate() } }
    var iconDp = 30

    init {
        contentDescription = description
        isFocusable = true
        background = RippleDrawable(ColorStateList.valueOf(0x307F9B8A), null,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun onDraw(canvas: Canvas) {
        val side = minOf(width, height, (iconDp * resources.displayMetrics.density).toInt())
        canvas.save()
        canvas.translate((width - side) / 2f, (height - side) / 2f)
        canvas.scale(side / 24f, side / 24f)
        paint.color = tint
        paint.alpha = if (isEnabled) 255 else 95
        paint.strokeWidth = 1.8f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        fun line(x: Float, y: Float, x2: Float, y2: Float) {
            paint.style = Paint.Style.STROKE
            canvas.drawLine(x, y, x2, y2, paint)
        }
        fun triangle(x: Float, y: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            val shape = Path().apply { moveTo(x, y); lineTo(x2, y2); lineTo(x3, y3); close() }
            paint.style = Paint.Style.FILL
            canvas.drawPath(shape, paint)
        }
        fun number(value: String, y: Float, size: Float) {
            paint.style = Paint.Style.FILL
            paint.textSize = size
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(value, 12f, y, paint)
        }
        when (symbol) {
            PlayerGlyph.SETTINGS -> {
                paint.style = Paint.Style.STROKE
                canvas.drawCircle(12f, 12f, 6.3f, paint)
                canvas.drawCircle(12f, 12f, 2.5f, paint)
                repeat(8) {
                    val angle = it * Math.PI / 4
                    val x = kotlin.math.cos(angle).toFloat()
                    val y = kotlin.math.sin(angle).toFloat()
                    line(12 + x * 6.3f, 12 + y * 6.3f, 12 + x * 9.1f, 12 + y * 9.1f)
                }
            }
            PlayerGlyph.HOME -> {
                line(3f, 11f, 12f, 4f); line(12f, 4f, 21f, 11f)
                line(5.5f, 9.5f, 5.5f, 20f); line(18.5f, 9.5f, 18.5f, 20f)
                line(5.5f, 20f, 10f, 20f); line(14f, 20f, 18.5f, 20f)
                line(10f, 20f, 10f, 14f); line(10f, 14f, 14f, 14f); line(14f, 14f, 14f, 20f)
            }
            PlayerGlyph.CLOSE -> { line(5f, 9f, 12f, 16f); line(12f, 16f, 19f, 9f) }
            PlayerGlyph.SLEEP -> {
                paint.style = Paint.Style.STROKE
                canvas.drawCircle(12f, 13f, 7.2f, paint)
                line(12f, 8.5f, 12f, 13f); line(12f, 13f, 15f, 14.5f)
                line(4f, 5.5f, 7.5f, 2.8f); line(16.5f, 2.8f, 20f, 5.5f)
                line(7f, 18.5f, 5.5f, 21f); line(17f, 18.5f, 18.5f, 21f)
            }
            PlayerGlyph.CAPTIONS -> {
                paint.style = Paint.Style.STROKE
                canvas.drawRoundRect(2.8f, 5.4f, 21.2f, 18.6f, 2.6f, 2.6f, paint)
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 8.7f
                paint.typeface = Typeface.DEFAULT_BOLD
                canvas.drawText("CC", 12f, 15.1f, paint)
            }
            PlayerGlyph.PLAY -> triangle(7f, 4f, 20f, 12f, 7f, 20f)
            PlayerGlyph.PAUSE -> {
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(6f, 5f, 10f, 19f, 1f, 1f, paint)
                canvas.drawRoundRect(14f, 5f, 18f, 19f, 1f, 1f, paint)
            }
            PlayerGlyph.BACK_TEN, PlayerGlyph.FORWARD_TEN -> {
                val back = symbol == PlayerGlyph.BACK_TEN
                paint.style = Paint.Style.STROKE
                canvas.drawArc(RectF(4f, 5f, 20f, 21f), if (back) 239f else 306f, 297f, false, paint)
                if (back) triangle(4f, 4f, 4f, 10f, 10f, 9f)
                else triangle(20f, 4f, 20f, 10f, 14f, 9f)
                number("10", 16f, 7.4f)
            }
            PlayerGlyph.PREVIOUS -> { line(5f, 5f, 5f, 19f); triangle(19f, 5f, 19f, 19f, 7f, 12f) }
            PlayerGlyph.NEXT -> { line(19f, 5f, 19f, 19f); triangle(5f, 5f, 5f, 19f, 17f, 12f) }
            PlayerGlyph.REPEAT, PlayerGlyph.REPEAT_ONE -> {
                line(4f, 10f, 4f, 6f); line(4f, 6f, 19f, 6f)
                line(16f, 3f, 19f, 6f); line(19f, 6f, 16f, 9f)
                line(20f, 14f, 20f, 18f); line(20f, 18f, 5f, 18f)
                line(8f, 15f, 5f, 18f); line(5f, 18f, 8f, 21f)
                if (symbol == PlayerGlyph.REPEAT_ONE) number("1", 15f, 8f)
            }
        }
        canvas.restore()
    }
}

internal data class PlaybackState(
    val title: String,
    val actors: String,
    val album: String?,
    val cover: File?,
    val playing: Boolean,
    val canPlay: Boolean,
    val seekable: Boolean,
    val position: Long,
    val duration: Long,
    val repeat: Int,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
    val cues: List<Cue> = emptyList(),
)

internal class PlaybackPanel(
    private val context: Context,
    private val appearance: AudioAppearance,
    private val toggle: () -> Unit,
    private val seek: (Long) -> Unit,
    private val jump: (Long) -> Unit,
    private val move: (Int) -> Unit,
    private val cycleRepeat: () -> Unit,
    private val openSleepTimer: () -> Unit,
) {
    private val ink = appearance.ink
    private val muted = appearance.muted
    private val green = appearance.strong
    private val yellow = appearance.highlight
    private val pale = appearance.lightInk
    private var state: PlaybackState? = null
    private val settings = context.getSharedPreferences("player", Context.MODE_PRIVATE)
    private var captionsEnabled = settings.getBoolean("captions-visible", true)
    val needsCaptionTicks get() = expanded != null && captionsEnabled && state?.cues?.isNotEmpty() == true
    private var expanded: Expanded? = null
    private var preview = false

    private val miniTitle = text("", 14, Color.WHITE, true).apply { oneLine() }
    private val miniSub = text("", 11, pale).apply { oneLine() }
    private val miniCover = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val miniPlay = icon(PlayerGlyph.PLAY, "播放", yellow, toggle)
    private val miniBack = icon(PlayerGlyph.BACK_TEN, "倒退 10 秒", pale) { jump(-10_000) }
    private val miniForward = icon(PlayerGlyph.FORWARD_TEN, "快进 10 秒", pale) { jump(10_000) }
    val mini: View = row().apply {
        visibility = View.GONE
        background = rounded(green, 14)
        setPadding(dp(7), dp(4), dp(1), dp(4))
        val coverFrame = frameForCover(miniCover, 9)
        val info = column().apply {
            setPadding(dp(8), 0, dp(2), 0)
            addView(miniTitle)
            addView(miniSub)
        }
        val summary = row().apply {
            minimumHeight = dp(48)
            isFocusable = true
            setOnClickListener { showExpanded() }
            addView(coverFrame, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        }
        addView(summary, LinearLayout.LayoutParams(0, -2, 1f))
        for (control in listOf(miniBack, miniPlay, miniForward)) addView(control, size(43, 48))
    }

    private class Expanded(
        val dialog: Dialog, val title: TextView, val album: TextView, val actors: TextView,
        val cover: ImageView, val play: GlyphButton, val back: GlyphButton, val forward: GlyphButton,
        val previous: GlyphButton, val next: GlyphButton, val repeat: GlyphButton,
        val repeatLabel: TextView, val slider: SeekBar, val elapsed: TextView, val total: TextView,
        val subtitle: TextView, val captions: GlyphButton,
    )

    fun update(value: PlaybackState?) {
        state = value
        mini.visibility = if (value == null) View.GONE else View.VISIBLE
        if (value == null) {
            expanded?.dialog?.dismiss()
            return
        }
        val playGlyph = if (value.playing) PlayerGlyph.PAUSE else PlayerGlyph.PLAY
        val playDescription = if (value.playing) "暂停" else "继续播放"
        miniTitle.text = value.title
        miniSub.text = value.album ?: value.actors
        miniBack.isEnabled = value.seekable
        miniForward.isEnabled = value.seekable
        miniPlay.isEnabled = value.canPlay
        miniPlay.symbol = playGlyph
        miniPlay.contentDescription = playDescription
        setCover(miniCover, value.cover, 8)

        expanded?.let { full ->
            full.title.text = value.title
            full.album.text = value.album.orEmpty()
            full.album.visibility = if (value.album == null) View.GONE else View.VISIBLE
            full.actors.text = value.actors
            full.play.symbol = playGlyph
            full.play.contentDescription = playDescription
            full.play.isEnabled = value.canPlay
            full.back.isEnabled = value.seekable
            full.forward.isEnabled = value.seekable
            full.previous.isEnabled = value.hasPrevious
            full.next.isEnabled = value.hasNext
            full.repeat.symbol = if (value.repeat == Player.REPEAT_MODE_ONE) PlayerGlyph.REPEAT_ONE else PlayerGlyph.REPEAT
            full.repeat.tint = if (value.repeat == Player.REPEAT_MODE_OFF) muted else green
            val label = when (value.repeat) {
                Player.REPEAT_MODE_ONE -> "单曲循环"
                Player.REPEAT_MODE_ALL -> "作品循环"
                else -> "列表播放"
            }
            full.repeatLabel.text = label
            full.repeat.contentDescription = "$label，点按切换循环模式"
            full.slider.isEnabled = value.seekable
            if (!preview) {
                full.slider.progress = if (value.duration > 0) (value.position * 1000 / value.duration).toInt() else 0
                full.elapsed.text = clock(value.position)
            }
            full.total.text = clock(value.duration)
            setCover(full.cover, value.cover, 1)
            val captionState = when {
                value.cues.isEmpty() -> 0
                captionsEnabled -> 2
                else -> 1
            }
            if (full.captions.tag != captionState) {
                full.captions.tag = captionState
                full.captions.isEnabled = captionState != 0
                full.captions.isSelected = captionState == 2
                full.captions.tint = if (captionState == 2) Color.WHITE else muted
                full.captions.background = when (captionState) {
                    2 -> appearance.ripple(green, dp(12).toFloat())
                    1 -> appearance.ripple(appearance.paper, dp(12).toFloat())
                    else -> null
                }
                full.captions.contentDescription = when (captionState) {
                    2 -> "字幕已开启，点击关闭"
                    1 -> "字幕已关闭，点击开启"
                    else -> "没有匹配的 VTT 字幕"
                }
                full.captions.invalidate()
            }
            val caption = if (captionsEnabled) cueAt(value.cues, value.position).orEmpty() else ""
            full.subtitle.visibility = if (caption.isEmpty()) View.GONE else View.VISIBLE
            if (full.subtitle.text != caption) full.subtitle.text = caption
        }
    }

    fun dismiss() { expanded?.dialog?.dismiss() }

    private fun showExpanded() {
        val current = state ?: return
        if (expanded != null) return
        val dialog = Dialog(context, android.R.style.Theme_Material_Light_NoActionBar)
        val root = column().apply { background = appearance.backdrop() }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left + dp(20), bars.top + dp(8), bars.right + dp(20), bars.bottom + dp(14))
            insets
        }
        val captions = icon(PlayerGlyph.CAPTIONS, "字幕", ink) {
            captionsEnabled = !captionsEnabled
            settings.edit().putBoolean("captions-visible", captionsEnabled).apply()
            update(state)
        }
        root.addView(row().apply {
            addView(icon(PlayerGlyph.CLOSE, "收起播放器", ink) { dialog.dismiss() }, size(48, 48))
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(captions, size(48, 48))
            addView(icon(PlayerGlyph.SLEEP, "定时关闭", ink, openSleepTimer), size(48, 48))
        })
        val content = column()
        root.addView(ScrollView(context).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val artwork = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val subtitle = text("", 16, Color.WHITE).apply {
            background = rounded(0xDB172720.toInt(), 12)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        val coverFrame = frameForCover(artwork, 18, true).apply {
            addView(subtitle, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                setMargins(dp(10), 0, dp(10), dp(10))
            })
        }
        content.addView(coverFrame, space(4))
        val album = text("", 13, muted)
        val title = text("", 25, ink, true)
        val actors = text("", 15, muted)
        content.addView(album, space(18))
        content.addView(title, space(4))
        content.addView(actors, space(4))
        val slider = SeekBar(context).apply {
            max = 1000
            contentDescription = "播放进度"
            progressTintList = ColorStateList.valueOf(green)
            thumbTintList = ColorStateList.valueOf(green)
        }
        content.addView(slider, space(10))
        val elapsed = text("0:00", 12, muted)
        val total = text("0:00", 12, muted)
        content.addView(row().apply {
            addView(elapsed, LinearLayout.LayoutParams(0, -2, 1f))
            addView(total)
        })
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { preview = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                state?.takeIf { it.seekable }?.let { seek(it.duration * bar.progress / bar.max) }
                preview = false
            }
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val now = state ?: return
                if (!now.seekable) return
                val position = now.duration * progress / bar.max
                if (preview) elapsed.text = clock(position) else seek(position)
            }
        })
        val play = icon(PlayerGlyph.PLAY, "播放", yellow, toggle).apply {
            background = rounded(green, 32)
        }
        val back = icon(PlayerGlyph.BACK_TEN, "倒退 10 秒", ink) { jump(-10_000) }
        val forward = icon(PlayerGlyph.FORWARD_TEN, "快进 10 秒", ink) { jump(10_000) }
        val previous = icon(PlayerGlyph.PREVIOUS, "上一条音轨", ink) { move(-1) }
        val next = icon(PlayerGlyph.NEXT, "下一条音轨", ink) { move(1) }
        content.addView(row().apply {
            gravity = Gravity.CENTER
            for (control in listOf(previous, back, play, forward, next)) {
                val height = if (control === play) 64 else 48
                if (control === play) addView(control, size(64, height))
                else addView(control, LinearLayout.LayoutParams(0, dp(height), 1f))
            }
        }, space(14))
        val repeat = icon(PlayerGlyph.REPEAT, "切换循环模式", green, cycleRepeat)
        val repeatLabel = text("", 13, muted).apply { gravity = Gravity.CENTER }
        content.addView(column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(repeat, size(48, 48))
            addView(repeatLabel)
            setOnClickListener { cycleRepeat() }
        }, space(8))
        expanded = Expanded(dialog, title, album, actors, artwork, play, back, forward, previous, next,
            repeat, repeatLabel, slider, elapsed, total, subtitle, captions)
        dialog.setContentView(root)
        dialog.setOnDismissListener { expanded = null; preview = false }
        dialog.show()
        dialog.window?.let {
            it.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            WindowCompat.setDecorFitsSystemWindows(it, false)
            WindowCompat.getInsetsController(it, root).isAppearanceLightStatusBars = true
            WindowCompat.getInsetsController(it, root).isAppearanceLightNavigationBars = true
            ViewCompat.requestApplyInsets(root)
        }
        update(current)
    }

    private fun frameForCover(image: ImageView, corner: Int, square: Boolean = false): FrameLayout {
        val frame = if (square) object : FrameLayout(context) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val edge = View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.getSize(widthSpec), View.MeasureSpec.EXACTLY)
                super.onMeasure(edge, edge)
            }
        } else FrameLayout(context)
        return frame.apply {
            background = rounded(green, corner)
            clipToOutline = true
            val placeholder = text("♫", if (square) 64 else 22, yellow).apply { gravity = Gravity.CENTER }
            addView(placeholder, FrameLayout.LayoutParams(-1, -1))
            addView(image, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun setCover(view: ImageView, file: File?, sample: Int) {
        if (view.tag == file?.path) return
        view.tag = file?.path
        view.setImageBitmap(file?.let { appearance.cover(it, sample) })
    }

    private fun icon(glyph: PlayerGlyph, description: String, tint: Int, action: () -> Unit) =
        GlyphButton(context, glyph, description, tint).apply { setOnClickListener { action() } }
    private fun text(label: String, size: Int, tint: Int, bold: Boolean = false) = TextView(context).apply {
        text = label
        textSize = size.toFloat()
        setTextColor(tint)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun TextView.oneLine() { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private fun rounded(color: Int, radius: Int) = appearance.surface(color, dp(radius).toFloat())
    private fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    private fun size(width: Int, height: Int) = LinearLayout.LayoutParams(dp(width), dp(height))
    private fun space(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun clock(milliseconds: Long): String {
        val seconds = milliseconds / 1000
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }
}
