package local.audiojournal

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate

internal class WorkEditor(
    private val context: Context,
    private val appearance: AudioAppearance,
    private val store: AudioStore,
    val album: Album?,
    val trackIds: List<String>,
    initial: WorkInfo,
    restored: Bundle?,
    canSyncActors: Boolean,
    private val pickCover: () -> Unit,
    private val save: (WorkInfo, Uri?, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    private fun dp(n: Int) = (n * context.resources.displayMetrics.density + 0.5f).toInt()
    private fun field(hintText: String, value: String) = EditText(context).apply {
        hint = hintText
        isSingleLine = true
        textSize = 16f
        setText(value)
    }
    private fun text(value: String, size: Int, color: Int) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
    }

    private val name = field("作品名", restored?.getString("name") ?: initial.title)
    private val actors = field("多位声优用分号隔开", restored?.getString("actors") ?: initial.actors)
    private val circle = field("社团", restored?.getString("circle") ?: initial.circle)
    private val platform = field("购买平台", restored?.getString("platform") ?: initial.platform)
    private var date = (restored?.getString("date") ?: initial.purchaseDate).let {
        runCatching { LocalDate.parse(it) }.getOrNull()
    }
    private var coverUri = restored?.getString("cover")?.let(Uri::parse)
    private val artwork = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val coverText = text("", 14, appearance.strong).apply { gravity = Gravity.CENTER }
    private val coverTile = FrameLayout(context).apply {
        background = appearance.surface(appearance.pale, dp(20).toFloat())
        clipToOutline = true
        isFocusable = true
        addView(coverText, FrameLayout.LayoutParams(-1, -1))
        addView(artwork, FrameLayout.LayoutParams(-1, -1))
        setOnClickListener { pickCover() }
    }
    private val sync = CheckBox(context).apply {
        text = "将声优名同步到作品内所有音轨"
        setTextColor(appearance.ink)
        isChecked = restored?.getBoolean("sync") == true
    }
    private val dateButton = text("", 16, appearance.ink).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(46)
        setPadding(dp(12), 0, dp(12), 0)
        background = appearance.ripple(appearance.pale, dp(15).toFloat())
        isFocusable = true
        setOnClickListener { chooseDate() }
    }
    private val dialog: AlertDialog

    init {
        updateCover()
        updateDate()
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(10))
            addView(coverTile, LinearLayout.LayoutParams(dp(120), dp(120)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            })
            fun title(value: String) {
                addView(text(value, 13, appearance.muted), LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(10)
                })
            }
            title("作品名")
            addView(name)
            title("声优")
            addView(actors)
            if (canSyncActors) addView(sync)
            title("社团")
            addView(circle)
            title("购买日")
            addView(dateButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
            title("购买平台")
            addView(platform)
            isFocusableInTouchMode = true
        }
        dialog = AlertDialog.Builder(context)
            .setTitle(if (album == null) "新建作品" else "编辑作品信息")
            .setView(ScrollView(context).apply { addView(form) })
            .setNegativeButton("取消", null).setPositiveButton("保存", null).create()
        dialog.setOnDismissListener { onDismiss() }
        dialog.show()
        form.requestFocus()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title = name.text.toString().trim()
            if (title.isEmpty()) {
                name.error = "请输入作品名"
            } else {
                save(WorkInfo(title, actors.text.toString(), circle.text.toString(),
                    date?.toString().orEmpty(), platform.text.toString()), coverUri, sync.isChecked)
            }
        }
    }

    fun bundle() = Bundle().apply {
        putString("id", album?.id)
        putStringArrayList("tracks", ArrayList(trackIds))
        putString("name", name.text.toString())
        putString("actors", actors.text.toString())
        putString("circle", circle.text.toString())
        putString("platform", platform.text.toString())
        putString("date", date?.toString().orEmpty())
        putString("cover", coverUri?.toString())
        putBoolean("sync", sync.isChecked)
    }

    fun setCover(uri: Uri) {
        coverUri = uri
        updateCover()
    }

    fun saving(value: Boolean) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = !value
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = !value
        dialog.setCancelable(!value)
        dialog.setCanceledOnTouchOutside(!value)
        coverTile.isEnabled = !value
    }

    fun dismiss() = dialog.dismiss()

    private fun updateCover() {
        val uri = coverUri
        val preview = if (uri != null) {
            if (appearance.blurCovers) null else runCatching { store.decodeCover(uri) }.getOrNull()
        } else album?.cover?.let { appearance.cover(store.coverFile(it), 4) }
        artwork.setImageBitmap(preview)
        val hasCover = uri != null || album?.cover != null
        coverText.text = if (uri != null && appearance.blurCovers) "已选择封面" else "＋\n添加封面"
        coverTile.contentDescription = if (hasCover) "更换封面" else "添加封面"
    }

    private fun updateDate() {
        dateButton.text = date?.toString() ?: "选择日期"
        dateButton.contentDescription = "购买日 ${dateButton.text}"
    }

    private fun chooseDate() {
        val initial = date ?: LocalDate.now()
        val picker = DatePickerDialog(context, { _, year, month, day ->
            date = LocalDate.of(year, month + 1, day)
            updateDate()
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
        picker.setButton(AlertDialog.BUTTON_NEUTRAL, "清除日期") { _, _ ->
            date = null
            updateDate()
        }
        picker.show()
    }
}
