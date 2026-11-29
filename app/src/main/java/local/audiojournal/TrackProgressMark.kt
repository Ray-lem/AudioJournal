package local.audiojournal

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

internal class TrackProgressMark(context: Context, private val appearance: AudioAppearance) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val neutral = mix(appearance.pale, appearance.accent, 0.24f)
    private var fraction = 0f
    private var complete = false

    fun update(progress: Int, completed: Boolean) {
        val next = progress.coerceIn(0, 1000) / 1000f
        if (fraction == next && complete == completed) return
        fraction = next
        complete = completed
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = 3.4f * density
        val start = radius + density
        val end = width.toFloat() - start
        if (end <= start) return
        val y = height / 2f
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 2.2f * density
        paint.color = neutral
        canvas.drawLine(start + radius, y, end - radius, y, paint)
        if (fraction > 0f || complete) {
            paint.color = appearance.strong
            val tip = if (complete) end else start + (end - start) * fraction
            canvas.drawLine(start, y, tip, y, paint)
        }

        paint.style = Paint.Style.FILL
        paint.color = if (fraction > 0f || complete) appearance.strong else neutral
        canvas.drawCircle(start, y, 2.1f * density, paint)
        if (complete) {
            paint.color = appearance.strong
            canvas.drawCircle(end, y, radius, paint)
            paint.color = Color.WHITE
            paint.strokeWidth = 1.05f * density
            canvas.drawLine(end - radius * 0.48f, y, end - radius * 0.10f, y + radius * 0.37f, paint)
            canvas.drawLine(end - radius * 0.10f, y + radius * 0.37f, end + radius * 0.50f, y - radius * 0.42f, paint)
        } else {
            paint.color = Color.WHITE
            canvas.drawCircle(end, y, radius, paint)
            paint.color = neutral
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.3f * density
            canvas.drawCircle(end, y, radius, paint)
        }
    }
}
