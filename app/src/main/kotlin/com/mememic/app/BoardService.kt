package com.mememic.app

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioPlaybackCaptureConfiguration
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import android.os.Handler
import android.os.Looper

/**
 * Foreground service: keeps MemeMic's process (and so the Shizuku shell service) alive while
 * you're in the game, and shows the floating meme buttons.
 */
class BoardService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var playbackRecord: AudioRecord? = null
    private var playbackThread: Thread? = null
    private var projectionMode = false
    
    companion object {
        const val ACTION_STOP = "com.mememic.app.STOP"
        const val ACTION_REFRESH = "com.mememic.app.REFRESH"
        private const val CH = "board"
        private const val NID = 1

        fun refresh(ctx: Context) {
            if (Engine.live) ctx.startService(Intent(ctx, BoardService::class.java).setAction(ACTION_REFRESH))
        }
    }

    private var overlay: View? = null
    private val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private val onLive: () -> Unit = { if (!Engine.live) stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Engine.listeners += onLive
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Engine.stop(this); stopSelf(); return START_NOT_STICKY
        }
        if (intent?.getBooleanExtra("with_projection", false) == true) {
            projectionMode = true
        }

        startForegroundCompat(projectionMode)

        if (projectionMode && mediaProjection == null) {
            startPlaybackCapture(intent)
        }
        if (!Engine.live) { stopSelf(); return START_NOT_STICKY }
        showOrHideOverlay()
        return START_NOT_STICKY
    }

    private fun startPlaybackCapture(intent: Intent?) {
        val resultCode = intent?.getIntExtra("result_code", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("projection_data") ?: return

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        mediaProjection = runCatching {
        manager.getMediaProjection(resultCode, data)
        }.getOrElse {
            android.util.Log.e("MemeMic", "MediaProjection failed", it)
            return
        }

        val projection = mediaProjection ?: return

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                playbackThread?.interrupt()
                playbackThread = null

                runCatching {
                    playbackRecord?.stop()
                    playbackRecord?.release()
                }
                playbackRecord = null
                mediaProjection = null
            }
        }, Handler(Looper.getMainLooper()))

        try {
           val config = AudioPlaybackCaptureConfiguration.Builder(projection)
               .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
               .build()

           val format = AudioFormat.Builder()
               .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
               .setSampleRate(ShellService.SR)
               .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
               .build()

           val bufferSize = AudioRecord.getMinBufferSize(
               ShellService.SR,
               AudioFormat.CHANNEL_IN_MONO,
               AudioFormat.ENCODING_PCM_16BIT
        )

        if (bufferSize <= 0) {
            throw IllegalStateException("Invalid audio buffer size: $bufferSize")
        }

        val record = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(bufferSize, 4096))
            .setAudioPlaybackCaptureConfig(config)
            .build()

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord initialization failed")
        }

        playbackRecord = record
        record.startRecording()

        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IllegalStateException("Audio playback capture did not start")
        }

        playbackThread = Thread {
            val buffer = ShortArray(ShellService.FRAME)

            while (!Thread.currentThread().isInterrupted) {
                val count = record.read(buffer, 0, buffer.size)

                if (count > 0) {
                    Engine.sendLiveAudio(buffer.copyOf(count))
                } else {
                    break
                }
            }
        }.apply {
            name = "MemeMicPlaybackCapture"
            start()
        }

        } catch (e: Exception) {
            android.util.Log.e("MemeMic", "Playback capture failed", e)

            playbackThread?.interrupt()
            playbackThread = null

            runCatching {
                playbackRecord?.stop()
                playbackRecord?.release()
            }

            playbackRecord = null

            runCatching { projection.stop() }
            mediaProjection = null
        }
    }
    
    /** Rotation (e.g. MemeMic's portrait screen -> landscape game): rebuild so sizes and positions fit */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (overlay == null) return
        val listWasOpen = panelView != null
        showOrHideOverlay()
        if (listWasOpen) showPanel()
    }

    override fun onDestroy() {
        Engine.listeners -= onLive
        removeOverlay()
        playbackThread?.interrupt()
        playbackThread = null

        runCatching {
            playbackRecord?.stop()
            playbackRecord?.release()
        }
        playbackRecord = null

        projectionMode = false
        mediaProjection?.stop()
        mediaProjection = null
        super.onDestroy()
    }

    private fun startForegroundCompat(withProjection: Boolean = false) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Soundboard running", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, BoardService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val target = Prefs.targetLabel(this)
        val n = Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("MemeMic is live")
            .setContentText("Sending your mic + memes to $target")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
           val type = if (withProjection)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
           else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
           startForeground(NID, n, type)
         } else {
           startForeground(NID, n)
        }
    }

    // ---------------------------------------------------------------- floating buttons
    // Two separate overlay windows: the draggable bubble, and the sound panel that opens beside it.
    // (One shared WRAP_CONTENT window didn't grow when the panel opened on some ROMs, which squeezed the panel.)

    private var panelView: View? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var bubbleCore: View? = null
    private var bubblePulse: android.animation.ObjectAnimator? = null
    private var playingUntil = 0L
    private val rows = ArrayList<Ui.Row>()
    private var quickView: View? = null
    private var quickLp: WindowManager.LayoutParams? = null
    private val quickRows = ArrayList<Ui.Row>()
    /** You closed the quick buttons with the bubble: keep them closed until the next Start */
    private var quickDismissed = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun overlayLp(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private val portrait get() = resources.displayMetrics.heightPixels > resources.displayMetrics.widthPixels
    /** Panel / quick-button scale: the size setting, a bit smaller in portrait (the screen is narrow and tall) */
    private fun scale() = Prefs.panelScale(this) * (if (portrait) 0.85f else 1f)

    private val BUBBLE = 54
    private val BUBBLE_WIN = 66   // a bit bigger than the bubble so its glow isn't clipped

    private fun showOrHideOverlay() {
        removeOverlay()
        if (!Prefs.overlay(this) || !Settings.canDrawOverlays(this)) return
        val win = android.widget.FrameLayout(this)
        val core = android.widget.FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.ACCENT1, Ui.ACCENT2)).apply {
                shape = GradientDrawable.OVAL; setStroke(dp(2), 0x55FFFFFF)
            }
            elevation = dp(6).toFloat()
            addView(Ui.MicIcon(this@BoardService), android.widget.FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
            alpha = 0.9f
        }
        win.addView(core, android.widget.FrameLayout.LayoutParams(dp(BUBBLE), dp(BUBBLE), Gravity.CENTER))
        bubbleCore = core
        val dm = resources.displayMetrics
        val lp = overlayLp(dp(BUBBLE_WIN), dp(BUBBLE_WIN)).apply {
            x = Prefs.bubbleX(this@BoardService).coerceIn(0, maxOf(0, dm.widthPixels - dp(BUBBLE_WIN)))
            y = Prefs.bubbleY(this@BoardService).coerceIn(0, maxOf(0, dm.heightPixels - dp(BUBBLE_WIN)))
        }
        win.setOnTouchListener(DragTap(lp, win, onLong = {
            stopAll()
            win.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            Toast.makeText(this, "Stopped", Toast.LENGTH_SHORT).show()
        }) {
            when {
                panelView != null -> hidePanel()
                quickView != null -> { quickDismissed = true; hideQuick() }
                else -> showPanel()
            }
        })
        runCatching { wm.addView(win, lp); overlay = win; bubbleLp = lp }
            .onFailure { Toast.makeText(this, "Couldn't show floating buttons: ${it.message}", Toast.LENGTH_LONG).show() }
        showQuick()
    }

    /** One tap on a meme: play it, or stop it if it's already playing. Shared by the panel and quick buttons. */
    private fun fire(s: SoundStore.Sound, r: Ui.Row) {
        if (r.isPlaying) { r.stop(); Engine.stopSound(s.id); return }
        val ms = SoundStore.durationMs(this, s)
        Engine.play(this, s) { err ->
            if (err != null) Toast.makeText(this, err, Toast.LENGTH_SHORT).show()
            else { r.playing(ms); markPlaying(ms) }
        }
    }

    // ---- quick buttons: favourites (max 6) as small buttons under the bubble, always visible

    private fun showQuick() {
        hideQuick()
        if (!Prefs.quickSlots(this) || panelView != null || quickDismissed) return
        val favs = SoundStore.list(this).filter { it.fav }.take(6)
        if (favs.isEmpty()) return
        val k = scale()
        fun sdp(v: Int) = dp((v * k).toInt())
        val w = sdp(104); val h = sdp(30); val gap = sdp(4)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (s in favs) {
            val r = Ui.Row(this, s.id, s.name, SoundStore.durationMs(this, s), k * 0.92f, fav = false, compact = true)
            r.alpha = 0.92f
            r.setOnClickListener { fire(s, r) }
            quickRows += r
            col.addView(r, LinearLayout.LayoutParams(w, h).apply { bottomMargin = gap })
        }
        val lp = overlayLp(w, favs.size * (h + gap))
        quickLp = lp
        placeQuick()
        runCatching { wm.addView(col, lp); quickView = col }
    }

    /** Keep the quick buttons centred under the bubble (or above it near the bottom of the screen) */
    private fun placeQuick() {
        val lp = quickLp ?: return; val b = bubbleLp ?: return
        val screenW = resources.displayMetrics.widthPixels; val screenH = resources.displayMetrics.heightPixels
        lp.x = (b.x + dp(BUBBLE_WIN) / 2 - lp.width / 2).coerceIn(0, maxOf(0, screenW - lp.width))
        lp.y = if (b.y + dp(BUBBLE_WIN) + lp.height <= screenH) b.y + dp(BUBBLE_WIN) else maxOf(0, b.y - lp.height)
        quickView?.let { runCatching { wm.updateViewLayout(it, lp) } }
    }

    private fun hideQuick() {
        quickRows.forEach { it.stop() }; quickRows.clear()
        quickView?.let { runCatching { wm.removeView(it) } }
        quickView = null; quickLp = null
    }

    private fun removeOverlay() {
        hidePanel()
        hideQuick()
        bubblePulse?.cancel(); bubblePulse = null
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null; bubbleCore = null
    }

    private fun hidePanel() {
        rows.forEach { it.stop() }; rows.clear()
        panelView?.let { runCatching { wm.removeView(it) } }
        panelView = null
        bubbleCore?.alpha = 0.9f
    }

    /** Bubble breathes while a meme is playing */
    private fun markPlaying(ms: Long) {
        playingUntil = maxOf(playingUntil, android.os.SystemClock.uptimeMillis() + ms)
        val core = bubbleCore ?: return
        if (bubblePulse == null) bubblePulse = android.animation.ObjectAnimator.ofPropertyValuesHolder(core,
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.12f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.12f)).apply {
            duration = 380; repeatCount = android.animation.ValueAnimator.INFINITE; repeatMode = android.animation.ValueAnimator.REVERSE; start()
        }
        handler.removeCallbacks(stopPulse)
        handler.postAtTime(stopPulse, playingUntil)
    }
    private val stopPulse = Runnable {
        bubblePulse?.cancel(); bubblePulse = null
        bubbleCore?.scaleX = 1f; bubbleCore?.scaleY = 1f
    }

    private fun stopAll() {
        Engine.stopSounds()
        rows.forEach { it.stop() }
        quickRows.forEach { it.stop() }
        playingUntil = 0; handler.removeCallbacks(stopPulse); stopPulse.run()
    }

    private fun showPanel() {
        hidePanel()
        if (quickView != null) quickDismissed = true
        hideQuick()
        val blp = bubbleLp ?: return
        val sounds = SoundStore.listFavFirst(this)
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels; val screenH = dm.heightPixels
        val margin = dp(8)

        // Panel size setting: Small / Medium / Large
        val k = scale()
        fun sdp(v: Int) = dp((v * k).toInt())
        val panelW = sdp(178); val rowH = sdp(38); val gap = sdp(5); val pad = sdp(7); val headH = sdp(28)
        val rightRoom = screenW - (blp.x + dp(BUBBLE_WIN))
        val leftRoom = blp.x
        val onRight = rightRoom >= leftRoom

        // header: ● LIVE            [■ Stop] [✕]
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.GREEN) } }
        header.addView(dot, LinearLayout.LayoutParams(sdp(7), sdp(7)).apply { marginStart = sdp(3); marginEnd = sdp(5) })
        Ui.pulse(dot)
        // LIVE keeps its natural width; the hint takes what's left and never wraps
        header.addView(Ui.label(this, "LIVE", 10f * k, Ui.GREEN, true).apply { maxLines = 1 },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = sdp(6) })
        header.addView(Ui.label(this, "hold bubble to stop", 8.5f * k, Ui.MUTED).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val close = Ui.label(this, "✕", 11f * k, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = Ui.pressable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.SURFACE2) }, headH / 2f)
            setOnClickListener { hidePanel() }
        }
        val dice = Ui.label(this, "🎲", 12f * k, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = Ui.pressable(GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.ACCENT1, Ui.ACCENT2)).apply { shape = GradientDrawable.OVAL }, headH / 2f)
            setOnClickListener {
                val idle = rows.filter { !it.isPlaying }
                val r = (idle.ifEmpty { rows }).randomOrNull() ?: return@setOnClickListener
                sounds.firstOrNull { it.id == r.id }?.let { fire(it, r) }
            }
        }
        header.addView(dice, LinearLayout.LayoutParams(headH, headH).apply { marginStart = sdp(5) })
        header.addView(close, LinearLayout.LayoutParams(headH, headH).apply { marginStart = sdp(5) })

        // the list: one row per meme; tap = play, tap a playing row = stop it
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (sounds.isEmpty()) list.addView(Ui.label(this, "No memes yet.\nAdd some in MemeMic.", 11.5f * k, Ui.MUTED).apply {
            gravity = Gravity.CENTER; setPadding(0, sdp(10), 0, sdp(10))
        })
        for (s in sounds) {
            val ms = SoundStore.durationMs(this, s)
            val r = Ui.Row(this, s.id, s.name, ms, k, fav = s.fav)
            r.setOnClickListener { fire(s, r) }
            rows += r
            list.addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH).apply { bottomMargin = gap })
        }

        val wantH = pad * 2 + headH + sdp(7) + maxOf(1, sounds.size) * (rowH + gap)
        // never cover more than ~half the screen height in landscape, about a third in portrait
        val panelH = minOf(wantH, (screenH * (if (portrait) 0.35f else 0.55f)).toInt())

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = Ui.rounded(0xE6121419.toInt(), sdp(16).toFloat(), 0x26FFFFFF, dp(1))
            addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, headH))
            addView(ScrollView(this@BoardService).apply {
                addView(list); isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(sdp(18))
                isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = sdp(7) })
            alpha = 0f; translationX = if (onRight) -sdp(10).toFloat() else sdp(10).toFloat()
        }
        val lp = overlayLp(panelW, panelH).apply {
            x = if (onRight) blp.x + dp(BUBBLE_WIN) + margin / 2 else (blp.x - margin / 2 - panelW).coerceAtLeast(margin)
            y = (blp.y).coerceIn(margin, maxOf(margin, screenH - panelH - margin))
        }
        runCatching { wm.addView(panel, lp); panelView = panel; bubbleCore?.alpha = 1f }
            .onFailure { Toast.makeText(this, "Couldn't open the sound panel: ${it.message}", Toast.LENGTH_LONG).show() }
        panel.animate().alpha(1f).translationX(0f).setDuration(150).start()
    }

    /** Drag the bubble around; a short tap without movement toggles the panel */
    private inner class DragTap(
        private val lp: WindowManager.LayoutParams, private val view: View,
        private val onLong: (() -> Unit)? = null, private val onTap: () -> Unit
    ) : View.OnTouchListener {
        private var sx = 0f; private var sy = 0f; private var ox = 0; private var oy = 0; private var moved = false
        private var longFired = false
        private val longPress = Runnable { if (!moved) { longFired = true; onLong?.invoke() } }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false; longFired = false
                    if (onLong != null) handler.postDelayed(longPress, 550)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) { if (!moved) { hidePanel(); handler.removeCallbacks(longPress) }; moved = true }
                    if (moved) { lp.x = ox + dx.toInt(); lp.y = oy + dy.toInt(); runCatching { wm.updateViewLayout(view, lp) }; placeQuick() }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (longFired) return true
                    if (!moved) onTap() else Prefs.setBubble(this@BoardService, lp.x, lp.y)
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            return true
        }
    }
}
