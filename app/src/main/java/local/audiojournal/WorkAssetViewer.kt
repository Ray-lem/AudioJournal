package local.audiojournal

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

internal fun openWorkAsset(context: Context, appearance: AudioAppearance, store: AudioStore, asset: WorkAsset) {
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    if (asset.kind == AssetKind.CAPTION) {
        val script = runCatching { store.readScript(asset) }.getOrDefault("无法打开这个文本文件。")
        val content = TextView(context).apply {
            text = script
            textSize = 15f
            setTextIsSelectable(true)
            setPadding(dp(18), dp(6), dp(18), dp(16))
        }
        AlertDialog.Builder(context).setTitle(asset.title)
            .setView(ScrollView(context).apply { addView(content) })
            .setPositiveButton("关闭", null).show()
        return
    }

    val dialog = Dialog(context, android.R.style.Theme_Material_Light_NoActionBar)
    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = appearance.backdrop()
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        view.setPadding(bars.left + dp(10), bars.top + dp(8), bars.right + dp(10), bars.bottom + dp(8))
        insets
    }
    val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    header.addView(TextView(context).apply {
        text = asset.title
        setTextColor(appearance.ink)
        textSize = 16f
        maxLines = 2
        setPadding(dp(8), 0, dp(6), 0)
    }, LinearLayout.LayoutParams(0, -2, 1f))
    header.addView(Button(context).apply {
        text = "关闭"
        background = appearance.ripple(appearance.pale, dp(20).toFloat())
        setOnClickListener { dialog.dismiss() }
    })
    root.addView(header)
    val viewer = ZoomArtwork(context)
    root.addView(viewer, LinearLayout.LayoutParams(-1, 0, 1f))
    val status = TextView(context).apply {
        gravity = Gravity.CENTER
        text = "正在打开…"
        setTextColor(appearance.muted)
        setPadding(0, dp(5), 0, dp(5))
    }
    val previous = Button(context).apply { text = "‹"; contentDescription = "上一页" }
    val next = Button(context).apply { text = "›"; contentDescription = "下一页" }
    val isPdf = asset.kind == AssetKind.PDF
    if (isPdf) {
        root.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(previous, LinearLayout.LayoutParams(dp(54), dp(44)))
            addView(status, LinearLayout.LayoutParams(0, -2, 1f))
            addView(next, LinearLayout.LayoutParams(dp(54), dp(44)))
        })
    } else {
        root.addView(status)
    }

    val ui = Handler(Looper.getMainLooper())
    var index = 0
    fun showPage(page: Int) {
        previous.isEnabled = false
        next.isEnabled = false
        status.text = "正在打开…"
        Thread {
            val outcome = runCatching {
                if (isPdf) renderPdf(store.assetFile(asset), page)
                else store.decodeCover(Uri.fromFile(store.assetFile(asset))) to 1
            }
            ui.post {
                if (!dialog.isShowing) {
                    outcome.getOrNull()?.first?.recycle()
                } else {
                    outcome.onSuccess { (bitmap, total) ->
                        viewer.load(bitmap)
                        index = page
                        status.text = if (isPdf) "${page + 1} / $total" else ""
                        previous.isEnabled = page > 0
                        next.isEnabled = page + 1 < total
                    }.onFailure { status.text = "无法打开这个文件。" }
                }
            }
        }.start()
    }
    previous.setOnClickListener { showPage(index - 1) }
    next.setOnClickListener { showPage(index + 1) }
    dialog.setContentView(root)
    dialog.setOnDismissListener { viewer.load(null) }
    dialog.show()
    dialog.window?.let { window ->
        window.setLayout(-1, -1)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, root).isAppearanceLightStatusBars = true
        WindowCompat.getInsetsController(window, root).isAppearanceLightNavigationBars = true
        ViewCompat.requestApplyInsets(root)
    }
    showPage(0)
}

private fun renderPdf(file: File, index: Int): Pair<Bitmap, Int> {
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = try {
        PdfRenderer(descriptor)
    } catch (error: Exception) {
        descriptor.close()
        throw error
    }
    return renderer.use {
        it.openPage(index).use { page ->
            val ratio = 1560f / maxOf(page.width, page.height)
            val bitmap = Bitmap.createBitmap((page.width * ratio).roundToInt().coerceAtLeast(1),
                (page.height * ratio).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            try {
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } catch (error: Exception) {
                bitmap.recycle()
                throw error
            }
            bitmap to it.pageCount
        }
    }
}

private class ZoomArtwork(context: Context) : ImageView(context) {
    private var image: Bitmap? = null
    private var zoom = 1f
    private var x = 0f
    private var y = 0f
    private var lastX = 0f
    private var lastY = 0f
    private val gestures = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val updated = (zoom * detector.scaleFactor).coerceIn(1f, 5f)
            val factor = updated / zoom
            x = (x + width / 2f - detector.focusX) * factor + detector.focusX - width / 2f
            y = (y + height / 2f - detector.focusY) * factor + detector.focusY - height / 2f
            zoom = updated
            updateMatrix()
            return true
        }
    })

    init { scaleType = ScaleType.MATRIX }

    fun load(bitmap: Bitmap?) {
        image = bitmap
        setImageBitmap(bitmap)
        zoom = 1f
        x = 0f
        y = 0f
        updateMatrix()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateMatrix()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE && !gestures.isInProgress && event.pointerCount == 1) {
            x += event.x - lastX
            y += event.y - lastY
            updateMatrix()
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) return true
        lastX = event.x
        lastY = event.y
        return true
    }

    private fun updateMatrix() {
        val item = image ?: return
        if (width <= 0 || height <= 0) return
        val scale = min(width.toFloat() / item.width, height.toFloat() / item.height) * zoom
        val renderedWidth = item.width * scale
        val renderedHeight = item.height * scale
        val maxX = ((renderedWidth - width) / 2).coerceAtLeast(0f)
        val maxY = ((renderedHeight - height) / 2).coerceAtLeast(0f)
        x = x.coerceIn(-maxX, maxX)
        y = y.coerceIn(-maxY, maxY)
        imageMatrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((width - renderedWidth) / 2 + x, (height - renderedHeight) / 2 + y)
        }
    }
}
