package local.audiojournal

import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

internal fun showTrackReorder(
    context: Context, appearance: AudioAppearance, initial: List<Track>,
    focusedId: String, onSave: (List<String>) -> Unit
) {
    val order = initial.toMutableList()
    val list = ListView(context).apply {
        dividerHeight = 0
        clipToPadding = false
        setPadding(0, 4, 0, 4)
    }
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    var from = -1
    var target = -1
    fun move(origin: Int, destination: Int) {
        if (origin in order.indices && destination in order.indices && origin != destination) {
            order.add(destination, order.removeAt(origin))
            (list.adapter as? BaseAdapter)?.notifyDataSetChanged()
        }
    }

    val adapter = object : BaseAdapter() {
        override fun getCount() = order.size
        override fun getItem(position: Int) = order[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val track = getItem(position)
            fun arrow(text: String, direction: Int) = Button(context).apply {
                this.text = text
                contentDescription = if (direction < 0) "上移 ${track.title}" else "下移 ${track.title}"
                setTextColor(appearance.ink)
                background = appearance.ripple(appearance.pale, dp(19).toFloat())
                minimumWidth = 0
                minWidth = 0
                setPadding(0, 0, 0, 0)
                isEnabled = position + direction in order.indices
                alpha = if (isEnabled) 1f else 0.35f
                setOnClickListener { move(position, position + direction) }
            }
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(4), dp(12), dp(4))
                if (position == target || track.id == focusedId) {
                    background = appearance.surface(appearance.pale, dp(14).toFloat())
                }
                addView(TextView(context).apply {
                    text = "≡"
                    textSize = 21f
                    setTextColor(appearance.muted)
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(dp(28), dp(48)))
                addView(TextView(context).apply {
                    text = track.title
                    setTextColor(appearance.ink)
                    textSize = 15f
                    maxLines = 2
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(arrow("↑", -1), LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(5) })
                addView(arrow("↓", 1), LinearLayout.LayoutParams(dp(42), dp(42)))
                setOnLongClickListener { view ->
                    from = position
                    target = position
                    view.startDragAndDrop(ClipData.newPlainText("", track.id),
                        View.DragShadowBuilder(view), track.id, 0)
                }
            }
            return row
        }
    }
    list.adapter = adapter
    list.setOnDragListener { _, event ->
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> event.localState is String && from in order.indices
            DragEvent.ACTION_DRAG_LOCATION -> {
                val next = list.pointToPosition(event.x.toInt(), event.y.toInt())
                if (next in order.indices && next != target) {
                    target = next
                    adapter.notifyDataSetChanged()
                }
                when {
                    event.y < dp(34) -> list.smoothScrollBy(-dp(32), 80)
                    event.y > list.height - dp(34) -> list.smoothScrollBy(dp(32), 80)
                }
                true
            }
            DragEvent.ACTION_DROP -> {
                val nearest = list.pointToPosition(event.x.toInt(), event.y.toInt())
                move(from, if (nearest in order.indices) nearest else target)
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                from = -1
                target = -1
                adapter.notifyDataSetChanged()
                true
            }
            else -> true
        }
    }
    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(4), dp(12), dp(6))
        addView(TextView(context).apply {
            text = "长按拖动音轨，或点箭头微调。"
            setTextColor(appearance.muted)
            setPadding(dp(10), dp(5), 0, dp(10))
        })
        val viewport = minOf(dp(410), (context.resources.displayMetrics.heightPixels * 0.53).toInt(),
            dp(initial.size.coerceAtMost(10) * 56 + 8))
        addView(FrameLayout(context).apply { addView(list, FrameLayout.LayoutParams(-1, -1)) },
            LinearLayout.LayoutParams(-1, viewport))
    }
    AlertDialog.Builder(context).setTitle("调整音轨顺序").setView(body)
        .setNegativeButton("取消", null).setPositiveButton("保存顺序") { _, _ ->
            if (order != initial) onSave(order.map { it.id })
        }.show()
    list.setSelection(initial.indexOfFirst { it.id == focusedId }.coerceAtLeast(0))
}

