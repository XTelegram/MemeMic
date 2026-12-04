package com.mememic.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Manage memes: drag ≡ to reorder, 🔀 shuffle, select several and delete them together.
 * The order here is the order of the in-game panel and the main grid.
 */
class ManageActivity : Activity() {

    private val items = ArrayList<SoundStore.Sound>()
    private val selected = LinkedHashSet<String>()
    private var selectMode = false
    private lateinit var adapter: Adapter
    private lateinit var touch: ItemTouchHelper
    private lateinit var countText: TextView
    private lateinit var selectBtn: TextView
    private lateinit var bottomBar: LinearLayout
    private lateinit var deleteBtn: TextView
    private lateinit var allBtn: TextView
    private var preview: AudioTrack? = null
    private var dirtyOrder = false

    private fun dp(v: Int) = Ui.dpi(this, v.toFloat())
    private fun dpf(v: Int) = Ui.dp(this, v.toFloat())
    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun chip(text: String, primary: Boolean = false, onClick: () -> Unit) = Ui.label(this, text, 13.5f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); minHeight = dp(38)
        background = Ui.pressable(
            if (primary) Ui.gradient(Ui.ACCENT1, Ui.ACCENT2, dpf(19), GradientDrawable.Orientation.LEFT_RIGHT)
            else Ui.rounded(Ui.SURFACE2, dpf(19), Ui.STROKE, dp(1)), dpf(19))
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG; window.navigationBarColor = Ui.BG
        items += SoundStore.list(this)

