package local.audiojournal

import android.app.AlertDialog
import android.app.Dialog
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {
    private lateinit var appearance: AudioAppearance
    private val paper get() = appearance.paper
    private val ink get() = appearance.ink
    private val muted get() = appearance.muted
    private val green get() = appearance.strong
    private val pale get() = appearance.pale
    private val yellow get() = appearance.highlight

    private lateinit var store: AudioStore
    private lateinit var content: LinearLayout
    private lateinit var playerPanel: PlaybackPanel
    private lateinit var librarySections: LinearLayout
    private lateinit var albumSection: Button
    private lateinit var unfiledSection: Button
    private lateinit var statsSection: Button
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectionCount: TextView
    private lateinit var moveSelection: Button
    private lateinit var deleteSelection: Button
    private var controller: MediaController? = null
    private var tracks = emptyList<Track>()
    private var albums = emptyList<Album>()
    private var unfiled = emptyList<Track>()
    private var showUnfiled = false
    private var showHidden = false
    private var hiddenAlbumIds = emptySet<String>()
    private var loadedLibraryRevision = -1L
    private var loadedProgressRevision = -1L
    private val progressBars = mutableMapOf<String, Pair<TrackProgressMark, TextView>>()
    private var progressTracks = emptyMap<String, Track>()
    private var selectingTracks = false
    private val selectedTrackIds = linkedSetOf<String>()
    private var openedAlbumId: String? = null
    private var openedFolderPath = ""
    private var recentBox: LinearLayout? = null
    private var recentRevision = -1L
    private var recentShown: String? = null
    private var scriptRequest: Pair<String, Long>? = null
    private var currentCues = emptyList<Cue>()
    private var workEditor: WorkEditor? = null
    private var savingWork = false
    private var audioTargetId: String? = null
    private var pendingWorkName: String? = null
    private val backToHome = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (tab == 0 && selectingTracks) endSelection()
            else if (tab == 0 && openedFolderPath.isNotEmpty()) openWorkFolder(parentFolder(openedFolderPath))
            else if (tab == 0 && openedAlbumId != null) openAlbum(null)
            else showHome()
        }
    }
    private var tab = 0
    private var creditCircles = false
    private var creditQuery = ""
    private var expandedCredit: String? = null
    private var month = YearMonth.now()
    private var selectedDay = LocalDate.now().dayOfMonth
    private var calendarValues = LongArray(0)
    private var calendarMonth: YearMonth? = null
    private var exportMonth: YearMonth? = null
    private var expandedActor: String? = null
    private var lastStats: List<TrackTime>? = null
    private var importing = false
    private val handler = Handler(Looper.getMainLooper())

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = audioTargetId
        audioTargetId = null
        if (uris.isNotEmpty()) importAudio(uris, target)
    }
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) importAudio(emptyList(), tree = tree)
    }
    private val coverPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) workEditor?.setCover(uri)
    }
    private val csvPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val selectedMonth = exportMonth
        exportMonth = null
        if (uri != null && selectedMonth != null) exportCsv(uri, selectedMonth)
    }
    private val workFilesPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = audioTargetId
        val name = pendingWorkName
        audioTargetId = null
        pendingWorkName = null
        if (uris.isNotEmpty()) importAudio(uris, target, batchTitle = name ?: "导入的作品")
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (playerPanel.needsCaptionTicks) {
                updatePlayer()
                handler.postDelayed(this, 200)
                return
            }
            syncLibrary()
            updatePlayer()
            if (tab == 0) refreshRecent()
            if (tab == 0) refreshTrackProgress()
            if (tab == 1) refreshStats()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appearance = AudioAppearance.load(this)
        creditCircles = savedInstanceState?.getBoolean("creditCircles") == true
        creditQuery = savedInstanceState?.getString("creditQuery").orEmpty()
        expandedCredit = savedInstanceState?.getString("expandedCredit")
        store = AudioStore(applicationContext)
        openedAlbumId = savedInstanceState?.getString("album")
        showHidden = savedInstanceState?.getBoolean("hiddenLibrary") == true
        openedFolderPath = savedInstanceState?.getString("folder").orEmpty()
        audioTargetId = savedInstanceState?.getString("audioTarget")
        pendingWorkName = savedInstanceState?.getString("pendingWorkName")
        month = savedInstanceState?.getString("month")?.let(YearMonth::parse) ?: YearMonth.now()
        selectedDay = savedInstanceState?.getInt("selectedDay") ?: selectedDay
        exportMonth = savedInstanceState?.getString("exportMonth")?.let(YearMonth::parse)
        selectingTracks = savedInstanceState?.getBoolean("selecting") == true
        savedInstanceState?.getStringArrayList("selectedIds")?.let(selectedTrackIds::addAll)
        reloadLibrary()
        showUnfiled = savedInstanceState?.getBoolean("unfiled") ?: (albums.isEmpty() && unfiled.isNotEmpty())
        onBackPressedDispatcher.addCallback(this, backToHome)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        val root = column().apply { background = appearance.backdrop() }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left + dp(18), bars.top + dp(14),
                bars.right + dp(18), bars.bottom + dp(12))
            insets
        }
        root.addView(row().apply {
            addView(GlyphButton(this@MainActivity, PlayerGlyph.HOME, "返回音频库首页", ink).apply {
                iconDp = 22
                setOnClickListener { showHome() }
            }, LinearLayout.LayoutParams(dp(42), dp(44)))
            addView(GlyphButton(this@MainActivity, PlayerGlyph.SETTINGS, "设置", ink).apply {
                iconDp = 22
                setOnClickListener { showDrawer() }
            }, LinearLayout.LayoutParams(dp(42), dp(44)))
            addView(label("音轨日记", 27, ink, true).apply { setPadding(dp(8), 0, 0, 0) }, weight())
        })
        albumSection = sectionButton("作品") { selectLibrarySection(unfiled = false) }
        unfiledSection = sectionButton("未分类音轨") { selectLibrarySection(unfiled = true) }
        statsSection = sectionButton("收听统计") { openStats() }
        librarySections = row().apply {
            addView(albumSection, weight().apply { marginEnd = dp(6) })
            addView(unfiledSection, weight())
            addView(statsSection, weight().apply { marginStart = dp(6) })
        }
        root.addView(librarySections, spaced(4))
        selectionCount = label("", 14, ink, true)
        moveSelection = button("移动到", primary = true) {
            val selected = tracks.filter { it.id in selectedTrackIds }
            if (selected.isNotEmpty()) chooseAlbum(selected)
        }
        deleteSelection = button("删除") {
            confirmDeleteTracks(tracks.filter { it.id in selectedTrackIds })
        }
        selectionBar = row().apply {
            addView(selectionCount, weight())
            addView(moveSelection)
            addView(deleteSelection, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(5) })
            addView(button("取消") { endSelection() })
        }
        root.addView(selectionBar)

        content = column()
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        playerPanel = PlaybackPanel(this, appearance, ::togglePlayback, ::seekPlayback, ::jumpPlayback,
            ::skipTrack, ::cycleRepeat, ::showSleepTimer)
        root.addView(playerPanel.mini, spaced(6))
        setContentView(root)
        showTab(savedInstanceState?.getInt("tab") ?: 0)
        savedInstanceState?.getBundle("workEditor")?.let { draft ->
            val id = draft.getString("id")
            val album = albums.firstOrNull { it.id == id }
            if (id == null || album != null) {
                editWork(album, draft.getStringArrayList("tracks").orEmpty(), draft)
            }
        }
        if (tracks.any { it.duration == 0L }) {
            val context = applicationContext
            Thread { runCatching { AudioStore(context).use { it.resolveTrackDurations() } } }.start()
        }

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val connection = MediaController.Builder(this, token).buildAsync()
        playerConnection = { MediaController.releaseFuture(connection) }
        connection.addListener({
            if (!isDestroyed) {
                runCatching { connection.get() }.onSuccess { player ->
                    controller = player
                    player.addListener(object : Player.Listener {
                        override fun onEvents(player: Player, events: Player.Events) {
                            updatePlayer()
                            if (tab == 0) refreshTrackProgress()
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            val retrying = PlaybackService.wavRetryTrack
                            if (retrying == null || retrying != player.currentMediaItem?.mediaId) {
                                val id = player.currentMediaItem?.mediaId
                                val wav = tracks.firstOrNull { it.id == id && it.originalName.endsWith(".wav", true) }
                                val fileType = wav?.let { waveContainer(store.file(it)) ?: "未识别文件头" }
                                val format = fileType?.let { "WAV（$it）" }.orEmpty()
                                toast("${format}播放失败：${error.errorCodeName}")
                            }
                        }
                    })
                    updatePlayer()
                }.onFailure { toast("无法连接播放器，请重新打开 App。") }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private var playerConnection: (() -> Unit)? = null

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("album", openedAlbumId)
        outState.putBoolean("hiddenLibrary", showHidden)
        outState.putString("folder", openedFolderPath)
        if (!savingWork) workEditor?.let { outState.putBundle("workEditor", it.bundle()) }
        outState.putString("audioTarget", audioTargetId)
        outState.putString("pendingWorkName", pendingWorkName)
        outState.putString("month", month.toString())
        outState.putInt("selectedDay", selectedDay)
        outState.putString("exportMonth", exportMonth?.toString())
        outState.putBoolean("unfiled", showUnfiled)
        outState.putBoolean("selecting", selectingTracks)
        outState.putStringArrayList("selectedIds", ArrayList(selectedTrackIds))
        outState.putInt("tab", tab)
        outState.putBoolean("creditCircles", creditCircles)
        outState.putString("creditQuery", creditQuery)
        outState.putString("expandedCredit", expandedCredit)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        syncLibrary()
        handler.post(ticker)
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onDestroy() {
        workEditor?.dismiss()
        playerPanel.dismiss()
        playerConnection?.invoke()
        store.close()
        super.onDestroy()
    }

    private fun showTab(index: Int) {
        tab = index
        if (index == 0) {
            showLibrary()
        } else {
            recentBox = null
            librarySections.visibility = if (index == 1) View.VISIBLE else View.GONE
            if (index == 1) updateSections()
            progressBars.clear()
            updateSelectionBar()
            if (index == 2) showCreditDirectory() else refreshStats(force = true)
            (content.parent as? ScrollView)?.scrollTo(0, 0)
        }
    }

    private fun reloadLibrary() {
        val revision = AudioStore.libraryRevision
        tracks = store.tracks()
        albums = store.albums()
        hiddenAlbumIds = albums.filter { it.hidden }.mapTo(HashSet()) { it.id }
        unfiled = orderedTracks(unfiledTracks(tracks, albums).filterNot { it.hidden }, newestFirst = true)
        selectedTrackIds.retainAll(tracks.mapTo(HashSet()) { it.id })
        loadedLibraryRevision = revision
    }

    private fun syncLibrary() {
        if (loadedLibraryRevision == AudioStore.libraryRevision) return
        reloadLibrary()
        when (tab) {
            0 -> showLibrary()
            2 -> showCreditDirectory()
            else -> refreshStats(force = true)
        }
    }

    private fun selectLibrarySection(unfiled: Boolean) {
        endSelection(render = false)
        showUnfiled = unfiled
        openAlbum(null)
    }

    private fun showHome() {
        showHidden = false
        selectLibrarySection(unfiled = false)
    }

    private fun openStats() {
        showHidden = false
        endSelection(render = false)
        showTab(1)
    }

    private fun openAlbum(id: String?) {
        if (tab == 2) WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
        if (loadedLibraryRevision != AudioStore.libraryRevision) reloadLibrary()
        openedAlbumId = id
        openedFolderPath = ""
        if (id != null) showUnfiled = false
        showTab(0)
        (content.parent as? ScrollView)?.scrollTo(0, 0)
    }

    private fun openWorkFolder(path: String) {
        openedFolderPath = path
        showLibrary()
        (content.parent as? ScrollView)?.scrollTo(0, 0)
    }

    private fun showDrawer() {
        val album = if (tab == 0) albums.firstOrNull { it.id == openedAlbumId } else null
        val drawer = Dialog(this)
        drawer.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val menu = column().apply {
            background = appearance.backdrop()
            setPadding(dp(16), dp(20), dp(16), dp(16))
            addView(label("设置", 24, ink, true), spaced(6))
            val tiles = listOf(
                SettingsTile("＋", "导入", enabled = !importing) { showImportOptions(album?.id) },
                SettingsTile("▤", "新建作品") { editWork() },
                SettingsTile("▥", "收听统计") { openStats() },
                SettingsTile("◌", "查看隐藏作品") {
                    showHidden = true
                    selectLibrarySection(unfiled = false)
                },
                SettingsTile("⌕", "声优 / 社团检索") { showHidden = false; showTab(2) },
                SettingsTile("◐", "界面颜色") { showThemeColors() },
                SettingsTile("◷", "定时关闭") { showSleepTimer() },
                SettingsTile("◉", "模糊作品封面", if (appearance.blurCovers) "已开启" else "已关闭") {
                    applyAppearance(AudioAppearance(appearance.accent, !appearance.blurCovers))
                },
            )
            for (pair in tiles.chunked(2)) {
                addView(row().apply {
                    for ((index, tile) in pair.withIndex()) {
                        addView(settingsTile(tile, drawer), weight().apply { if (index == 0) marginEnd = dp(9) })
                    }
                    if (pair.size == 1) addView(View(this@MainActivity), weight())
                }, spaced(9))
            }
        }
        drawer.setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(menu)
        })
        drawer.setCanceledOnTouchOutside(true)
        drawer.show()
        drawer.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.START or Gravity.TOP)
            val width = minOf(dp(300), (resources.displayMetrics.widthPixels * 0.84).toInt())
            setLayout(width, ViewGroup.LayoutParams.MATCH_PARENT)
            setDimAmount(0.42f)
        }
    }

    private data class SettingsTile(
        val symbol: String, val title: String, val status: String? = null, val enabled: Boolean = true,
        val action: () -> Unit,
    )

    private fun settingsTile(tile: SettingsTile, drawer: Dialog): View {
        val square = object : FrameLayout(this) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val edge = View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.getSize(widthSpec), View.MeasureSpec.EXACTLY)
                super.onMeasure(edge, edge)
            }
        }
        return square.apply {
            background = appearance.ripple(paper, dp(20).toFloat())
            isEnabled = tile.enabled
            isFocusable = true
            alpha = if (tile.enabled) 1f else 0.48f
            contentDescription = listOfNotNull(tile.title, tile.status).joinToString("，")
            addView(column().apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(label(tile.symbol, 27, green).apply { gravity = Gravity.CENTER })
                addView(label(tile.title, 13, ink, true).apply { gravity = Gravity.CENTER }, spaced(6))
                tile.status?.let { addView(label(it, 11, muted).apply { gravity = Gravity.CENTER }, spaced(3)) }
            }, FrameLayout.LayoutParams(-1, -1))
            setOnClickListener {
                drawer.dismiss()
                tile.action()
            }
        }
    }

    private fun applyAppearance(updated: AudioAppearance) {
        if (updated.accent == appearance.accent && updated.blurCovers == appearance.blurCovers) return
        updated.save(this)
        recreate()
    }

    private fun showCreditDirectory() {
        content.removeAllViews()
        content.addView(label("声优 / 社团检索", 24, ink, true), spaced(6))
        val modes = row()
        for ((title, circle) in listOf("声优" to false, "社团" to true)) {
            modes.addView(button(title, primary = circle == creditCircles) {
                if (creditCircles != circle) {
                    creditCircles = circle
                    expandedCredit = null
                    showCreditDirectory()
                }
            }, weight().apply { if (!circle) marginEnd = dp(6) })
        }
        content.addView(modes, spaced(10))

        val search = field(if (creditCircles) "搜索社团名" else "搜索声优名", creditQuery).apply {
            background = appearance.surface(paper, dp(17).toFloat())
            setPadding(dp(13), dp(11), dp(13), dp(11))
        }
        content.addView(search, spaced(9))
        val results = column()
        content.addView(results, spaced(4))
        val entries = creditIndex(albums.filterNot { it.hidden }, tracks.filterNot { it.hidden || it.albumId in hiddenAlbumIds },
            store.stats(Long.MIN_VALUE, Long.MAX_VALUE), creditCircles)

        fun renderResults() {
            results.removeAllViews()
            val filtered = entries.filter { it.matches(creditQuery) }
            if (filtered.isEmpty()) {
                val message = if (creditQuery.isBlank()) "还没有填写${if (creditCircles) "社团" else "声优"}信息。"
                    else "没有找到匹配的结果。"
                results.addView(label(message, 14, muted), spaced(12))
            }
            filtered.forEach { entry ->
                val expanded = expandedCredit == entry.name
                val item = card()
                val header = row().apply {
                    addView(label(entry.name, 16, ink, true), weight())
                    addView(label(if (expanded) "⌄" else "›", 19, muted))
                    isFocusable = true
                    setOnClickListener {
                        expandedCredit = if (expanded) null else entry.name
                        renderResults()
                    }
                }
                item.addView(header)
                val summary = buildList {
                    add("${entry.works.size} 部作品")
                    if (entry.unfiled.isNotEmpty()) add("${entry.unfiled.size} 条未分类")
                    add("累计 ${compactDuration(entry.listeningMillis)}")
                }.joinToString(" · ")
                item.addView(label(summary, 13, muted), spaced(4))
                if (expanded) {
                    for (work in entry.works) item.addView(button(work.title) { openAlbum(work.id) }, spaced(7))
                    for (track in entry.unfiled) item.addView(button(track.title) { startTrack(track.id) }, spaced(7))
                }
                results.addView(item, spaced(8))
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                creditQuery = s?.toString().orEmpty()
                expandedCredit = null
                renderResults()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        renderResults()
    }

    private fun showThemeColors() {
        val presets = linkedMapOf(
            "森林绿（默认）" to AudioAppearance.defaultAccent,
            "雾蓝" to 0xFF4E78AE.toInt(),
            "玫瑰粉" to 0xFFBD6E88.toInt(),
            "薰衣草紫" to 0xFF8765A7.toInt(),
            "琥珀橙" to 0xFFC47B42.toInt()
        )
        val body = column().apply { setPadding(dp(20), 0, dp(20), dp(10)) }
        val dialog = AlertDialog.Builder(this).setTitle("界面颜色").setView(body)
            .setNegativeButton("取消", null).create()
        for ((name, color) in presets) {
            val swatch = View(this).apply {
                background = appearance.surface(color, dp(20).toFloat(), outline = false)
            }
            body.addView(row().apply {
                minimumHeight = dp(46)
                setPadding(dp(10), 0, dp(10), 0)
                if (color == appearance.accent) background = appearance.surface(pale, dp(16).toFloat())
                addView(swatch, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12) })
                addView(label(name, 15, ink), weight())
                isFocusable = true
                setOnClickListener {
                    dialog.dismiss()
                    applyAppearance(AudioAppearance(color, appearance.blurCovers))
                }
            }, spaced(4))
        }
        body.addView(button("自定义颜色") {
            dialog.dismiss()
            val value = "#" + (appearance.accent and 0xFFFFFF).toString(16).padStart(6, '0').uppercase()
            val input = field("#RRGGBB", value)
            val editor = column().apply {
                setPadding(dp(22), dp(8), dp(22), dp(8))
                addView(label("输入六位颜色，例如 #2E715B。", 14, muted))
                addView(input, spaced(8))
            }
            val custom = AlertDialog.Builder(this).setTitle("自定义颜色").setView(editor)
                .setNegativeButton("取消", null).setPositiveButton("应用", null).show()
            custom.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val hex = input.text.toString().trim().removePrefix("#")
                if (!hex.matches(Regex("[0-9a-fA-F]{6}"))) {
                    input.error = "请输入六位颜色值"
                } else {
                    custom.dismiss()
                    applyAppearance(AudioAppearance(Color.parseColor("#$hex"), appearance.blurCovers))
                }
            }
        }, spaced(10))
        dialog.show()
    }

    private fun showImportOptions(albumId: String?) {
        val options = arrayOf("选择文件夹，导入为作品",
            if (albumId == null) "选择音频文件" else "选择音频，导入当前作品",
            if (albumId == null) "多选文件，导入为作品" else "多选文件，添加到当前作品")
        AlertDialog.Builder(this).setTitle("导入").setItems(options) { _, option ->
            when (option) {
                0 -> folderPicker.launch(null)
                1 -> pickAudio(albumId)
                else -> pickWorkFiles(albumId)
            }
        }.setNegativeButton("取消", null).show()
    }

    private fun pickWorkFiles(albumId: String?) {
        if (albumId != null) {
            audioTargetId = albumId
            pendingWorkName = null
            workFilesPicker.launch(arrayOf("*/*"))
            return
        }
        val name = field("作品名", "")
        val body = column().apply {
            setPadding(dp(22), dp(8), dp(22), 0)
            addView(label("可同时选择音轨、字幕、PDF 和图片。", 14, muted))
            addView(name, spaced(8))
        }
        AlertDialog.Builder(this).setTitle("多选文件，导入为作品").setView(body)
            .setNegativeButton("取消", null).setPositiveButton("选择文件") { _, _ ->
                audioTargetId = null
                pendingWorkName = name.text.toString().trim().ifEmpty { "导入的作品" }
                workFilesPicker.launch(arrayOf("*/*"))
            }.show()
    }

    private fun showSleepTimer() {
        timerCommand { remaining ->
            val initial = if (remaining > 0) ((remaining + 59_999) / 60_000).toInt() else 30
            val hours = SeekBar(this).apply {
                max = 24
                progress = initial / 60
                contentDescription = "小时"
            }
            val minutes = SeekBar(this).apply {
                max = 59
                progress = initial % 60
                contentDescription = "分钟"
            }
            val selection = label("", 23, green, true)
            fun total() = hours.progress * 60 + if (hours.progress == 24) 0 else minutes.progress
            fun valueText() = if (total() == 0) "0 分钟" else buildList {
                if (hours.progress > 0) add("${hours.progress} 小时")
                if (total() % 60 > 0) add("${total() % 60} 分钟")
            }.joinToString(" ")
            val body = column().apply {
                setPadding(dp(20), dp(10), dp(20), 0)
                val status = if (remaining > 0) "剩余 ${duration(remaining)}。暂停时不计时。"
                    else "按实际播放时间倒计时，到点自动暂停。"
                addView(label(status, 14, muted), spaced(4))
                addView(selection, spaced(12))
                addView(label("小时", 14, ink), spaced(14))
                addView(hours, spaced(3))
                addView(label("分钟", 14, ink), spaced(10))
                addView(minutes, spaced(3))
            }
            val builder = AlertDialog.Builder(this).setTitle("定时关闭").setView(body)
                .setPositiveButton("开始计时", null).setNegativeButton("返回", null)
            if (remaining > 0) builder.setNeutralButton("取消定时") { _, _ ->
                timerCommand(0) { toast("已取消定时") }
            }
            val dialog = builder.show()
            val start = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            fun renderSelection() {
                selection.text = valueText()
                minutes.isEnabled = hours.progress < 24
                start.isEnabled = total() > 0
            }
            val move = object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) = renderSelection()
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            }
            hours.setOnSeekBarChangeListener(move)
            minutes.setOnSeekBarChangeListener(move)
            renderSelection()
            start.setOnClickListener {
                val amount = total()
                val time = valueText()
                dialog.dismiss()
                timerCommand(amount) { toast("再播放 $time 后自动暂停") }
            }
        }
    }

    private fun timerCommand(minutes: Int? = null, completed: (Long) -> Unit) {
        val player = controller ?: run { toast("播放器正在连接"); return }
        val args = Bundle().apply { minutes?.let { putInt(PlaybackService.TIMER_MINUTES, it) } }
        val command = player.sendCustomCommand(PlaybackService.SLEEP_TIMER, args)
        command.addListener({
            if (!isDestroyed) {
                val result = runCatching { command.get() }.getOrNull()
                if (result?.resultCode == SessionResult.RESULT_SUCCESS) {
                    completed(result.extras.getLong(PlaybackService.TIMER_REMAINING))
                } else toast("无法设置定时，请重新打开播放器。")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun showLibrary() {
        content.removeAllViews()
        recentBox = null
        progressBars.clear()
        loadedProgressRevision = -1L
        val album = albums.firstOrNull { it.id == openedAlbumId && it.hidden == showHidden }
        if (album == null) {
            openedAlbumId = null
            openedFolderPath = ""
        }
        librarySections.visibility = if (album == null) View.VISIBLE else View.GONE
        updateSelectionBar()
        if (album != null) {
            showAlbum(album)
            refreshTrackProgress()
            return
        }
        updateSections()
        if (importing) content.addView(label("正在导入音频…", 14, muted), spaced(6))
        if (showUnfiled) {
            val items = if (showHidden) orderedTracks(tracks.filter { it.hidden }, newestFirst = true) else unfiled
            if (items.isEmpty()) {
                content.addView(label(if (showHidden) "还没有单独隐藏的音轨。" else "还没有未分类音轨。", 14, muted), spaced(14))
            }
            items.forEach(::showTrack)
            refreshTrackProgress()
            return
        }
        val visible = albums.filter { it.hidden == showHidden }
        if (visible.isEmpty()) content.addView(label(if (showHidden) "还没有隐藏作品。" else "还没有作品。", 14, muted), spaced(14))
        if (!showHidden) {
            recentBox = column().also { content.addView(it) }
            recentRevision = -1L
            recentShown = null
            refreshRecent()
        }
        visible.chunked(2).forEach { pair ->
            val gridRow = row().apply { gravity = Gravity.TOP }
            pair.forEachIndexed { index, item ->
                gridRow.addView(albumTile(item), weight().apply {
                    if (index == 0) marginEnd = dp(10)
                })
            }
            if (pair.size == 1) gridRow.addView(View(this), weight())
            content.addView(gridRow, spaced(10))
        }
        if (showHidden) {
            for (work in albums.filterNot { it.hidden }) {
                val files = store.assets(work.id).filter { it.hidden }
                if (files.isNotEmpty()) content.addView(label("${work.title} · 隐藏文件", 13, muted, true), spaced(12))
                files.forEach { showWorkFile(work, it) }
            }
        }
    }

    private fun refreshRecent() {
        val box = recentBox ?: return
        val revision = AudioStore.progressRevision
        if (recentRevision == revision) return
        recentRevision = revision
        val album = store.recentAlbumId()?.let { id -> albums.firstOrNull { it.id == id } }
        if (album?.id == recentShown) return
        recentShown = album?.id
        box.removeAllViews()
        if (album == null) return
        box.addView(label("最近收听", 16, ink, true), spaced(8))
        box.addView(row().apply {
            background = appearance.ripple(paper, dp(18).toFloat())
            setPadding(dp(10), dp(8), dp(12), dp(8))
            minimumHeight = dp(55)
            val thumb = ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(pale)
                clipToOutline = true
                setImageBitmap(album.cover?.let { appearance.cover(store.coverFile(it), 8) })
            }
            addView(thumb, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(10) })
            addView(label(album.title, 15, ink, true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, weight())
            addView(label("›", 20, muted))
            isFocusable = true
            setOnClickListener { openAlbum(album.id) }
            setOnLongClickListener { albumOptions(album); true }
        }, spaced(6))
    }

    private fun styleSection(button: Button, selected: Boolean) {
        button.isSelected = selected
        button.setTextColor(if (selected) Color.WHITE else ink)
        button.background = appearance.ripple(if (selected) green else pale, dp(22).toFloat())
    }

    private fun updateSections() {
        albumSection.text = if (showHidden) "隐藏作品" else "作品"
        unfiledSection.text = if (showHidden) "隐藏音轨" else "未分类音轨"
        statsSection.visibility = if (showHidden) View.GONE else View.VISIBLE
        styleSection(albumSection, tab == 0 && !showUnfiled)
        styleSection(unfiledSection, tab == 0 && showUnfiled)
        styleSection(statsSection, tab == 1)
    }

    private fun sectionButton(title: String, action: () -> Unit) = button(title, action = action).apply {
        textSize = 12f
        minHeight = 0
        minimumHeight = dp(38)
        setPadding(dp(5), dp(3), dp(5), dp(3))
    }

    private fun beginSelection(track: Track) {
        selectingTracks = true
        selectedTrackIds.add(track.id)
        showLibrary()
    }

    private fun endSelection(render: Boolean = true) {
        selectingTracks = false
        selectedTrackIds.clear()
        if (render) showLibrary()
    }

    private fun updateSelectionBar() {
        selectionBar.visibility = if (tab == 0 && selectingTracks) View.VISIBLE else View.GONE
        selectionCount.text = "已选 ${selectedTrackIds.size} 条"
        moveSelection.isEnabled = selectedTrackIds.isNotEmpty()
        deleteSelection.isEnabled = selectedTrackIds.isNotEmpty()
        backToHome.isEnabled = tab != 0 || selectingTracks || openedAlbumId != null || showHidden
    }

    private fun albumTile(album: Album): View = column().apply {
        isFocusable = true
        setOnClickListener { openAlbum(album.id) }
        setOnLongClickListener { albumOptions(album); true }
        val cover = object : FrameLayout(this@MainActivity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val square = View.MeasureSpec.makeMeasureSpec(
                    View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.EXACTLY
                )
                super.onMeasure(square, square)
            }
        }.apply {
            background = rounded(green)
            clipToOutline = true
            val placeholder = label("♫", 42, yellow).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(placeholder, FrameLayout.LayoutParams(-1, -1))
            album.cover?.let { file ->
                val image = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(appearance.cover(store.coverFile(file), 2))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(image, FrameLayout.LayoutParams(-1, -1))
            }
        }
        addView(cover, LinearLayout.LayoutParams(-1, -2))
        addView(label(album.title, 15, ink, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, spaced(6))
        val credits = workVoiceActors(album, tracks.filter { it.albumId == album.id && (album.hidden || !it.hidden) })
        if (credits.isNotEmpty()) addView(label(credits.joinToString("；"), 12, muted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, spaced(3))
    }

    private fun showAlbum(album: Album) {
        val top = row()
        top.addView(button("〈 全部作品") { selectLibrarySection(unfiled = false) })
        content.addView(top)
        val inside = orderedTracks(tracks.filter { it.albumId == album.id && (album.hidden || !it.hidden) })
        val info = album.info
        val actors = workVoiceActors(album, inside)
        content.addView(row().apply {
            background = appearance.surface(paper, dp(18).toFloat())
            setPadding(dp(9), dp(7), dp(9), dp(7))
            addView(ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = appearance.surface(pale, dp(10).toFloat())
                clipToOutline = true
                setImageBitmap(album.cover?.let { appearance.cover(store.coverFile(it), 8) })
            }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(10) })
            addView(column().apply {
                addView(label(album.title, 17, ink, true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (actors.isNotEmpty()) addView(label(actors.joinToString("；"), 11, muted).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                val secondary = listOf(info.circle, info.platform).filter(String::isNotBlank)
                if (secondary.isNotEmpty()) addView(label(secondary.joinToString(" · "), 11, muted))
            }, weight())
        }, spaced(6))
        val details = listOf("购买日" to info.purchaseDate).filter { it.second.isNotBlank() }
        if (details.isNotEmpty()) content.addView(card().apply {
            for ((name, value) in details) addView(row().apply {
                addView(label(name, 13, muted), LinearLayout.LayoutParams(dp(72), -2))
                addView(label(value, 14, ink), weight())
            }, spaced(4))
        }, spaced(8))
        if (inside.isNotEmpty() && !selectingTracks) {
            content.addView(button("继续播放作品", primary = true) {
                val id = store.unfinishedAlbumTrack(album.id, includeHidden = album.hidden) ?: inside.first().id
                startTrack(id)
            }, spaced(6))
        }
        if (importing) content.addView(label("正在导入音频…", 14, muted), spaced(6))
        showWorkDirectory(album, inside)
    }

    private fun showWorkDirectory(album: Album, tracks: List<Track>) {
        val path = openedFolderPath
        val contents = workFolderContents(path, store.folders(album.id), tracks, store.assets(album.id).filter { album.hidden || !it.hidden })
        if (path.isNotEmpty()) {
            content.addView(button("〈 上一级  /  ${path.substringAfterLast('/')}") {
                openWorkFolder(parentFolder(path))
            }, spaced(5))
        }
        if (contents.directories.isEmpty() && contents.tracks.isEmpty() && contents.files.isEmpty()) {
            val message = if (path.isEmpty()) "这个作品还没有文件。" else "这个文件夹是空的。"
            content.addView(label(message, 13, muted), spaced(9))
        }
        for (folder in contents.directories) {
            content.addView(row().apply {
                background = appearance.ripple(paper, dp(14).toFloat())
                setPadding(dp(12), dp(9), dp(12), dp(9))
                addView(label("文件夹", 11, green, true), LinearLayout.LayoutParams(dp(48), -2))
                addView(label(folder.substringAfterLast('/'), 14, ink, true), weight())
                addView(label("›", 18, muted))
                isFocusable = true
                setOnClickListener { openWorkFolder(folder) }
                setOnLongClickListener {
                    showActions(folder.substringAfterLast('/'), listOf(MenuAction("重命名文件夹") { editFolderName(album, folder) }))
                    true
                }
            }, spaced(5))
        }
        contents.tracks.forEach(::showTrack)
        for (asset in contents.files) showWorkFile(album, asset)
    }

    private fun showWorkFile(album: Album, asset: WorkAsset) {
            val item = row().apply {
                background = appearance.ripple(paper, dp(16).toFloat())
                setPadding(dp(12), dp(10), dp(12), dp(10))
                val kind = when (asset.kind) {
                    AssetKind.IMAGE -> "图片"
                    AssetKind.PDF -> "PDF"
                    AssetKind.CAPTION -> "文本"
                }
                addView(label(kind, 12, green, true), LinearLayout.LayoutParams(dp(47), -2))
                addView(label(asset.title, 14, ink).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, weight())
                isFocusable = true
                setOnClickListener { openWorkAsset(this@MainActivity, appearance, store, asset) }
                setOnLongClickListener {
                    showActions(asset.title, buildList {
                        if (asset.kind == AssetKind.IMAGE) add(MenuAction("设为作品封面") { setImageCover(album.id, asset) })
                        add(MenuAction(if (asset.hidden) "移出隐藏" else "隐藏文件") {
                            changeVisibility(asset.hidden) { store.setAssetHidden(album.id, asset, !asset.hidden) }
                        })
                    })
                    true
                }
            }
            content.addView(item, spaced(6))
    }

    private fun editFolderName(album: Album, folder: String) {
        val name = field("文件夹名称", folder.substringAfterLast('/')).apply { setSingleLine(true); selectAll() }
        val dialog = AlertDialog.Builder(this).setTitle("重命名文件夹")
            .setView(column().apply { setPadding(dp(20), 0, dp(20), 0); addView(name) })
            .setNegativeButton("取消", null).setPositiveButton("保存", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            runCatching { store.renameFolder(album.id, folder, name.text.toString().trim()) }
                .onSuccess {
                    dialog.dismiss()
                    syncLibrary()
                    updatePlayer()
                }.onFailure {
                    name.error = if (it is IllegalArgumentException) it.message else "无法保存文件夹名称。"
                }
        }
    }

    private fun setImageCover(albumId: String, asset: WorkAsset) {
        val context = applicationContext
        Thread {
            val result = runCatching { AudioStore(context).use { it.useAssetAsCover(albumId, asset) } }
            runOnUiThread {
                if (!isDestroyed) {
                    syncLibrary()
                    updatePlayer()
                    toast(if (result.isSuccess) "已设为作品封面" else "无法保存这张封面。")
                }
            }
        }.start()
    }

    private fun showTrack(track: Track) {
        val item = card().apply { setPadding(dp(11), dp(6), dp(11), dp(5)) }
        val info = column().apply {
            addView(label(track.title, 14, ink, true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            val actors = voiceActorNames(track.artist).joinToString("；")
            if (actors.isNotBlank()) addView(label(actors, 11, muted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        if (selectingTracks) {
            val checkbox = CheckBox(this).apply {
                contentDescription = "选择 ${track.title}"
                isChecked = track.id in selectedTrackIds
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedTrackIds.add(track.id) else selectedTrackIds.remove(track.id)
                    item.background = rounded(if (checked) pale else paper)
                    updateSelectionBar()
                }
            }
            item.background = rounded(if (checkbox.isChecked) pale else paper)
            item.addView(row().apply { addView(info, weight()); addView(checkbox) })
            item.setOnClickListener { checkbox.toggle() }
        } else {
            item.addView(info)
            item.setOnClickListener { startTrack(track.id) }
            item.setOnLongClickListener { showTrackOptions(track); true }
        }
        item.isFocusable = true
        val progressBar = TrackProgressMark(this, appearance)
        val length = label(trackFileDetails(track, track.duration), 11, muted).apply {
            isSingleLine = true
            gravity = Gravity.END
        }
        progressBars[track.id] = progressBar to length
        item.addView(row().apply {
            addView(progressBar, LinearLayout.LayoutParams(0, dp(10), 2f))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(0, dp(1), 1f))
            addView(length, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }, spaced(2))
        content.addView(item, spaced(5))
    }

    private fun trackFileDetails(track: Track, duration: Long) =
        listOf(audioFileType(track.originalName), trackLength(duration)).filter { it.isNotEmpty() }.joinToString(" · ")

    private fun refreshTrackProgress() {
        if (progressBars.isEmpty()) return
        val revision = AudioStore.progressRevision
        if (loadedProgressRevision != revision) {
            progressTracks = store.tracks().associateBy { it.id }
            loadedProgressRevision = revision
        }
        val player = controller
        val active = player?.currentMediaItem?.mediaId
        for ((id, views) in progressBars) {
            val (view, length) = views
            val track = progressTracks[id] ?: continue
            val currentDuration = if (id == active) player?.duration ?: 0 else 0
            val position = if (currentDuration > 0) player?.currentPosition ?: track.position else track.position
            val duration = if (currentDuration > 0) currentDuration else track.duration
            val completed = track.completed || (id == active && player?.playbackState == Player.STATE_ENDED)
            val progress = when {
                completed -> 1000
                duration > 0 -> (1000 * position.coerceIn(0, duration) / duration).toInt()
                else -> 0
            }
            view.update(progress, completed)
            view.contentDescription = when {
                completed -> "已听完"
                progress == 0 -> "未收听"
                else -> "播放进度 ${progress / 10}%"
            }
            val formatted = trackFileDetails(track, duration)
            if (length.text.toString() != formatted) {
                length.text = formatted
            }
        }
    }

    private fun showTrackOptions(track: Track) {
        showActions(track.title, buildList {
            add(MenuAction("编辑音轨") { editTrack(track) })
            add(MenuAction("调整音轨顺序") { reorderFrom(track) })
            add(MenuAction("收听历史") { showTrackHistory(track) })
            add(MenuAction("多选音轨") { beginSelection(track) })
            add(MenuAction(if (track.hidden) "移出隐藏" else "隐藏音轨") {
                changeVisibility(track.hidden) {
                    store.setTrackHidden(track.id, !track.hidden)
                    if (!track.hidden) removeFromQueue(listOf(track.id))
                }
            })
            add(MenuAction("删除音轨", destructive = true) { confirmDeleteTracks(listOf(track)) })
        })
    }

    private fun reorderFrom(track: Track) {
        val albumId = albums.firstOrNull { it.id == track.albumId }?.id
        val included = if (albumId == null) {
            if (showHidden) orderedTracks(tracks.filter { it.hidden && it.albumId == null }) else unfiled
        } else orderedTracks(tracks.filter { it.albumId == albumId && (albumId in hiddenAlbumIds || it.hidden == track.hidden) })
        if (included.size < 2) {
            toast("至少需要两条音轨才能排序。")
            return
        }
        showTrackReorder(this, appearance, included, track.id) { ids ->
            store.reorderTracks(albumId, ids)
            if (albumId != null) updateQueueOrder(ids)
            reloadLibrary()
            showLibrary()
        }
    }

    private fun updateQueueOrder(ids: List<String>) {
        val player = controller ?: return
        if (!player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return
        val queue = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toMutableList()
        if (ids.size != queue.size || ids.toSet() != queue.toSet()) return
        ids.forEachIndexed { target, id ->
            val from = queue.indexOf(id)
            if (from != target) {
                player.moveMediaItem(from, target)
                queue.add(target, queue.removeAt(from))
            }
        }
    }

    private fun showTrackHistory(track: Track) {
        val sessions = store.trackHistory(track.id)
        val builder = AlertDialog.Builder(this).setTitle("收听历史")
            .setPositiveButton("关闭", null)
        if (sessions.isEmpty()) {
            builder.setMessage("${track.title}\n还没有收听记录。")
        } else {
            val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
            val rows = sessions.map { "${date.format(Instant.ofEpochMilli(it.start))}  ·  ${duration(it.millis)}" }
            val list = ListView(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, rows)
            }
            builder.setTitle("${track.title} · 收听历史")
                .setView(list)
        }
        builder.show()
    }

    private fun confirmDeleteTracks(selected: List<Track>) {
        if (selected.isEmpty()) return
        val description = if (selected.size == 1) "「${selected.first().title}」" else "${selected.size} 条音轨"
        AlertDialog.Builder(this).setTitle("删除${selected.size}条音轨？")
            .setMessage("$description 会从音频库移除。手机里的原文件和过去的收听统计会保留。")
            .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                store.deleteTracks(selected)
                removeFromQueue(selected.map { it.id })
                endSelection(render = false)
                reloadLibrary()
                showLibrary()
                updatePlayer()
            }.show()
    }

    private fun removeFromQueue(ids: Collection<String>) {
        val player = controller ?: return
        if (ids.isEmpty()) return
        val excluded = ids.toHashSet()
        if (player.currentMediaItem?.mediaId in excluded) player.pause()
        if (!player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return
        val indexes = (0 until player.mediaItemCount).reversed().filter { player.getMediaItemAt(it).mediaId in excluded }
        indexes.forEach(player::removeMediaItem)
    }

    private fun pickAudio(albumId: String?) {
        audioTargetId = albumId
        picker.launch(arrayOf("audio/*", "application/octet-stream"))
    }

    private fun importAudio(
        uris: List<Uri>, destination: String? = null, tree: Uri? = null, batchTitle: String? = null
    ) {
        if (importing) return
        importing = true
        if (tab == 0) showLibrary()
        val context = applicationContext
        val resolver = context.contentResolver
        val readFlag = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val releaseGrant = tree != null && runCatching {
            if (resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }) false
            else { resolver.takePersistableUriPermission(tree, readFlag); true }
        }.getOrDefault(false)
        Thread {
            var added = 0
            var moved = 0
            var skipped = 0
            var failed = 0
            var attachments = 0
            var rememberedFolders = 0
            var importedAlbum: String? = null
            var stage = if (tree != null) "扫描作品文件夹" else "读取所选文件"
            var firstFileError: Exception? = null
            val outcome = runCatching {
                AudioStore(context).use { importer ->
                    val folder = tree?.let { readAudioFolder(resolver, it) }
                        ?: batchTitle?.let { readSelectedWorkFiles(resolver, uris, it) }
                    val files = (folder?.files ?: uris.map { FolderFile("", it) }).distinctBy { it.uri }
                    if (files.isEmpty() && folder?.attachments.isNullOrEmpty() && folder?.folders.isNullOrEmpty()) {
                        if ((folder?.unreadableFolders ?: 0) > 0) throw IOException("子文件夹无法读取")
                        return@use "未找到可导入的文件"
                    }
                    stage = "建立作品"
                    val source = tree?.toString()
                    val existingAlbum = if (batchTitle != null) destination else source?.let(importer::importedAlbum)
                    val target = if (folder != null) {
                        existingAlbum ?: importer.newAlbum(folder.title, source = source)
                    } else {
                        destination
                    }
                    stage = "导入文件"
                    files.forEach { item ->
                        try {
                            val sourcePath = item.relativePath.takeIf { tree != null && it.isNotEmpty() }
                            when (importer.importAudio(item.uri, target, sourcePath)) {
                                ImportResult.ADDED -> added++
                                ImportResult.MOVED -> moved++
                                ImportResult.SKIPPED -> skipped++
                            }
                        } catch (error: Exception) {
                            if (firstFileError == null) firstFileError = error
                            failed++
                        }
                    }
                    if (folder != null && target != null) {
                        rememberedFolders = importer.rememberFolders(target, folder.folders)
                        for (asset in folder.attachments) {
                            try {
                                if (importer.importAsset(target, asset)) attachments++ else skipped++
                            } catch (error: Exception) {
                                if (firstFileError == null) firstFileError = error
                                failed++
                            }
                        }
                        if (existingAlbum == null && added + moved + attachments + rememberedFolders == 0) {
                            importer.discardEmptyImport(target, includeManual = batchTitle != null)
                        }
                        else importedAlbum = target
                    }
                    if (added + moved + attachments + rememberedFolders + skipped == 0) {
                        firstFileError?.let { throw it }
                    }
                    buildList {
                        add("已导入 ${added} 条音轨")
                        if (attachments > 0) add("${attachments} 个其他文件")
                        if (rememberedFolders > 0) add("${rememberedFolders} 个子文件夹")
                        if (moved > 0) add("${moved} 条已归入作品")
                        if (skipped > 0) add("${skipped} 条已在库中")
                        if (failed > 0) add("${failed} 条导入失败")
                        if ((folder?.unreadableFolders ?: 0) > 0) add("${folder?.unreadableFolders} 个子目录无法读取")
                    }.joinToString("，")
                }
            }
            if (releaseGrant) runCatching { resolver.releasePersistableUriPermission(tree, readFlag) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                importing = false
                reloadLibrary()
                if (tab == 0) {
                    if (importedAlbum != null) {
                        openAlbum(importedAlbum)
                    } else if (tree == null && destination == null && openedAlbumId == null && added > 0) {
                        selectLibrarySection(unfiled = true)
                    } else {
                        showLibrary()
                    }
                }
                outcome.onSuccess(::toast).onFailure { error ->
                    val cause = generateSequence(error) { it.cause }.last()
                    val reason = when (cause) {
                        is SecurityException -> "文件提供方拒绝读取。"
                        is java.io.FileNotFoundException -> "文件提供方找不到所选文件。"
                        is IOException -> "文件提供方无法读取所选内容。"
                        else -> "读取或保存时发生错误。"
                    }
                    val provider = tree?.authority ?: uris.firstOrNull()?.authority ?: "未知"
                    val dialog = AlertDialog.Builder(this).setTitle("导入失败")
                        .setMessage("$stage：$reason\n\n$provider · ${cause.javaClass.simpleName}")
                        .setNegativeButton("关闭", null)
                    if (tree != null) dialog.setPositiveButton("改用多选文件") { _, _ -> pickWorkFiles(destination) }
                    dialog.show()
                }
            }
        }.start()
    }

    private fun chooseAlbum(selected: List<Track>) {
        val destinations = albums.filter { it.hidden == showHidden }
        val options = listOf("＋ 新建作品", "移到未分类音轨") + destinations.map { it.title }
        val ids = selected.map { it.id }
        AlertDialog.Builder(this).setTitle("移动 ${selected.size} 条音轨到")
            .setItems(options.toTypedArray()) { _, index ->
                if (index == 0) {
                    editWork(trackIds = ids)
                } else {
                    val target = destinations.getOrNull(index - 2)?.id
                    store.moveTracks(ids, target)
                    reloadLibrary()
                    endSelection(render = false)
                    if (target == null) selectLibrarySection(unfiled = true) else openAlbum(target)
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun editTrack(track: Track) {
        val name = field("音轨名", track.title)
        val actors = field("声优名", voiceActorNames(track.artist).joinToString("; "))
        val body = column().apply {
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(label("音轨名", 14, muted))
            addView(name)
            addView(label("声优名（多位用分号隔开）", 14, muted), spaced(10))
            addView(actors)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("编辑音轨").setView(body)
            .setPositiveButton("保存", null).setNegativeButton("取消", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newTitle = name.text.toString().trim()
            if (newTitle.isBlank()) {
                name.error = "请输入音轨名"
                return@setOnClickListener
            }
            store.updateTrack(track.id, newTitle, actors.text.toString())
            reloadLibrary()
            showLibrary()
            updatePlayer()
            dialog.dismiss()
        }
    }

    private fun albumOptions(album: Album) {
        showActions(album.title, listOf(
            MenuAction("编辑作品信息") { editWork(album) },
            MenuAction(if (album.hidden) "移出隐藏" else "隐藏作品") {
                changeVisibility(album.hidden) {
                    store.setAlbumHidden(album.id, !album.hidden)
                    if (!album.hidden) removeFromQueue(tracks.filter { it.albumId == album.id }.map { it.id })
                }
            },
            MenuAction("删除作品", destructive = true) { confirmDeleteAlbum(album) },
        ))
    }

    private fun confirmDeleteAlbum(album: Album) {
        fun delete(removeTracks: Boolean) {
            val ids = tracks.filter { it.albumId == album.id }.map { it.id }
            if (!runCatching {
                    store.deleteAlbum(album, removeTracks)
                    if (removeTracks) removeFromQueue(ids)
                    else if (controller?.currentMediaItem?.mediaId in ids && controller?.repeatMode == Player.REPEAT_MODE_ALL) {
                        controller?.repeatMode = Player.REPEAT_MODE_OFF
                    }
                }.onFailure { toast("无法删除这个作品。") }.isSuccess) return
            reloadLibrary()
            selectLibrarySection(unfiled = !removeTracks)
            updatePlayer()
        }
        showActions("删除「${album.title}」？", listOf(
            MenuAction("仅删除作品，保留音轨", "音轨移到${if (album.hidden) "隐藏音轨" else "未分类音轨"}，保留进度。") { delete(false) },
            MenuAction("删除作品及全部音轨", "移除 App 内的作品、文件和音轨。", destructive = true) { delete(true) },
        ), "手机里的原文件会保留。")
    }

    private fun applyVisibility(change: () -> Unit): Boolean =
        runCatching(change).fold(
            onSuccess = { syncLibrary(); updatePlayer(); true },
            onFailure = { toast("无法更改隐藏状态。"); false }
        )

    private fun changeVisibility(wasHidden: Boolean, change: () -> Unit) {
        val preferences = getSharedPreferences("hidden-library", MODE_PRIVATE)
        val today = LocalDate.now().toString()
        if (wasHidden || preferences.getString("skip-warning-date", null) == today) {
            applyVisibility(change)
            return
        }
        val skip = CheckBox(this).apply { text = "今天不再提示" }
        showActions("移到隐藏内容？", listOf(MenuAction("确认隐藏") {
            if (applyVisibility(change) && skip.isChecked) {
                preferences.edit().putString("skip-warning-date", today).apply()
            }
        }), "隐藏内容及相关收听记录会从收听统计和 CSV 中排除。可在设置 → 查看隐藏作品中恢复。", skip)
    }

    private fun editWork(album: Album? = null, trackIds: List<String> = emptyList(), draft: Bundle? = null) {
        val included = if (album == null) tracks.filter { it.id in trackIds }
            else tracks.filter { it.albumId == album.id }
        val existing = album?.info ?: WorkInfo("")
        val actors = if (album?.hasWorkActors == true) existing.actors else {
            included.flatMap { voiceActorNames(it.artist) }.distinct().joinToString("; ")
        }
        workEditor = WorkEditor(this, appearance, store, album, trackIds, existing.copy(actors = actors),
            draft, included.isNotEmpty(),
            pickCover = { coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            save = { info, cover, sync -> saveWork(album, trackIds, info, cover, sync) },
            onDismiss = { workEditor = null })
    }

    private fun saveWork(album: Album?, trackIds: List<String>, info: WorkInfo, cover: Uri?, sync: Boolean) {
        if (savingWork) return
        savingWork = true
        workEditor?.saving(true)
        val context = applicationContext
        Thread {
            val result = runCatching { AudioStore(context).use { it.saveWork(album, info, trackIds, cover, sync) } }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                savingWork = false
                result.onSuccess { id ->
                    workEditor?.dismiss()
                    reloadLibrary()
                    if (album == null) {
                        if (trackIds.isNotEmpty()) endSelection(render = false)
                        openAlbum(id)
                    } else if (tab == 0) showLibrary()
                    else refreshStats(force = true)
                    updatePlayer()
                }.onFailure {
                    workEditor?.saving(false)
                    toast("无法保存作品，请检查封面或可用空间。")
                }
            }
        }.start()
    }

    private fun field(hintText: String, value: String) = EditText(this).apply {
        hint = hintText
        isSingleLine = true
        setText(value)
        setSelection(text.length)
    }

    private fun togglePlayback() {
        val player = controller ?: return
        when {
            player.currentMediaItem == null -> store.currentTrackId()?.let(::startTrack)
            player.playWhenReady && player.playbackState != Player.STATE_ENDED -> player.pause()
            player.playbackState == Player.STATE_IDLE -> { player.prepare(); player.play() }
            player.playbackState == Player.STATE_ENDED -> { player.seekTo(0); player.play() }
            else -> player.play()
        }
    }

    private fun seekPlayback(position: Long) {
        val player = controller ?: return
        if (player.isCurrentMediaItemSeekable && player.duration > 0) {
            player.seekTo(position.coerceIn(0, player.duration))
        }
    }

    private fun jumpPlayback(delta: Long) {
        val player = controller ?: return
        seekPlayback(player.currentPosition + delta)
    }

    private fun cycleRepeat() {
        val player = controller ?: return
        val track = tracks.firstOrNull { it.id == (player.currentMediaItem?.mediaId ?: store.currentTrackId()) }
        val selected = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ONE -> if (track?.albumId != null) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
            else -> Player.REPEAT_MODE_OFF
        }
        player.repeatMode = selected
        updatePlayer()
    }

    private fun queueIndex(player: MediaController, offset: Int): Int? {
        if (player.mediaItemCount < 2) return null
        val next = player.currentMediaItemIndex + offset
        if (next in 0 until player.mediaItemCount) return next
        return if (player.repeatMode == Player.REPEAT_MODE_ALL) {
            Math.floorMod(next, player.mediaItemCount)
        } else null
    }

    private fun skipTrack(offset: Int) {
        val player = controller ?: return
        val index = queueIndex(player, offset) ?: return
        val id = player.getMediaItemAt(index).mediaId
        val position = store.tracks().firstOrNull { it.id == id }?.position ?: 0L
        player.seekTo(index, position)
    }

    private fun startTrack(id: String) {
        val player = controller ?: run { toast("播放器正在连接"); return }
        val library = store.tracks()
        val track = library.firstOrNull { it.id == id } ?: return
        val privateWork = track.albumId in hiddenAlbumIds
        val queue = if (track.albumId == null || (track.hidden && !privateWork)) listOf(track)
            else orderedTracks(library.filter { it.albumId == track.albumId && (privateWork || !it.hidden) })
        val index = queue.indexOfFirst { it.id == id }
        val matchingQueue = player.mediaItemCount == queue.size &&
            queue.indices.all { player.getMediaItemAt(it).mediaId == queue[it].id }
        val active = player.currentMediaItem?.mediaId == id
        val position = when {
            active && player.playbackState == Player.STATE_ENDED -> 0L
            active -> player.currentPosition
            else -> track.position
        }
        if (track.albumId == null && player.repeatMode == Player.REPEAT_MODE_ALL) {
            player.repeatMode = Player.REPEAT_MODE_OFF
        }
        if (matchingQueue) {
            if (!active || player.playbackState == Player.STATE_ENDED) player.seekTo(index, position)
        } else {
            player.setMediaItems(queue.map { MediaItem.Builder().setMediaId(it.id).build() }, index, position)
        }
        if (!matchingQueue || player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    private fun updatePlayer() {
        val player = controller
        val activeId = player?.currentMediaItem?.mediaId
        val track = tracks.firstOrNull { it.id == (activeId ?: store.currentTrackId()) }
        if (track == null || (!showHidden && (track.hidden || track.albumId in hiddenAlbumIds))) {
            scriptRequest = null
            currentCues = emptyList()
            playerPanel.update(null)
            return
        }
        val album = albums.firstOrNull { it.id == track.albumId }
        loadTrackCaptions(track, album?.id)
        val total = (player?.duration ?: 0).coerceAtLeast(0)
        val position = (player?.currentPosition ?: 0).coerceIn(0, total)
        val repeat = player?.repeatMode ?: Player.REPEAT_MODE_OFF
        playerPanel.update(PlaybackState(
            title = track.title,
            actors = voiceActorNames(track.artist).joinToString("；").ifBlank { "未填写声优" },
            album = album?.title,
            cover = album?.cover?.let(store::coverFile),
            playing = player?.isPlaying == true ||
                player?.playWhenReady == true && player.playbackState == Player.STATE_BUFFERING,
            canPlay = player != null,
            seekable = activeId != null && player?.isCurrentMediaItemSeekable == true && total > 0,
            position = position,
            duration = total,
            repeat = if (album == null && repeat == Player.REPEAT_MODE_ALL) Player.REPEAT_MODE_OFF else repeat,
            hasPrevious = player?.let { queueIndex(it, -1) } != null,
            hasNext = player?.let { queueIndex(it, 1) } != null,
            cues = currentCues,
        ))
    }

    private fun loadTrackCaptions(track: Track, albumId: String?) {
        val request = track.id to AudioStore.libraryRevision
        if (scriptRequest == request) return
        scriptRequest = request
        currentCues = emptyList()
        if (albumId == null) return
        val siblings = tracks.filter { it.albumId == albumId }
        val context = applicationContext
        Thread {
            val cues = runCatching {
                AudioStore(context).use { reader ->
                    matchingVtt(track, siblings, reader.assets(albumId)).asSequence()
                        .mapNotNull { asset -> runCatching { parseCaptions(reader.readScript(asset), asset.title) }.getOrNull() }
                        .firstOrNull { it.isNotEmpty() }.orEmpty()
                }
            }.getOrDefault(emptyList())
            runOnUiThread {
                if (!isDestroyed && scriptRequest == request) {
                    currentCues = cues
                    updatePlayer()
                }
            }
        }.start()
    }

    private fun monthlyStats(database: AudioStore, selectedMonth: YearMonth): List<TrackTime> {
        val zone = ZoneId.systemDefault()
        val start = selectedMonth.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = selectedMonth.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return database.stats(start, end)
    }

    private fun exportCsv(uri: Uri, selectedMonth: YearMonth) {
        val context = applicationContext
        Thread {
            val result = runCatching {
                AudioStore(context).use { database ->
                    val values = monthlyStats(database, selectedMonth)
                    val titles = database.albums().associate { it.id to it.title }
                    val stream = context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("无法保存 CSV")
                    stream.bufferedWriter(Charsets.UTF_8).use {
                        writeListeningCsv(it, selectedMonth, values, titles)
                    }
                }
            }
            runOnUiThread {
                if (!isDestroyed) toast(if (result.isSuccess) "收听统计已导出" else "CSV 导出失败，请重新选择保存位置。")
            }
        }.start()
    }

    private fun refreshStats(force: Boolean = false) {
        val stats = monthlyStats(store, month)
        val changed = stats != lastStats || calendarMonth != month
        if (!force && !changed) return
        if (changed) {
            val zone = ZoneId.systemDefault()
            val start = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val end = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            calendarValues = listeningCalendar(month, zone, store.listeningIntervals(start, end))
            calendarMonth = month
        }
        lastStats = stats
        content.removeAllViews()
        val months = row()
        months.addView(monthArrow("‹", "上个月") { changeStatsMonth(-1) }, LinearLayout.LayoutParams(dp(46), dp(44)))
        months.addView(label("${month.year} 年 ${month.monthValue} 月", 20, ink, true).apply {
            gravity = Gravity.CENTER
        }, weight())
        months.addView(monthArrow("›", "下个月") { changeStatsMonth(1) }.apply {
            isEnabled = month < YearMonth.now()
            alpha = if (isEnabled) 1f else 0.36f
        }, LinearLayout.LayoutParams(dp(46), dp(44)))
        content.addView(months, spaced(4))
        content.addView(card().apply {
            addView(row().apply {
                addView(column().apply {
                    addView(label("本月总时长", 12, muted))
                    addView(label(compactDuration(stats.sumOf { it.millis }), 18, green, true))
                }, weight())
                addView(button("导出 CSV") {
                    exportMonth = month
                    csvPicker.launch("音轨日记-收听统计-${month}.csv")
                }.apply { contentDescription = "导出收听统计 CSV" })
            })
        }, spaced(8))
        showCalendar()
        showAlbumRanking(stats)
        if (stats.isEmpty()) return
        content.addView(label("按声优", 20, ink, true), spaced(16))
        val groups = voiceActorStats(stats).entries
            .sortedByDescending { group -> group.value.sumOf { it.millis } }
        groups.forEach { (name, items) ->
            val group = card()
            val opened = name == expandedActor
            group.addView(row().apply {
                addView(label(name.ifBlank { "未填写声优" }, 17, ink, true), weight())
                addView(label(duration(items.sumOf { it.millis }) + if (opened) "  ▴" else "  ▾",
                    14, muted))
                isFocusable = true
                setOnClickListener {
                    expandedActor = if (opened) null else name
                    refreshStats(true)
                }
            })
            if (opened) items.forEach { item ->
                group.addView(row().apply {
                    addView(label(item.track.title, 14, ink), weight())
                    addView(label(duration(item.millis), 13, muted))
                }, spaced(9))
            }
            content.addView(group, spaced(8))
        }
    }

    private fun changeStatsMonth(count: Long) {
        month = month.plusMonths(count)
        val today = LocalDate.now()
        selectedDay = if (YearMonth.from(today) == month) today.dayOfMonth else 1
        refreshStats(force = true)
    }

    private fun monthArrow(glyph: String, description: String, action: () -> Unit) =
        button(glyph, action = action).apply {
            contentDescription = description
            textSize = 26f
            setPadding(0, 0, 0, 0)
        }

    private fun showCalendar() {
        val offset = month.atDay(1).dayOfWeek.value - 1
        val weeks = (offset + calendarValues.size + 6) / 7
        val largest = (calendarValues.maxOrNull() ?: 0L).coerceAtLeast(1L)
        selectedDay = selectedDay.coerceIn(1, month.lengthOfMonth())
        val panel = card()
        panel.addView(label("每日收听", 17, ink, true))
        panel.addView(row().apply {
            for (day in listOf("一", "二", "三", "四", "五", "六", "日")) {
                addView(label(day, 12, muted).apply { gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(0, dp(22), 1f))
            }
        }, spaced(6))
        for (week in 0 until weeks) {
            panel.addView(row().apply {
                for (weekday in 0..6) {
                    val day = week * 7 + weekday - offset + 1
                    val layout = LinearLayout.LayoutParams(0, dp(33), 1f)
                    if (day !in 1..calendarValues.size) {
                        addView(View(this@MainActivity), layout)
                        continue
                    }
                    val millis = calendarValues[day - 1]
                    val selected = day == selectedDay
                    val heat = mix(pale, green, 0.30f + 0.70f * (millis.toFloat() / largest))
                    addView(column().apply {
                        gravity = Gravity.CENTER
                        background = appearance.ripple(Color.TRANSPARENT, dp(16).toFloat())
                        addView(label(day.toString(), 13, if (selected) Color.WHITE else ink, selected).apply {
                            gravity = Gravity.CENTER
                            includeFontPadding = false
                            if (selected) background = appearance.surface(green, dp(13).toFloat(), outline = false)
                        }, LinearLayout.LayoutParams(dp(24), dp(24)))
                        addView(View(this@MainActivity).apply {
                            if (millis > 0) background = appearance.surface(heat, dp(3).toFloat(), outline = false)
                        }, LinearLayout.LayoutParams(dp(5), dp(5)).apply { topMargin = dp(1) })
                        isSelected = selected
                        isFocusable = true
                        contentDescription = "${month.monthValue} 月 ${day} 日，收听 ${duration(millis)}"
                        setOnClickListener {
                            selectedDay = day
                            refreshStats(force = true)
                        }
                    }, layout)
                }
            })
        }
        panel.addView(label("${month.monthValue} 月 ${selectedDay} 日 · ${duration(calendarValues[selectedDay - 1])}",
            13, muted), spaced(10))
        content.addView(panel, spaced(9))
    }

    private fun showAlbumRanking(stats: List<TrackTime>) {
        val top = topAlbums(stats, albums)
        val panel = card()
        panel.addView(label("本月作品前三", 17, ink, true))
        if (top.isEmpty()) panel.addView(label("这个月还没有作品收听记录。", 14, muted), spaced(9))
        top.forEachIndexed { index, item ->
            panel.addView(row().apply {
                minimumHeight = dp(50)
                setPadding(dp(8), 0, dp(8), 0)
                background = appearance.ripple(pale, dp(14).toFloat())
                addView(label((index + 1).toString(), 14, green, true).apply {
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(dp(28), dp(40)))
                item.album.cover?.let { name ->
                    addView(ImageView(this@MainActivity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        background = rounded(paper)
                        clipToOutline = true
                        setImageBitmap(appearance.cover(store.coverFile(name), 8))
                    }, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(8) })
                }
                addView(label(item.album.title, 14, ink, true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, weight())
                addView(label(compactDuration(item.millis), 12, muted).apply {
                    setPadding(dp(8), 0, 0, 0)
                })
                isFocusable = true
                setOnClickListener { openAlbum(item.album.id) }
            }, spaced(7))
        }
        content.addView(panel, spaced(9))
    }

    private fun compactDuration(millis: Long): String {
        val minutes = millis / 60000
        if (minutes == 0L) return duration(millis)
        if (minutes < 60) return "$minutes 分钟"
        val remainder = minutes % 60
        return if (remainder == 0L) "${minutes / 60} 小时" else "${minutes / 60} 小时 ${remainder} 分"
    }

    private fun duration(millis: Long): String {
        val seconds = millis / 1000
        if (millis > 0 && seconds == 0L) return "不到 1 秒"
        return buildList {
            if (seconds >= 3600) add("${seconds / 3600} 小时")
            if (seconds >= 60) add("${seconds / 60 % 60} 分钟")
            add("${seconds % 60} 秒")
        }.joinToString(" ")
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun card(color: Int = paper) = column().apply {
        background = appearance.surface(color, dp(22).toFloat())
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }

    private data class MenuAction(
        val title: String,
        val detail: String? = null,
        val destructive: Boolean = false,
        val run: () -> Unit,
    )

    private fun showActions(title: String, actions: List<MenuAction>, message: String? = null, extra: View? = null) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = column().apply {
            background = appearance.backdrop().apply { cornerRadius = dp(26).toFloat() }
            setPadding(dp(16), dp(16), dp(16), dp(12))
            addView(label(title, 18, ink, true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
            if (message != null) addView(label(message, 13, muted), spaced(6))
            if (extra != null) addView(extra, spaced(6))
            for (action in actions) {
                val color = if (action.destructive) 0xFF9C333B.toInt() else ink
                addView(row().apply {
                    minimumHeight = dp(46)
                    background = appearance.ripple(paper, dp(14).toFloat())
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    addView(column().apply {
                        addView(label(action.title, 14, color, true))
                        action.detail?.let { addView(label(it, 12, muted), spaced(3)) }
                    }, weight())
                    contentDescription = listOfNotNull(action.title, action.detail).joinToString("，")
                    isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        action.run()
                    }
                }, spaced(6))
            }
            addView(sectionButton("取消") { dialog.dismiss() }, spaced(8))
        }
        dialog.setContentView(ScrollView(this).apply { addView(body) })
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(resources.displayMetrics.widthPixels - dp(28), dp(440)), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(value: String, primary: Boolean = false, action: () -> Unit) =
        Button(this).apply {
            text = value
            isAllCaps = false
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(if (primary) Color.WHITE else ink, muted)
            ))
            background = appearance.ripple(if (primary) green else pale, dp(22).toFloat())
            minHeight = dp(43)
            minimumHeight = dp(43)
            minimumWidth = 0
            minWidth = 0
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { action() }
        }

    private fun rounded(color: Int) = appearance.surface(color, dp(18).toFloat(), outline = false)

    private fun weight() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun spaced(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
