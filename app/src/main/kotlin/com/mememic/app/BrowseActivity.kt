package com.mememic.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/**
 * "Get memes": search myinstants, browse Trending / Best / categories (India or Global) or any custom
 * link, listen with ▶ before downloading, tick several and download them together. Scrolling to the
 * bottom loads the next page.
 */
class BrowseActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val net = Executors.newSingleThreadExecutor()
    private val dl = Executors.newSingleThreadExecutor()

    // what is being browsed
    private var baseUrl = ""
    private var title = ""
    private var page = 0
    private var loading = false
    private var endReached = false
    private var generation = 0          // bumps on every new source so late results are ignored

    private val results = ArrayList<Downloader.Found>()
    private val seen = HashSet<String>()
    private val picked = LinkedHashSet<String>()
    private val added = HashSet<String>()       // downloaded in this visit
    private val failed = HashSet<String>()
    private var have = HashSet<String>()        // names already in the library (lower-case)
    private var downloading = false

    private var player: MediaPlayer? = null
    private var playingUrl: String? = null

    private lateinit var search: EditText
    private lateinit var regionChips: List<TextView>
    private val sectionChips = ArrayList<TextView>()
    private lateinit var status: TextView
    private lateinit var list: RecyclerView
    private lateinit var adapter: Adapter
    private lateinit var bar: LinearLayout
    private lateinit var barText: TextView
    private lateinit var dlBtn: TextView

    private fun dp(v: Int) = Ui.dpi(this, v.toFloat())
    private fun dpf(v: Int) = Ui.dp(this, v.toFloat())
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun chip(text: String, onClick: () -> Unit) = Ui.label(this, text, 13.5f, Ui.TEXT, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); minHeight = dp(36)
        setOnClickListener { onClick() }
    }
    private fun paintChip(c: TextView, on: Boolean) {
        c.setTextColor(if (on) Color.WHITE else Ui.TEXT)
        c.background = Ui.pressable(
            if (on) Ui.gradient(Ui.ACCENT1, Ui.ACCENT2, dpf(18), GradientDrawable.Orientation.LEFT_RIGHT)
            else Ui.rounded(Ui.SURFACE2, dpf(18), Ui.STROKE, dp(1)), dpf(18))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG; window.navigationBarColor = Ui.BG
        have = SoundStore.list(this).map { it.name.lowercase() }.toHashSet()

        // header
        val back = Ui.label(this, "←", 22f, Ui.TEXT, true).apply {
            gravity = Gravity.CENTER
            background = Ui.pressable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.SURFACE2) }, dpf(20))
            setOnClickListener { finish() }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(back, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
            addView(Ui.label(this@BrowseActivity, "Get memes", 22f, Ui.TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(chip("🔗 Link") { customLink() }.also { paintChip(it, false) })
        }

        // search
        search = EditText(this).apply {
            setSingleLine(); hint = "Search memes… (e.g. CID, bruh, vine boom)"
            setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); textSize = 15f
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { doSearch(); true } else false
            }
        }
        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(6), 0)
            background = Ui.rounded(Ui.SURFACE, dpf(24), Ui.STROKE, dp(1))
            addView(Ui.label(this@BrowseActivity, "🔍", 16f), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            addView(search, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(chip("Search") { doSearch() }.also { paintChip(it, true) }, LinearLayout.LayoutParams(-2, dp(38)))
        }

        // region
        val regions = listOf("🇮🇳 India" to "in", "🌍 Global" to "us")
        regionChips = regions.map { (label, code) ->
            chip(label) {
                Prefs.setRegion(this, code)
                regionChips.forEachIndexed { i, c -> paintChip(c, regions[i].second == code) }
                // re-open the current section in the new region
                val cur = sectionChips.indexOfFirst { it.tag == true }
                if (cur >= 0) openSection(cur)
            }
        }
        regionChips.forEachIndexed { i, c -> paintChip(c, regions[i].second == Prefs.region(this)) }
        val regionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            regionChips.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }) }
        }

        // sections
        val secRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        Downloader.SECTIONS.forEachIndexed { i, sec ->
            val c = chip(sec.label) { openSection(i) }
            paintChip(c, false); sectionChips += c
            secRow.addView(c, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        val secScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(secRow)
        }

        status = Ui.label(this, "", 13f, Ui.MUTED)

        adapter = Adapter()
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@BrowseActivity)
            adapter = this@BrowseActivity.adapter
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(0, 0, 0, dp(100))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val lm = rv.layoutManager as LinearLayoutManager
                    if (dy > 0 && lm.findLastVisibleItemPosition() >= results.size - 6) loadMore()
                }
            })
        }

        // bottom bar
        barText = Ui.label(this, "", 13.5f, Ui.TEXT, true)
        dlBtn = Ui.label(this, "Download", 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(20), 0, dp(20), 0)
            background = Ui.pressable(Ui.gradient(Ui.ACCENT1, Ui.ACCENT2, dpf(23), GradientDrawable.Orientation.LEFT_RIGHT), dpf(23))
            setOnClickListener { downloadPicked() }
        }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(10), dp(10))
            background = Ui.rounded(Ui.SURFACE, dpf(26), Ui.STROKE, dp(1))
            elevation = dpf(8)
            addView(barText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.label(this@BrowseActivity, "Clear", 13.5f, Ui.MUTED, true).apply {
                gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0)
                setOnClickListener { if (!downloading) { picked.clear(); adapter.notifyDataSetChanged(); updateBar() } }
            }, LinearLayout.LayoutParams(-2, dp(46)))
            addView(dlBtn, LinearLayout.LayoutParams(-2, dp(46)))
            visibility = View.GONE
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), 0)
            addView(header)
            addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            addView(regionRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
            addView(secScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14); bottomMargin = dp(6) })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Ui.BG); fitsSystemWindows = true
            addView(column, FrameLayout.LayoutParams(-1, -1))
            addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(12)) })
        })

        openSection(0)
    }

    override fun onPause() { super.onPause(); stopPlayer() }
    override fun onDestroy() { stopPlayer(); net.shutdownNow(); super.onDestroy() }

    // ---------------------------------------------------------------- sources

    private fun openSection(i: Int) {
        sectionChips.forEachIndexed { j, c -> c.tag = (j == i); paintChip(c, j == i) }
        val sec = Downloader.SECTIONS[i]
        open(Downloader.sectionUrl(sec, Prefs.region(this)), sec.label + if (Prefs.region(this) == "in") " · India" else " · Global")
    }

    private fun doSearch() {
        val q = search.text.toString().trim()
        if (q.isEmpty()) return
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)
        sectionChips.forEach { it.tag = false; paintChip(it, false) }
        open(Downloader.searchUrl(q), "🔍 “$q”")
    }

    private fun customLink() {
        val history = (Prefs.sources(this) + Downloader.DEFAULT_SOURCE).distinct()
        val input = AutoCompleteTextView(this).apply {
            setText(""); hint = "https://…"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            threshold = 0
            setAdapter(ArrayAdapter(this@BrowseActivity, android.R.layout.simple_dropdown_item_1line, history))
            setOnClickListener { showDropDown() }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0)
            addView(Ui.label(this@BrowseActivity, "Paste a meme page, a JSON list of links, or a direct .mp3 link.", 13f, Ui.MUTED))
            addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        dialog().setTitle("Open a link").setView(box)
            .setPositiveButton("Open") { _, _ ->
                val u = input.text.toString().trim()
                if (u.isNotEmpty()) {
                    Prefs.addSource(this, u)
                    sectionChips.forEach { it.tag = false; paintChip(it, false) }
                    open(u, "🔗 Link")
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** Start browsing [url] from page 1 */
    private fun open(url: String, label: String) {
        stopPlayer()
        generation++
        baseUrl = url; title = label; page = 0; endReached = false; loading = false
        results.clear(); seen.clear()
        adapter.notifyDataSetChanged()
        list.scrollToPosition(0)
        loadMore()
    }

    private fun loadMore() {
        if (loading || endReached || baseUrl.isEmpty()) return
        loading = true
        val gen = generation; val next = page + 1
        status.text = if (next == 1) "Loading $title…" else "$title · ${results.size} memes · loading more…"
        adapter.notifyItemChanged(results.size)   // footer spinner
        net.execute {
            val r = runCatching { Downloader.find(baseUrl, next) }
            main.post {
                if (gen != generation) return@post
                loading = false
                r.onSuccess { found ->
                    val fresh = found.filter { seen.add(it.url) }
                    page = next
                    if (fresh.isEmpty() || found.size < 2) endReached = true
                    val start = results.size
                    results += fresh
                    adapter.notifyItemRangeInserted(start, fresh.size)
                }.onFailure { e ->
                    endReached = true
                    if (results.isEmpty()) status.text = if (e is Downloader.NoResults) "No memes found. Try another word." else "Couldn't load: ${e.message}"
                }
                adapter.notifyItemChanged(results.size)
                if (results.isNotEmpty()) status.text = "$title · ${results.size} memes" + if (endReached) "" else " · scroll for more"
                else if (r.isSuccess) status.text = "No memes found here."
            }
        }
    }

    // ---------------------------------------------------------------- preview

    private fun stopPlayer() {
        runCatching { player?.stop() }; runCatching { player?.release() }; player = null
        val was = playingUrl; playingUrl = null
        if (was != null) notifyUrl(was)
    }

    private fun notifyUrl(url: String) {
        val i = results.indexOfFirst { it.url == url }
        if (i >= 0) adapter.notifyItemChanged(i)
    }

    private fun togglePlay(f: Downloader.Found) {
        if (playingUrl == f.url) { stopPlayer(); return }
        stopPlayer()
        playingUrl = f.url; notifyUrl(f.url)
        val mp = MediaPlayer(); player = mp
        runCatching {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            mp.setDataSource(this, Uri.parse(f.url), mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android) MemeMic/1.0"))
            mp.setOnPreparedListener { if (player === mp) it.start() }
            mp.setOnCompletionListener { if (player === mp) stopPlayer() }
            mp.setOnErrorListener { _, _, _ -> if (player === mp) { toast("Couldn't play that one"); stopPlayer() }; true }
            mp.prepareAsync()
        }.onFailure { toast("Couldn't play: ${it.message}"); stopPlayer() }
    }

    // ---------------------------------------------------------------- download

    private fun updateBar() {
        bar.visibility = if (picked.isEmpty() && !downloading) View.GONE else View.VISIBLE
        if (!downloading) {
            barText.text = "${picked.size} selected"
            dlBtn.text = "⬇  Download ${picked.size}"; dlBtn.alpha = 1f
        }
    }

    private fun downloadPicked() {
        if (downloading || picked.isEmpty()) return
        val todo = results.filter { it.url in picked }
        downloading = true; dlBtn.alpha = 0.5f; dlBtn.text = "Downloading…"
        dl.execute {
            var ok = 0
            todo.forEachIndexed { i, f ->
                main.post { barText.text = "${i + 1} / ${todo.size}  ${f.name}" }
                runCatching { Downloader.download(this, f) }
                    .onSuccess { ok++; main.post { added += f.url; have += f.name.lowercase(); picked.remove(f.url); notifyUrl(f.url) } }
                    .onFailure { e -> android.util.Log.e("MemeMic", "download failed: ${f.url}", e); main.post { failed += f.url; notifyUrl(f.url) } }
            }
            main.post {
                downloading = false
                toast("Added $ok meme${if (ok == 1) "" else "s"}" + if (ok < todo.size) " · ${todo.size - ok} failed" else "")
                updateBar()
            }
        }
    }

    // ---------------------------------------------------------------- list

    private inner class H(v: View) : RecyclerView.ViewHolder(v) {
        lateinit var box: TextView; lateinit var name: TextView; lateinit var sub: TextView; lateinit var btn: TextView
    }

    private inner class Adapter : RecyclerView.Adapter<H>() {
        override fun getItemCount() = results.size + 1       // + footer
        override fun getItemViewType(position: Int) = if (position == results.size) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): H {
            if (type == 1) {
                return H(FrameLayout(this@BrowseActivity).apply {
                    layoutParams = RecyclerView.LayoutParams(-1, dp(64))
                    addView(ProgressBar(this@BrowseActivity).apply {
                        indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT1)
                    }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
                })
            }
            val h: H
            val box = Ui.label(this@BrowseActivity, "", 13f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
            val name = Ui.label(this@BrowseActivity, "", 15f, Ui.TEXT, true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
            val sub = Ui.label(this@BrowseActivity, "", 11.5f, Ui.MUTED, true)
            val btn = Ui.label(this@BrowseActivity, "", 14f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
            val root = LinearLayout(this@BrowseActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(10), dp(10))
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
                addView(box, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) })
                addView(LinearLayout(this@BrowseActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(name); addView(sub, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(btn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(8) })
            }
            h = H(root); h.box = box; h.name = name; h.sub = sub; h.btn = btn
            return h
        }

        override fun onBindViewHolder(h: H, position: Int) {
            if (position == results.size) {
                (h.itemView as FrameLayout).getChildAt(0).visibility = if (loading && results.isNotEmpty()) View.VISIBLE else View.INVISIBLE
                return
            }
            val f = results[position]
            val inLib = f.url in added || f.name.lowercase() in have
            val on = f.url in picked
            h.name.text = f.name
            h.sub.visibility = View.VISIBLE
            h.sub.text = when {
                f.url in added -> "✓ Added to MemeMic"
                inLib -> "✓ Already in MemeMic"
                f.url in failed -> "⚠ Download failed: tap to retry"
                else -> ""
            }
            h.sub.setTextColor(if (f.url in failed) Ui.AMBER else Ui.GREEN)
            if (h.sub.text.isEmpty()) h.sub.visibility = View.GONE
            h.box.text = if (on) "✓" else ""
            h.box.background = if (on) Ui.gradient(Ui.ACCENT1, Ui.ACCENT2, dpf(7)) else Ui.rounded(Color.TRANSPARENT, dpf(7), Ui.MUTED, dp(2))
            h.box.alpha = if (inLib && !on) 0.35f else 1f
            h.itemView.background = Ui.pressable(Ui.rounded(if (on) 0xFF2A1F24.toInt() else Ui.SURFACE, dpf(16), if (on) Ui.ACCENT2 else Ui.STROKE, dp(1)), dpf(16))
            val playing = playingUrl == f.url
            h.btn.text = if (playing) "■" else "▶"
            h.btn.background = Ui.pressable(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (playing) colors = intArrayOf(Ui.ACCENT1, Ui.ACCENT2) else setColor(Ui.SURFACE2)
            }, dpf(22))
            h.btn.setOnClickListener { togglePlay(f) }
            h.itemView.setOnClickListener {
                if (downloading) return@setOnClickListener
                failed.remove(f.url)
                if (!picked.remove(f.url)) picked += f.url
                notifyItemChanged(h.bindingAdapterPosition); updateBar()
            }
        }
    }
}