        val back = Ui.label(this, "←", 22f, Ui.TEXT, true).apply {
            gravity = Gravity.CENTER
            background = Ui.pressable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.SURFACE2) }, dpf(20))
            setOnClickListener { finish() }
        }
        countText = Ui.label(this, "", 13f, Ui.MUTED)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(back, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
            addView(LinearLayout(this@ManageActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(Ui.label(this@ManageActivity, "Manage memes", 22f, Ui.TEXT, true))
                addView(countText, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }

        selectBtn = chip("Select") { setSelectMode(!selectMode) }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(chip("🔀  Shuffle") { shuffle() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
            addView(selectBtn, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val hint = Ui.label(this, "Drag ≡ to change the order. The in-game panel uses this order. Tap a meme to hear it.", 12f, Ui.MUTED).apply {
            setLineSpacing(dpf(2), 1f)
        }

        adapter = Adapter()
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ManageActivity)
            adapter = this@ManageActivity.adapter
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(0, 0, 0, dp(90))
        }
        touch = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = !selectMode
            override fun onMove(r: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean {
                val from = a.bindingAdapterPosition; val to = b.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                items.add(to, items.removeAt(from))
                adapter.notifyItemMoved(from, to)
                dirtyOrder = true
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
                super.onSelectedChanged(vh, state)
                if (state == ItemTouchHelper.ACTION_STATE_DRAG) vh?.itemView?.apply { alpha = 0.9f; scaleX = 1.02f; scaleY = 1.02f; elevation = dpf(8) }
            }
            override fun clearView(r: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(r, vh)
                vh.itemView.apply { alpha = 1f; scaleX = 1f; scaleY = 1f; elevation = 0f }
                saveOrder()
            }
        })
        touch.attachToRecyclerView(rv)

        allBtn = chip("Select all") {
            if (selected.size == items.size) selected.clear() else { selected.clear(); items.forEach { selected += it.id } }
            adapter.notifyDataSetChanged(); updateBars()
        }
        deleteBtn = chip("Delete", true) { confirmDelete() }
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            background = Ui.rounded(Ui.SURFACE, dpf(22), Ui.STROKE, dp(1))
            addView(allBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
            addView(deleteBtn, LinearLayout.LayoutParams(0, -2, 1f))
            visibility = View.GONE
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), 0)
            addView(header)
            addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
            addView(hint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(rv, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(10) })
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Ui.BG); fitsSystemWindows = true
            addView(column, FrameLayout.LayoutParams(-1, -1))
            addView(bottomBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(10)) })
        })
        updateBars()
    }

    override fun onPause() { super.onPause(); saveOrder(); stopPreview() }

    private fun saveOrder() {
        if (!dirtyOrder) return
        SoundStore.reorder(this, items.map { it.id })
        dirtyOrder = false
        BoardService.refresh(this)
    }

    private fun shuffle() {
        if (items.size < 2) return
        items.shuffle()
        adapter.notifyDataSetChanged()
        dirtyOrder = true; saveOrder()
        Toast.makeText(this, "Shuffled", Toast.LENGTH_SHORT).show()
    }

    private fun setSelectMode(on: Boolean) {
        selectMode = on
        if (!on) selected.clear()
        adapter.notifyDataSetChanged(); updateBars()
    }

    private fun updateBars() {
        countText.text = if (selectMode) "${selected.size} selected" else "${items.size} memes"
        selectBtn.text = if (selectMode) "Done" else "Select"
        bottomBar.visibility = if (selectMode) View.VISIBLE else View.GONE
        deleteBtn.text = if (selected.isEmpty()) "Delete" else "Delete (${selected.size})"
        deleteBtn.alpha = if (selected.isEmpty()) 0.5f else 1f
        allBtn.text = if (selected.size == items.size && items.isNotEmpty()) "Select none" else "Select all"
    }

    private fun confirmDelete() {
        if (selected.isEmpty()) return
        val n = selected.size
        dialog().setTitle("Delete $n meme${if (n == 1) "" else "s"}?")
            .setMessage("They'll be removed from MemeMic. This can't be undone.")
            .setPositiveButton("Delete") { _, _ ->
                SoundStore.deleteMany(this, selected.toSet())
                items.removeAll { it.id in selected }
                setSelectMode(false)
                BoardService.refresh(this)
                Toast.makeText(this, "Deleted $n", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun stopPreview() { runCatching { preview?.stop(); preview?.release() }; preview = null }

    private fun play(s: SoundStore.Sound) {
        stopPreview()
        val bytes = runCatching { SoundStore.pcmFile(this, s).readBytes() }.getOrNull() ?: return
        val pcm = ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        preview = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(ShellService.SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(maxOf(pcm.size * 2, 4096)).build()
            .also { it.write(pcm, 0, pcm.size); it.play() }
    }

    // ---------------------------------------------------------------- list

    private inner class Holder(val root: LinearLayout, val check: TextView, val dot: View, val name: TextView, val len: TextView, val star: TextView, val handle: TextView) :
        RecyclerView.ViewHolder(root)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val check = Ui.label(this@ManageActivity, "", 13f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
            val dot = View(this@ManageActivity)
            val name = Ui.label(this@ManageActivity, "", 15f, Ui.TEXT, true).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val len = Ui.label(this@ManageActivity, "", 12f, Ui.MUTED, true)
            val handle = Ui.label(this@ManageActivity, "≡", 22f, Ui.MUTED, true).apply { gravity = Gravity.CENTER }
            val star = Ui.label(this@ManageActivity, "☆", 20f, Ui.MUTED, true).apply { gravity = Gravity.CENTER }
            val root = LinearLayout(this@ManageActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(6), 0)
                layoutParams = RecyclerView.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(8) }
                addView(check, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
                addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(12) })
                addView(name, LinearLayout.LayoutParams(0, -2, 1f))
                addView(len, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
                addView(star, LinearLayout.LayoutParams(dp(40), dp(52)).apply { marginStart = dp(4) })
                addView(handle, LinearLayout.LayoutParams(dp(44), dp(52)))
            }
            return Holder(root, check, dot, name, len, star, handle)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(h: Holder, position: Int) {
            val s = items[position]
            val c = Ui.tileColors(s.id)
            val sel = s.id in selected
            h.root.background = Ui.pressable(Ui.rounded(if (sel) 0xFF2A1F24.toInt() else Ui.SURFACE, dpf(16), if (sel) Ui.ACCENT2 else Ui.STROKE, dp(1)), dpf(16))
            h.dot.background = Ui.gradient(c[0], c[1], dpf(6))
            h.name.text = s.name
            h.len.text = "%.1fs".format(SoundStore.durationMs(this@ManageActivity, s) / 1000f)
            h.check.visibility = if (selectMode) View.VISIBLE else View.GONE
            h.check.text = if (sel) "✓" else ""
            h.check.background = if (sel) Ui.gradient(Ui.ACCENT1, Ui.ACCENT2, dpf(7))
                else Ui.rounded(Color.TRANSPARENT, dpf(7), Ui.MUTED, dp(2))
            h.handle.visibility = if (selectMode) View.GONE else View.VISIBLE
            h.star.visibility = if (selectMode) View.GONE else View.VISIBLE
            h.star.text = if (s.fav) "★" else "☆"
            h.star.setTextColor(if (s.fav) 0xFFFFD54A.toInt() else Ui.MUTED)
            h.star.setOnClickListener {
                val pos = h.bindingAdapterPosition
                if (pos < 0) return@setOnClickListener
                saveOrder()
                val on = SoundStore.toggleFav(this@ManageActivity, s.id)
                items[pos] = s.copy(fav = on)
                notifyItemChanged(pos)
                BoardService.refresh(this@ManageActivity)
            }
            h.handle.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(h)
                false
            }
            h.root.setOnClickListener {
                if (selectMode) {
                    if (!selected.remove(s.id)) selected += s.id
                    notifyItemChanged(h.bindingAdapterPosition); updateBars()
                } else play(s)
            }
            h.root.setOnLongClickListener {
                if (!selectMode) { setSelectMode(true); selected += s.id; notifyDataSetChanged(); updateBars(); true } else false
            }
        }
    }
}
