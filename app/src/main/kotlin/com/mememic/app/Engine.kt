package com.mememic.app

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * App side: connects to [ShellService] through Shizuku and sends it commands.
 * All binder calls run on [io]; callbacks come back on the main thread.
 */
object Engine {
    private const val TAG = "MemeMic"
    private const val PERM_REQ = 4242

    enum class ShizukuState { NOT_RUNNING, NO_PERMISSION, READY }

    val io = Executors.newSingleThreadExecutor { Thread(it, "mememic-io") }
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var binder: IBinder? = null
    private val waiting = ArrayList<(String?) -> Unit>()
    @Volatile var live = false
        private set

    /** Notified (main thread) when live state changes */
    val listeners = ArrayList<() -> Unit>()

    fun shizukuState(): ShizukuState = when {
        !Shizuku.pingBinder() -> ShizukuState.NOT_RUNNING
        Shizuku.isPreV11() -> ShizukuState.NOT_RUNNING
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuState.NO_PERMISSION
        else -> ShizukuState.READY
    }

    fun requestPermission() {
        runCatching { Shizuku.requestPermission(PERM_REQ) }
    }

    private fun args(ctx: Context) = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, ShellService::class.java.name))
        .daemon(false)                 // dies with the app: never leaves the mic hijacked
        .processNameSuffix("shell")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binder = service
            flush(if (service?.pingBinder() == true) null else "Shell service is not responding")
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
            setLive(false)
        }
    }

    private fun flush(err: String?) {
        val l = synchronized(waiting) { ArrayList(waiting).also { waiting.clear() } }
        l.forEach { cb -> io.execute { cb(err) } }
    }

    /** Make sure the shell service is running; [then] runs on [io] with an error or null */
    private fun ensureBound(ctx: Context, then: (String?) -> Unit) {
        if (binder?.pingBinder() == true) { io.execute { then(null) }; return }
        when (shizukuState()) {
            ShizukuState.NOT_RUNNING -> { io.execute { then("Shizuku is not running. Open the Shizuku app and start it.") }; return }
            ShizukuState.NO_PERMISSION -> { io.execute { then("MemeMic doesn't have Shizuku permission yet.") }; return }
            else -> {}
        }
        val first = synchronized(waiting) { waiting += then; waiting.size == 1 }
        if (!first) return
        main.post {
            runCatching { Shizuku.bindUserService(args(ctx.applicationContext), conn) }
                .onFailure { flush("Could not start the shell service: ${it.message}") }
        }
        // don't hang forever if Shizuku never calls back
        main.postDelayed({ if (binder == null) flush("Timed out starting the shell service (restart Shizuku and try again)") }, 15000)
    }

    private inline fun <T> call(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
        val b = binder ?: throw IllegalStateException("not connected")
        val d = Parcel.obtain(); val r = Parcel.obtain()
        try {
            write(d)
            b.transact(code, d, r, 0)
            return read(r)
        } finally { d.recycle(); r.recycle() }
    }

    private fun setLive(v: Boolean) {
        if (live == v) return
        live = v
        main.post { listeners.toList().forEach { it() } }
    }

    // ---------------------------------------------------------------- commands

    /** Start injecting into [targetPkg]. Callback (main thread) gets an error message or null. */
    fun start(ctx: Context, targetPkg: String, micGain: Float, memeGain: Float, echoCancel: Boolean, done: (String?) -> Unit) {
        val uid = runCatching { ctx.packageManager.getApplicationInfo(targetPkg, 0).uid }.getOrNull()
        if (uid == null) { done("$targetPkg is not installed"); return }
        ensureBound(ctx) { err ->
            val res = err ?: runCatching {
                call(ShellService.TX_START, { it.writeInt(uid); it.writeFloat(micGain); it.writeFloat(memeGain); it.writeInt(if (echoCancel) 1 else 0) }) { it.readString() }
                    ?.takeIf { it.isNotEmpty() }
            }.getOrElse { "Shell service error: ${it.message}" }
            setLive(res == null)
            main.post { done(res) }
        }
    }

    fun stop(ctx: Context) {
        io.execute {
            runCatching { if (binder != null) call(ShellService.TX_STOP, {}) { it.readInt() } }
            setLive(false)
            // unbind + kill the shell process: real mic goes back to normal for sure
            main.post { runCatching { Shizuku.unbindUserService(args(ctx.applicationContext), conn, true) }; binder = null }
        }
    }

    fun setGains(mic: Float, meme: Float) {
        io.execute { runCatching { if (binder != null) call(ShellService.TX_GAINS, { it.writeFloat(mic); it.writeFloat(meme) }) { it.readInt() } } }
    }

    /** Send a sound into the mic. [done] (main thread) gets an error message or null. */
    fun play(ctx: Context, sound: SoundStore.Sound, done: ((String?) -> Unit)? = null) {
        if (!live) { done?.invoke("Press Start first"); return }
        io.execute {
            val err = runCatching {
                val pcm = SoundStore.pcmFile(ctx, sound)
                val samples = (pcm.length() / 2).toInt()
                val has = call(ShellService.TX_HAS, { it.writeString(sound.id); it.writeInt(samples) }) { it.readInt() } == 1
                if (!has) {
                    // upload in 256 KB chunks (binder transactions are limited to ~1 MB)
                    val bytes = pcm.readBytes()
                    val chunk = 256 * 1024
                    var off = 0
                    while (off < bytes.size) {
                        val end = minOf(bytes.size, off + chunk)
                        val part = bytes.copyOfRange(off, end)
                        val so = off / 2
                        call(ShellService.TX_UPLOAD, { it.writeString(sound.id); it.writeInt(so); it.writeInt(samples); it.writeByteArray(part) }) { it.readInt() }
                        off = end
                    }
                }
                val ok = call(ShellService.TX_PLAY, { it.writeString(sound.id) }) { it.readInt() } == 1
                if (ok) monitor(ctx, sound)
                if (ok) null else "Sound didn't load"
            }.getOrElse { "Couldn't play: ${it.message}" }
            if (done != null) main.post { done(err) }
        }
    }

    fun sendLiveAudio(pcm: ShortArray) {
        if (!live) return
        io.execute {
            runCatching {
                val bytes = ByteBuffer.allocate(pcm.size * 2)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer()
                bytes.put(pcm)
                val data = ByteArray(pcm.size * 2)
                ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer().put(pcm)
                call(ShellService.TX_LIVE_AUDIO, {
                    it.writeByteArray(data)
                }) { it.readInt() }
            }
        }
    }

    // ---------------------------------------------------------------- hear it yourself

    private val monitors = ArrayList<Pair<String, android.media.AudioTrack>>()

    /** Also play the meme quietly on this phone, at the "Memes in your ear" volume (0 = off). Runs on [io]. */
    private fun monitor(ctx: Context, sound: SoundStore.Sound) {
        val vol = Prefs.monitorVol(ctx) / 100f
        if (vol <= 0f) return
        runCatching {
            val bytes = SoundStore.pcmFile(ctx, sound).readBytes()
            val pcm = ShortArray(bytes.size / 2)
            java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
            val t = android.media.AudioTrack.Builder()
                .setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_GAME)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(ShellService.SR)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(maxOf(pcm.size * 2, 4096))
                .build()
            t.write(pcm, 0, pcm.size)
            t.setVolume(vol)
            t.play()
            val entry = sound.id to t
            synchronized(monitors) { monitors += entry }
            val ms = pcm.size * 1000L / ShellService.SR
            main.postDelayed({ if (synchronized(monitors) { monitors.remove(entry) }) runCatching { t.release() } }, ms + 500)
        }.onFailure { Log.w(TAG, "monitor playback failed", it) }
    }

    /** Stop local "in your ear" playback: all, or only [id]. Immediate (pause + flush, then release). */
    private fun stopMonitors(id: String? = null) {
        val l = synchronized(monitors) {
            val pick = monitors.filter { id == null || it.first == id }
            monitors.removeAll(pick.toSet()); pick
        }
        l.forEach { (_, t) -> runCatching { t.pause(); t.flush(); t.stop() }; runCatching { t.release() } }
    }

    /** Stop one meme (tap a playing meme again) */
    fun stopSound(id: String) {
        stopMonitors(id)
        io.execute { runCatching { if (binder != null) call(ShellService.TX_STOP_ID, { it.writeString(id) }) { it.readInt() } }
            .onFailure { Log.w(TAG, "stopSound failed", it) } }
    }

    fun stopSounds() {
        stopMonitors()
        io.execute { runCatching { if (binder != null) call(ShellService.TX_STOP_SOUNDS, {}) { it.readInt() } } }
    }

    /** Status map from the shell service, or null if not connected. Call on a background thread. */
    fun statusBlocking(): Map<String, String>? = runCatching {
        if (binder?.pingBinder() != true) return null
        val s = call(ShellService.TX_STATUS, {}) { it.readString() } ?: return null
        s.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
    }.getOrNull()
}
