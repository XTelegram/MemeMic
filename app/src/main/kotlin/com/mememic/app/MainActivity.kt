package com.mememic.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.log10
import android.media.projection.MediaProjectionManager

class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()          // decoding / downloading / app list
    private val poll = Executors.newSingleThreadScheduledExecutor()

    // views that change
    private lateinit var shizukuChip: TextView
    private lateinit var shizukuCard: LinearLayout
    private lateinit var shizukuText: TextView
    private lateinit var shizukuBtn: TextView
    private lateinit var targetIcon: ImageView
    private lateinit var targetName: TextView
    private lateinit var startBtn: TextView
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var meterRow: View
    private lateinit var meter: Ui.Meter
    private lateinit var soundGrid: GridLayout
    private lateinit var soundCount: TextView
    private val tiles = ArrayList<Ui.Tile>()

    private var preview: AudioTrack? = null
    private var resumed = false

    private val onLive: () -> Unit = { refreshLive() }
    private val onBinder = Shizuku.OnBinderReceivedListener { main.post { refreshShizuku() } }
    private val onBinderDead = Shizuku.OnBinderDeadListener { main.post { refreshShizuku() } }
    private val onPerm = Shizuku.OnRequestPermissionResultListener { _, _ -> main.post { refreshShizuku() } }

    companion object { private const val REQ_IMPORT = 11; private const val REQ_MIC = 12; private const val REQ_CAPTURE = 13 }



    // ---------------------------------------------------------------- view helpers

    private fun dp(v: Int) = Ui.dpi(this, v.toFloat())
    private fun dpf(v: Int) = Ui.dp(this, v.toFloat())
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun card(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = Ui.rounded(Ui.SURFACE, dpf(20), Ui.STROKE, dp(1))
        v.forEach { addView(it) }
    }

    private fun lpMW(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    /** Pill button: gradient (primary) or flat */
    private fun pill(text: String, primary: Boolean, height: Int = 40, onClick: () -> Unit) = Ui.label(this, text, 14f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), 0, dp(16), 0)
        val bgd: Drawable = if (primary) Ui.gradient(Ui.ACCENT1, Ui.ACCENT2, dpf(height / 2), GradientDrawable.Orientation.LEFT_RIGHT)
            else Ui.rounded(Ui.SURFACE2, dpf(height / 2), Ui.STROKE, dp(1))
        background = Ui.pressable(bgd, dpf(height / 2))
        minHeight = dp(height)
        setOnClickListener { onClick() }
    }

    private fun sectionTitle(t: String) = Ui.label(this, t.uppercase(), 11f, Ui.MUTED, true).apply { letterSpacing = 0.12f }

    private fun tintSeek(s: SeekBar) = s.apply {
        progressTintList = ColorStateList.valueOf(Ui.ACCENT1)
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        progressBackgroundTintList = ColorStateList.valueOf(Ui.STROKE)
    }

    private fun switchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val sw = Switch(this).apply {
            isChecked = checked
            val st = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(st, intArrayOf(Color.WHITE, 0xFFB8BFCC.toInt()))
            trackTintList = ColorStateList(st, intArrayOf(Ui.ACCENT1, Ui.STROKE))
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.label(this@MainActivity, title, 15f, Ui.TEXT, true))
            addView(Ui.label(this@MainActivity, sub, 12f, Ui.MUTED), lpMW(4))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sw)
            setOnClickListener { sw.toggle() }
        }
    }

    private fun sliderRow(title: String, value: Int, maxV: Int = 200, onDone: (Int) -> Unit): View {
        val v = Ui.label(this, "$value%", 14f, Ui.TEXT, true)
        val seek = tintSeek(SeekBar(this)).apply {
            max = maxV; progress = value
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { v.text = "$p%" }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { onDone(progress) }
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(Ui.label(this@MainActivity, title, 15f, Ui.TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(v)
            })
            addView(seek, lpMW(6).apply { marginStart = -dp(12); marginEnd = -dp(12) })
        }
    }

    /** Small / Medium / Large chips */
    private fun segmented(options: Array<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = Ui.rounded(Ui.SURFACE2, dpf(14))
        }
        val chips = ArrayList<TextView>()
        fun paint(sel: Int) = chips.forEachIndexed { i, c ->
            c.setTextColor(if (i == sel) Color.WHITE else Ui.MUTED)
            c.background = if (i == sel) Ui.gradient(Ui.ACCENT1, Ui.ACCENT2, dpf(10), GradientDrawable.Orientation.LEFT_RIGHT) else null
        }
        options.forEachIndexed { i, o ->
            val c = Ui.label(this, o, 13f, Ui.MUTED, true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { paint(i); onPick(i) }
            }
            chips += c
            row.addView(c, LinearLayout.LayoutParams(0, dp(34), 1f))
        }
        paint(selected)
        return row
    }

    // ---------------------------------------------------------------- layout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(40))
        }

        // header
        shizukuChip = Ui.label(this, "", 12f, Ui.TEXT, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), dp(7), dp(12), dp(7))
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(FrameLayout(this@MainActivity).apply {
                        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.ACCENT1, Ui.ACCENT2)).apply { shape = GradientDrawable.OVAL }
                        addView(Ui.MicIcon(this@MainActivity), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                    }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
                    addView(Ui.label(this@MainActivity, "MemeMic", 28f, Ui.TEXT, true))
                })
                addView(Ui.label(this@MainActivity, "Memes straight into your game mic", 13f, Ui.MUTED), lpMW(6))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(shizukuChip)
        })

        // Shizuku problem card (only shown when something's missing)
        shizukuText = Ui.label(this, "", 14f, Ui.TEXT)
        shizukuBtn = pill("", true) {}
        shizukuCard = card(shizukuText, shizukuBtn.apply { layoutParams = lpMW(12) }).apply {
            background = Ui.rounded(0xFF2A2116.toInt(), dpf(20), Ui.AMBER, dp(1))
        }
        content.addView(shizukuCard, lpMW(16))

        // hero card: target app + start/stop + live status
        targetIcon = ImageView(this)
        targetName = Ui.label(this, "", 18f, Ui.TEXT, true)
        val change = Ui.label(this, "Change", 13f, Ui.TEXT, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(14), dp(8), dp(14), dp(8))
            background = Ui.pressable(Ui.rounded(Ui.SURFACE2, dpf(16), Ui.STROKE, dp(1)), dpf(16))
            setOnClickListener { pickTarget() }
        }
        val targetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(targetIcon, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(sectionTitle("Sending to"))
                addView(targetName, lpMW(4))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(change)
        }
        startBtn = Ui.label(this, "", 18f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener { toggleLive() }
        }
        statusDot = View(this)
        statusTitle = Ui.label(this, "", 15f, Ui.TEXT, true)
        statusDetail = Ui.label(this, "", 13f, Ui.MUTED).apply { setLineSpacing(dpf(2), 1f) }
        meter = Ui.Meter(this)
        meterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(Ui.label(this@MainActivity, "MIC", 11f, Ui.MUTED, true), LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(meter, LinearLayout.LayoutParams(0, dp(10), 1f))
        }
        val hero = card(
            targetRow,
            startBtn.apply { layoutParams = lpMW(16).apply { height = dp(58) } },
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(statusDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) })
                addView(statusTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                layoutParams = lpMW(16)
            },
            statusDetail.apply { layoutParams = lpMW(6) },
            meterRow.apply { layoutParams = lpMW(12) }
        ).apply {
            background = Ui.rounded(Ui.SURFACE, dpf(22), 0x33FF6A3D, dp(1))
        }
        content.addView(hero, lpMW(16))

        // settings card
        val sizeNames = arrayOf("Small", "Medium", "Large")
        val settings = card(
            sectionTitle("Mix & controls"),
            sliderRow("Your voice", Prefs.micGain(this)) { v ->
                Prefs.setGains(this, v, Prefs.memeGain(this)); Engine.setGains(v / 100f, Prefs.memeGain(this) / 100f)
            },
            sliderRow("Memes", Prefs.memeGain(this)) { v ->
                Prefs.setGains(this, Prefs.micGain(this), v); Engine.setGains(Prefs.micGain(this) / 100f, v / 100f)
            },
            sliderRow("Memes in your ear", Prefs.monitorVol(this), 100) { v -> Prefs.setMonitorVol(this, v) },
            switchRow("Echo cancellation", "Stops teammates hearing themselves", Prefs.echoCancel(this)) { on ->
                Prefs.setEchoCancel(this, on)
                if (Engine.live) toast("Press Stop and Start again to apply")
            },
            switchRow("Floating meme panel", "Bubble over the game to fire memes", Prefs.overlay(this)) { on ->
                Prefs.setOverlay(this, on)
                if (on && !Settings.canDrawOverlays(this)) {
                    toast("Allow \"Display over other apps\" for MemeMic, then come back")
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
                BoardService.refresh(this)
            },
            switchRow("Quick buttons", "Your ★ favourites (up to 6) under the bubble", Prefs.quickSlots(this)) { on ->
                Prefs.setQuickSlots(this, on); BoardService.refresh(this)
            },
            Ui.label(this, "Panel size", 15f, Ui.TEXT, true).apply { layoutParams = lpMW(16) },
            segmented(sizeNames, Prefs.panelSize(this)) { Prefs.setPanelSize(this, it) }.apply { layoutParams = lpMW(10) }
        )
        content.addView(settings, lpMW(16))

        // memes
        soundCount = Ui.label(this, "", 12f, Ui.TEXT, true).apply {
            setPadding(dp(8), dp(2), dp(8), dp(2)); background = Ui.rounded(Ui.SURFACE2, dpf(10))
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(Ui.label(this@MainActivity, "Your memes", 20f, Ui.TEXT, true))
            addView(soundCount, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(pill("🔀", false, 36) {
                val l = SoundStore.list(this@MainActivity).shuffled()
                SoundStore.reorder(this@MainActivity, l.map { it.id }); refreshSounds(); toast("Shuffled")
            }.apply { setPadding(dp(12), 0, dp(12), 0) }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            addView(pill("Manage", false, 36) { startActivity(Intent(this@MainActivity, ManageActivity::class.java)) }
                .apply { textSize = 13f }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            addView(pill("■", false, 36) { stopAll() }.apply { setPadding(dp(14), 0, dp(14), 0) })
        }, lpMW(26))
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pill("⬇ Download", true, 44) { startActivity(Intent(this@MainActivity, BrowseActivity::class.java)) }.apply { textSize = 13.5f; setPadding(dp(6), 0, dp(6), 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            addView(pill("🎙 Record", false, 44) { recordDialog() }.apply { textSize = 13.5f; setPadding(dp(6), 0, dp(6), 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            addView(pill("＋ Import", false, 44) { importFiles() }.apply { textSize = 13.5f; setPadding(dp(6), 0, dp(6), 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, lpMW(12))
        content.addView(Ui.label(this, "Tap a meme to send it into the mic (or hear it yourself when not live). ▶ = only you hear it. Long-press to rename or delete.", 12f, Ui.MUTED).apply {
            setLineSpacing(dpf(2), 1f)
        }, lpMW(12))
        soundGrid = GridLayout(this).apply { columnCount = 2 }
        content.addView(soundGrid, lpMW(8))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.BG); fitsSystemWindows = true; overScrollMode = View.OVER_SCROLL_NEVER
            addView(content)
        })

        Engine.listeners += onLive
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        Shizuku.addBinderDeadListener(onBinderDead)
        Shizuku.addRequestPermissionResultListener(onPerm)

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        refreshShizuku(); refreshTarget(); refreshLive(); refreshSounds()
    }

    override fun onResume() {
        super.onResume(); resumed = true
        if (::soundGrid.isInitialized) refreshSounds()   // Manage screen may have reordered / deleted
        refreshShizuku(); refreshLive()
        pollStatus()
    }

    private fun requestAudioCapture() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    override fun onPause() { super.onPause(); resumed = false }

    override fun onDestroy() {
        Engine.listeners -= onLive
        Shizuku.removeBinderReceivedListener(onBinder)
        Shizuku.removeBinderDeadListener(onBinderDead)
        Shizuku.removeRequestPermissionResultListener(onPerm)
        stopPreview()
        poll.shutdownNow()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- shizuku / target / live

    private fun refreshShizuku() {
        val st = Engine.shizukuState()
        val ok = st == Engine.ShizukuState.READY
        shizukuChip.text = if (ok) "●  Shizuku" else "●  Shizuku off"
        shizukuChip.setTextColor(if (ok) Ui.GREEN else Ui.AMBER)
        shizukuChip.background = Ui.rounded(if (ok) 0x1A2ED47A else 0x1AFFB020, dpf(14), if (ok) 0x552ED47A else 0x55FFB020, dp(1))
        shizukuCard.visibility = if (ok) View.GONE else View.VISIBLE
        when (st) {
            Engine.ShizukuState.NOT_RUNNING -> {
                shizukuText.text = "Shizuku isn't running. Open Shizuku and start it (Wireless debugging, or USB from a computer). It needs starting again after every reboot."
                shizukuBtn.text = "Open Shizuku"
                shizukuBtn.setOnClickListener {
                    packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let { startActivity(it) }
                        ?: toast("Shizuku is not installed")
                }
            }
            Engine.ShizukuState.NO_PERMISSION -> {
                shizukuText.text = "Shizuku is running, but MemeMic needs permission to use it."
                shizukuBtn.text = "Grant permission"
                shizukuBtn.setOnClickListener { Engine.requestPermission() }
            }
            Engine.ShizukuState.READY -> {}
        }
    }

    private fun refreshTarget() {
        val pkg = Prefs.target(this)
        val ai = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
        targetName.text = if (ai != null) Prefs.targetLabel(this) else "$pkg (not installed)"
        targetIcon.setImageDrawable(ai?.let { runCatching { packageManager.getApplicationIcon(it) }.getOrNull() })
    }

    private fun refreshLive() {
        if (Engine.live) {
            startBtn.text = "■   Stop"
            startBtn.background = Ui.pressable(Ui.rounded(0xFF2A1A1E.toInt(), dpf(29), Ui.RED, dp(2)), dpf(29))
            startBtn.setTextColor(Ui.RED)
        } else {
            startBtn.text = "▶   Start"
            startBtn.background = Ui.pressable(Ui.gradient(Ui.ACCENT1, Ui.ACCENT2, dpf(29), GradientDrawable.Orientation.LEFT_RIGHT), dpf(29))
            startBtn.setTextColor(Color.WHITE)
            setStatus(Ui.MUTED, "Not running", "Press Start, then turn on the mic / voice chat in ${Prefs.targetLabel(this)}.", false)
        }
        BoardService.refresh(this)
    }

    private fun setStatus(color: Int, title: String, detail: String, showMeter: Boolean) {
        statusDot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        statusTitle.text = title
        statusDetail.text = detail
        statusDetail.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
        meterRow.visibility = if (showMeter) View.VISIBLE else View.GONE
    }

    private fun toggleLive() {
        if (Engine.live) {
            Engine.stop(this); stopService(Intent(this, BoardService::class.java)); return
        }
        if (Engine.shizukuState() != Engine.ShizukuState.READY) {
            refreshShizuku(); toast(shizukuText.text.toString()); return
        }
        requestAudioCapture()
        return
        setStatus(Ui.AMBER, "Starting…", "", false)
        Engine.start(this, Prefs.target(this), Prefs.micGain(this) / 100f, Prefs.memeGain(this) / 100f, Prefs.echoCancel(this)) { err ->
            startBtn.isEnabled = true
            if (err != null) { setStatus(Ui.RED, "Couldn't start", err, false); return@start }
            startForegroundService(Intent(this, BoardService::class.java))
            if (Prefs.overlay(this) && !Settings.canDrawOverlays(this))
                toast("Floating panel is off: allow \"Display over other apps\" for MemeMic")
            refreshLive()
        }
    }

    private fun startLive(resultCode: Int, projectionData: Intent) {
        startBtn.isEnabled = false
        setStatus(Ui.AMBER, "Starting…", "", false)

        Engine.start(
            this,
            Prefs.target(this),
            Prefs.micGain(this) / 100f,
            Prefs.memeGain(this) / 100f,
            Prefs.echoCancel(this)
        ) { err ->
            startBtn.isEnabled = true

            if (err != null) {
                setStatus(Ui.RED, "Couldn't start", err, false)
                return@start
            }

            val serviceIntent = Intent(this, BoardService::class.java).apply {
                putExtra("with_projection", true)
                putExtra("result_code", resultCode)
                putExtra("projection_data", projectionData)
            }

        startForegroundService(serviceIntent)

            if (Prefs.overlay(this) && !Settings.canDrawOverlays(this)) {
                toast("Floating panel is off: allow \"Display over other apps\" for MemeMic")
            }

            refreshLive()
        }
    }

    private fun pollStatus() {
        if (!resumed) return
        poll.execute {
            val st = if (Engine.live) Engine.statusBlocking() else null
            main.post {
                if (Engine.live) showStatus(st)
                main.postDelayed({ pollStatus() }, if (Engine.live) 250 else 1000)
            }
        }
    }

    private fun showStatus(st: Map<String, String>?) {
        if (st == null) { setStatus(Ui.AMBER, "Connecting…", "", false); return }
        val app = Prefs.targetLabel(this)
        val extra = ArrayList<String>()
        if (st["mic"] != "true") extra += "⚠ Couldn't open your real mic: only memes will be heard."
        when (val e = st["echo"]) {
            null, "on" -> {}
            "off" -> extra += "Echo cancellation off: use headphones to avoid echo."
            else -> extra += "⚠ Echo cancellation $e. Use headphones to avoid echo."
        }
        st["error"]?.let { extra += it }
        when {
            st["targetRecording"] != "true" -> setStatus(Ui.AMBER, "Waiting for $app",
                (listOf("Turn on the mic / voice chat in $app. If it was already on, turn it off and on once.") + extra).joinToString("\n"), true)
            st["targetSilenced"] == "true" -> setStatus(Ui.RED, "$app is muted by Android",
                (listOf("Another app is using the mic. Close it and try again.") + extra).joinToString("\n"), true)
            else -> setStatus(Ui.GREEN, "Live: $app hears you" + if (st["echo"] == "on") "  ·  echo-free" else "", extra.joinToString("\n"), true)
        }
        val peak = (st["micLevel"]?.toIntOrNull() ?: 0).coerceAtLeast(1)
        meter.level = ((20 * log10(peak / 32768f) + 60) / 60f)
    }

    private fun pickTarget() {
        val d = dialog().setTitle("Loading apps…").show()
        bg.execute {
            val pm = packageManager
            val apps = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
                .filter { p ->
                    p.requestedPermissions?.contains(Manifest.permission.RECORD_AUDIO) == true &&
                        p.packageName != packageName &&
                        (p.applicationInfo?.uid ?: 0) >= 10000 &&
                        pm.getLaunchIntentForPackage(p.packageName) != null
                }
                .map { Triple(it.packageName, pm.getApplicationLabel(it.applicationInfo!!).toString(), runCatching { pm.getApplicationIcon(it.applicationInfo!!) }.getOrNull()) }
                .sortedBy { it.second.lowercase() }
            main.post {
                d.dismiss()
                val adapter = object : ArrayAdapter<Triple<String, String, Drawable?>>(this, 0, apps) {
                    override fun getView(pos: Int, convert: View?, parent: ViewGroup): View {
                        val a = apps[pos]
                        return LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(20), dp(10), dp(20), dp(10))
                            addView(ImageView(context).apply { setImageDrawable(a.third) }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
                            addView(Ui.label(context, a.second, 15f, Ui.TEXT, a.first == Prefs.target(this@MainActivity)))
                        }
                    }
                }
                dialog().setTitle("Which app should hear the memes?")
                    .setAdapter(adapter) { _, i ->
                        Prefs.setTarget(this, apps[i].first); refreshTarget(); refreshLive()
                        if (Engine.live) toast("Press Stop and Start again to switch apps")
                    }.show()
            }
        }
    }

    // ---------------------------------------------------------------- sounds

    private fun refreshSounds() {
        val sounds = SoundStore.listFavFirst(this)
        soundCount.text = sounds.size.toString()
        soundGrid.removeAllViews(); tiles.clear()
        val screenW = resources.displayMetrics.widthPixels
        val gap = dp(10)
        val w = (screenW - dp(36) - gap) / 2
        if (sounds.isEmpty()) {
            soundGrid.addView(Ui.label(this, "No memes yet.\nTap Download to grab some.", 14f, Ui.MUTED).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(28), 0, dp(28))
                background = Ui.rounded(Ui.SURFACE, dpf(18), Ui.STROKE, dp(1))
            }, GridLayout.LayoutParams().apply { width = screenW - dp(36); columnSpec = GridLayout.spec(0, 2) })
        }
        sounds.forEachIndexed { i, s ->
            val ms = SoundStore.durationMs(this, s)
            val tile = Ui.Tile(this, s.id, s.name, dpf(16), 14.5f, "%.1fs".format(ms / 1000f))
            tile.setOnClickListener { sendOrPreview(s, tile) }
            tile.setOnLongClickListener { soundMenu(s); true }
            // ▶ preview (only you hear it)
            tile.addView(Ui.label(this, "▶", 11f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                background = Ui.pressable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x40000000) }, dpf(14))
                setOnClickListener { previewSound(s); tile.playing(ms) }
            }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(6), dp(6)) })
            // ☆ / ★ favourite (favourites go to the top and become quick buttons in game)
            tile.addView(Ui.label(this, if (s.fav) "★" else "☆", 16f, if (s.fav) 0xFFFFD54A.toInt() else 0xCCFFFFFF.toInt(), true).apply {
                gravity = Gravity.CENTER
                background = Ui.pressable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x40000000) }, dpf(14))
                setOnClickListener {
                    val on = SoundStore.toggleFav(this@MainActivity, s.id)
                    toast(if (on) "★ Added to favourites" else "Removed from favourites")
                    refreshSounds()
                }
            }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.START).apply { setMargins(dp(6), dp(6), 0, 0) })
            tiles += tile
            soundGrid.addView(tile, GridLayout.LayoutParams().apply {
                width = w; height = dp(100)
                setMargins(0, 0, if (i % 2 == 0) gap else 0, gap)
            })
        }
        BoardService.refresh(this)
    }

    private fun sendOrPreview(s: SoundStore.Sound, tile: Ui.Tile) {
        val ms = SoundStore.durationMs(this, s)
        if (tile.isPlaying) { tile.stop(); stopPreview(); Engine.stopSound(s.id); return }
        if (!Engine.live) { previewSound(s); tile.playing(ms); return }
        Engine.play(this, s) { err -> if (err != null) toast(err) else tile.playing(ms) }
    }

    private fun stopAll() {
        Engine.stopSounds(); stopPreview()
        tiles.forEach { it.stop() }
    }

    private fun soundMenu(s: SoundStore.Sound) {
        dialog().setTitle(s.name).setItems(arrayOf("Rename", "Delete")) { _, i ->
            if (i == 0) {
                val et = EditText(this).apply { setText(s.name); setSingleLine(); setSelection(s.name.length) }
                dialog().setTitle("Rename").setView(FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et) })
                    .setPositiveButton("Save") { _, _ -> SoundStore.rename(this, s, et.text.toString().trim().ifEmpty { s.name }); refreshSounds() }
                    .setNegativeButton("Cancel", null).show()
            } else {
                dialog().setMessage("Delete \"${s.name}\"?")
                    .setPositiveButton("Delete") { _, _ -> SoundStore.delete(this, s); refreshSounds() }
                    .setNegativeButton("Cancel", null).show()
            }
        }.show()
    }

    private fun stopPreview() { runCatching { preview?.stop(); preview?.release() }; preview = null }

    /** Play a sound locally (only you hear it) */
    private fun previewSound(s: SoundStore.Sound) {
        stopPreview()
        bg.execute {
            val bytes = runCatching { SoundStore.pcmFile(this, s).readBytes() }.getOrNull() ?: return@execute
            val pcm = ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            main.post {
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(ShellService.SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(maxOf(pcm.size * 2, 4096))
                    .build()
                t.write(pcm, 0, pcm.size)
                t.play()
                preview = t
            }
        }
    }

    private fun importFiles() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }, REQ_IMPORT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CAPTURE) {
           if (resultCode == RESULT_OK && data != null) {
               startLive(resultCode, data)
           } else {
               startBtn.isEnabled = true
               toast("Izin audio ditolak")
           }
           return
        }
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.clipData?.let { c -> for (i in 0 until c.itemCount) uris += c.getItemAt(i).uri }
        if (uris.isEmpty()) data.data?.let { uris += it }
        val prog = dialog().setMessage("Importing…").setCancelable(false).show()
        bg.execute {
            var ok = 0; val errs = ArrayList<String>()
            for (u in uris) {
                val name = runCatching {
                    contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }.getOrNull()?.substringBeforeLast('.') ?: "Sound"
                runCatching { SoundStore.addUri(this, u, name) }.onSuccess { ok++ }.onFailure {
                    android.util.Log.e("MemeMic", "import failed: $u", it)
                    errs += "$name: ${it.message ?: it.javaClass.simpleName}"
                }
            }
            main.post {
                prog.dismiss(); refreshSounds()
                toast("Imported $ok sound(s)" + if (errs.isEmpty()) "" else "\nFailed: " + errs.joinToString("\n"))
            }
        }
    }

    // ---------------------------------------------------------------- record your own clip

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) recordDialog()
            else toast("MemeMic needs microphone access to record clips")
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun recordDialog() {
        if (Engine.live) { toast("Press Stop first: MemeMic is using the mic for the game right now"); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        val sr = ShellService.SR
        val maxSamples = sr * 30
        val buf = ShortArray(maxSamples)
        var len = 0
        val recording = java.util.concurrent.atomic.AtomicBoolean(true)

        val timer = Ui.label(this, "0:00.0", 44f, Ui.TEXT, true).apply { gravity = Gravity.CENTER }
        val meter = Ui.Meter(this)
        val hint = Ui.label(this, "Recording… speak now (max 30 s)", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        val name = EditText(this).apply {
            setSingleLine(); setHint("Clip name"); setText("My clip ${SoundStore.list(this@MainActivity).size + 1}")
            setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); visibility = View.GONE
        }
        val recBtn = Ui.label(this, "■", 26f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        val dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.RED) } }
        val pulse = Ui.pulse(dot)
        val after = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(18), dp(22), dp(10))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(10) })
                addView(timer)
            })
            addView(meter, LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(14) })
            addView(hint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(recBtn, LinearLayout.LayoutParams(dp(72), dp(72)).apply { topMargin = dp(18) })
            addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            addView(after, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        recBtn.background = Ui.pressable(GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.RED, Ui.ACCENT2)).apply { shape = GradientDrawable.OVAL }, dpf(36))

        val d = dialog().setTitle("Record a clip").setView(box).setCancelable(false).create()
        val rec = runCatching {
            val min = android.media.AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, sr / 5))
        }.getOrNull()
        if (rec == null || rec.state != android.media.AudioRecord.STATE_INITIALIZED) { rec?.release(); toast("Couldn't open the microphone"); return }

        fun finishRecording() { recording.set(false) }
        fun showSaveStep() {
            pulse.cancel(); dot.alpha = 0.4f
            val trimmed = SoundStore.trimSilence(buf.copyOf(len))
            if (trimmed.isEmpty()) { hint.text = "Didn't catch anything. Try again closer to the mic."; }
            else hint.text = "Got %.1f s (silence trimmed). Name it and save.".format(trimmed.size / sr.toFloat())
            timer.text = "%d:%04.1f".format(len / sr / 60, (len / sr.toFloat()) % 60)
            meter.level = 0f
            recBtn.visibility = View.GONE
            name.visibility = if (trimmed.isEmpty()) View.GONE else View.VISIBLE
            after.removeAllViews()
            fun chip(t: String, primary: Boolean, click: () -> Unit) = pill(t, primary, 42, click).apply { textSize = 13.5f; setPadding(dp(6), 0, dp(6), 0) }
            after.addView(chip("Discard", false) { stopPreview(); d.dismiss() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            if (trimmed.isNotEmpty()) {
                after.addView(chip("▶ Play", false) { playPcm(trimmed) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
                after.addView(chip("Save", true) {
                    stopPreview()
                    runCatching { SoundStore.addPcm(this, name.text.toString(), trimmed.copyOf()) }
                        .onSuccess { toast("Saved \"${it.name}\""); refreshSounds() }
                        .onFailure { toast("Couldn't save: ${it.message}") }
                    d.dismiss()
                }, LinearLayout.LayoutParams(0, -2, 1f))
            } else {
                after.addView(chip("Try again", true) { d.dismiss(); recordDialog() }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            after.visibility = View.VISIBLE
        }
        recBtn.setOnClickListener { finishRecording() }

        d.show()
        rec.startRecording()
        Thread {
            val frame = ShortArray(sr / 50)
            var lastUi = 0L
            while (recording.get() && len < maxSamples) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) continue
                val c = minOf(n, maxSamples - len)
                System.arraycopy(frame, 0, buf, len, c); len += c
                var peak = 1; for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(frame[i].toInt()))
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastUi > 60) {
                    lastUi = now
                    val l = len; val lv = ((20 * log10(peak / 32768f) + 60) / 60f)
                    main.post { timer.text = "%d:%04.1f".format(l / sr / 60, (l / sr.toFloat()) % 60); meter.level = lv }
                }
            }
            recording.set(false)
            runCatching { rec.stop() }; rec.release()
            main.post { showSaveStep() }
        }.start()
    }

    /** Play raw 48 kHz mono PCM locally */
    private fun playPcm(pcm: ShortArray) {
        stopPreview()
        preview = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(ShellService.SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(maxOf(pcm.size * 2, 4096)).build()
            .also { it.write(pcm, 0, pcm.size); it.play() }
    }

}
