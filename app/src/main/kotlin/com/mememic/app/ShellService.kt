package com.mememic.app

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.Parcel
import android.os.Process
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

/**
 * Runs in a separate process as the shell user (uid 2000), started by Shizuku as a "user service".
 * The shell user has MODIFY_AUDIO_ROUTING, which lets it register a dynamic AudioPolicy:
 *
 *   1. AudioMixingRule: role INJECTOR, match the target app's uid
 *   2. AudioMix: ROUTE_FLAG_LOOP_BACK, 48 kHz / 16-bit / stereo
 *   3. AudioManager.registerAudioPolicy(policy)
 *   4. AudioPolicy.createAudioTrackSource(mix) -> whatever we write to this AudioTrack is what the
 *      target app records as its "microphone".
 *
 * We record the real microphone ourselves (as shell), add the meme sounds on top and write the mix
 * into that track. Nothing is played through the speaker, so the game's echo cancellation can't
 * remove the memes.
 *
 * The app talks to this service with plain Binder transactions (codes below); no AIDL needed.
 */
class ShellService(base: Context) : Binder() {

    companion object {
        const val TAG = "MemeMicShell"
        const val SR = 48000
        const val FRAME = SR / 50                 // 20 ms
        const val TX_START = FIRST_CALL_TRANSACTION + 1
        const val TX_STOP = FIRST_CALL_TRANSACTION + 2
        const val TX_HAS = FIRST_CALL_TRANSACTION + 3
        const val TX_UPLOAD = FIRST_CALL_TRANSACTION + 4
        const val TX_PLAY = FIRST_CALL_TRANSACTION + 5
        const val TX_STOP_SOUNDS = FIRST_CALL_TRANSACTION + 6
        const val TX_GAINS = FIRST_CALL_TRANSACTION + 7
        const val TX_STATUS = FIRST_CALL_TRANSACTION + 8
        const val TX_STOP_ID = FIRST_CALL_TRANSACTION + 9
        const val TX_LIVE_AUDIO = FIRST_CALL_TRANSACTION + 10
        /** Shizuku's own "destroy" transaction for user services */
        const val TX_DESTROY = 16777115
    }

    /** Context that identifies as com.android.shell, so recording/routing permission checks match uid 2000 */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        private val isShell = Process.myUid() == 2000
        override fun getPackageName(): String = if (isShell) "com.android.shell" else super.getPackageName()
        override fun getOpPackageName(): String = if (isShell) "com.android.shell" else super.getOpPackageName()
        override fun getAttributionSource(): AttributionSource {
            if (!isShell || Build.VERSION.SDK_INT < 31) return super.getAttributionSource()
            return AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build()
        }
        override fun getApplicationContext(): Context = this
    }

    private val appCtx = base
    private val ctx: Context = ShellContext(base)
    private val am: AudioManager by lazy {
        runCatching { AudioManager::class.java.getConstructor(Context::class.java).newInstance(ctx) }
            .getOrElse { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    }

    // ---------------------------------------------------------------- state
    private var policy: Any? = null
    private var track: AudioTrack? = null
    private var rec: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var targetUid = -1
    @Volatile private var micGain = 1f
    @Volatile private var memeGain = 1f
    @Volatile private var lastError = ""
    @Volatile private var micPeak = 0
    @Volatile private var framesWritten = 0L

    // Echo cancellation: record the real mic as VOICE_COMMUNICATION (the "call" path, with the phone's
    // echo canceller) so teammates' voices coming out of the speaker aren't sent back to them.
    @Volatile private var echoWanted = true
    @Volatile private var echoState = "off"
    @Volatile private var micSource = MediaRecorder.AudioSource.MIC
    private var aec: android.media.audiofx.AcousticEchoCanceler? = null
    private var ns: android.media.audiofx.NoiseSuppressor? = null
    private var silencedChecks = 0

    /** Uploaded sounds: id -> 48 kHz mono PCM */
    private val clips = HashMap<String, ShortArray>()
    private val uploading = HashMap<String, ShortArray>()

    /** Sounds currently playing (several can overlap) */
    private class Voice(val id: String, val data: ShortArray) { var pos = 0 }
    private val voices = ArrayList<Voice>()
    private val liveAudioLock = Any()
    private val liveAudioQueue = java.util.ArrayDeque<ShortArray>()
    private var liveAudioCurrent = ShortArray(0)
    private var liveAudioPos = 0

    init {
        // Our reflection targets are @SystemApi; lift hidden-API checks for this process (no-op if already off)
        runCatching {
            val vm = Class.forName("dalvik.system.VMRuntime")
            val rt = vm.getMethod("getRuntime").invoke(null)
            vm.getMethod("setHiddenApiExemptions", Array<String>::class.java).invoke(rt, arrayOf("L"))
        }
    }

    // ---------------------------------------------------------------- binder

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == TX_DESTROY) {
            stop("destroy"); Process.killProcess(Process.myPid()); return true
        }
        if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
        // Only our own app (and shell/root) may drive this service
        val caller = getCallingUid()
        if (caller != appCtx.applicationInfo.uid && caller != 2000 && caller != 0) {
            throw SecurityException("uid $caller is not allowed")
        }
        // Clear the caller identity: AudioPolicy checks MODIFY_AUDIO_ROUTING against the *calling* uid,
        // and our app's uid doesn't have it, shell does.
        val ident = clearCallingIdentity()
        try {
            when (code) {
                TX_LIVE_AUDIO -> {
                    val pcm = data.createByteArray() ?: ByteArray(0)
                    val shorts = ByteBuffer.wrap(pcm)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                    val chunk = ShortArray(shorts.remaining())
                    shorts.get(chunk)

                    synchronized(liveAudioLock) {
                        while (liveAudioQueue.size >= 50) {
                            liveAudioQueue.removeFirst()
                        }
                        if (chunk.isNotEmpty()) {
                            liveAudioQueue.addLast(chunk)
                        } 
                    }

                    reply?.writeInt(0)
                }
                TX_START -> {
                    val uid = data.readInt(); val mg = data.readFloat(); val sg = data.readFloat()
                    echoWanted = if (data.dataAvail() >= 4) data.readInt() != 0 else true
                    micGain = mg; memeGain = sg
                    reply?.writeString(start(uid) ?: "")
                }
                TX_STOP -> { stop("app asked"); reply?.writeInt(0) }
                TX_HAS -> {
                    val id = data.readString() ?: ""; val len = data.readInt()
                    reply?.writeInt(if (synchronized(clips) { clips[id]?.size == len }) 1 else 0)
                }
                TX_UPLOAD -> {
                    val id = data.readString() ?: ""
                    val offset = data.readInt(); val total = data.readInt()
                    val bytes = data.createByteArray() ?: ByteArray(0)
                    upload(id, offset, total, bytes)
                    reply?.writeInt(0)
                }
                TX_PLAY -> {
                    val id = data.readString() ?: ""
                    val clip = synchronized(clips) { clips[id] }
                    if (clip != null) synchronized(voices) { voices += Voice(id, clip) }
                    reply?.writeInt(if (clip != null) 1 else 0)
                }
                TX_STOP_SOUNDS -> {
                    synchronized(voices) { voices.clear() }
                    reply?.writeInt(0)
                }
                TX_STOP_ID -> {
                    val id = data.readString() ?: ""
                    val n = synchronized(voices) { val b = voices.size; voices.removeAll { it.id == id }; b - voices.size }
                    reply?.writeInt(n)
                }
                TX_GAINS -> { micGain = data.readFloat(); memeGain = data.readFloat(); reply?.writeInt(0) }
                TX_STATUS -> reply?.writeString(status())
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        } catch (t: Throwable) {
            Log.e(TAG, "transaction $code failed", t)
            throw t
        } finally {
            restoreCallingIdentity(ident)
        }
    }

    private fun upload(id: String, offset: Int, total: Int, bytes: ByteArray) {
        synchronized(clips) {
            if (offset == 0) uploading[id] = ShortArray(total)
            val buf = uploading[id] ?: return
            val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val n = minOf(sb.remaining(), total - offset)
            sb.get(buf, offset, n)
            if (offset + n >= total) {
                clips[id] = buf; uploading.remove(id)
                // keep memory bounded: at most 40 cached clips
                if (clips.size > 40) clips.keys.firstOrNull { it != id }?.let { clips.remove(it) }
            }
        }
    }

    // ---------------------------------------------------------------- start / stop

    @Synchronized
    private fun start(uid: Int): String? {
        stop("restart")
        if (uid < Process.FIRST_APPLICATION_UID) return "That app is a system app; only normal apps (games, Discord, WhatsApp…) can be used."
        if (ctx.checkPermission("android.permission.MODIFY_AUDIO_ROUTING", Process.myPid(), Process.myUid()) != 0)
            return "This phone's shell user doesn't have MODIFY_AUDIO_ROUTING, so mic injection is not possible."
        lastError = ""
        try {
            registerPolicy(uid)
            val t = track ?: return "Could not create the injection track"
            t.play()
            silencedChecks = 0
            echoState = "off"
            if (echoWanted) {
                rec = openMic(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                if (rec == null) echoState = "not available (couldn't open the call mic)"
            }
            if (rec == null) rec = openMic(MediaRecorder.AudioSource.MIC)
            if (rec == null) Log.w(TAG, "real mic unavailable: memes only")
            targetUid = uid
            running = true
            worker = Thread(::loop, "mememic-mixer").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
            return null
        } catch (t: Throwable) {
            Log.e(TAG, "start failed", t)
            val e = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            stop("start failed")
            return "Start failed: $lastError"
        }
    }

    @Synchronized
    private fun stop(why: String) {
        if (policy == null && worker == null && rec == null && track == null) return
        running = false
        runCatching { rec?.stop() }
        runCatching { track?.pause(); track?.flush() }
        runCatching { worker?.join(800) }
        worker = null
        closeMic()
        runCatching { track?.release() }; track = null
        policy?.let { p ->
            runCatching {
                val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
                AudioManager::class.java.getMethod("unregisterAudioPolicy", polCls).invoke(am, p)
            }.onFailure { Log.w(TAG, "unregister failed", it) }
        }
        policy = null
        targetUid = -1
        synchronized(voices) { voices.clear() }
        synchronized(liveAudioLock) {
            liveAudioQueue.clear()
            liveAudioCurrent = ShortArray(0)
            liveAudioPos = 0
        }
    }

    /** Steps 1–4 from the class comment, via reflection (these are @SystemApi). */
    private fun registerPolicy(uid: Int) {
        val ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val ruleB = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
        val mixB = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
        val polB = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
        val I = Integer.TYPE

        val rb = ruleB.getConstructor().newInstance()
        // Android 12+: setTargetMixRole(MIX_ROLE_INJECTOR); older: setTargetMixType(MIX_TYPE_RECORDERS)
        val roleOk = runCatching {
            ruleB.getMethod("setTargetMixRole", I).invoke(rb, ruleCls.getField("MIX_ROLE_INJECTOR").getInt(null))
        }.isSuccess
        if (!roleOk) ruleB.getMethod("setTargetMixType", I).invoke(rb, mixCls.getField("MIX_TYPE_RECORDERS").getInt(null))
        ruleB.getMethod("addMixRule", I, Any::class.java)
            .invoke(rb, ruleCls.getField("RULE_MATCH_UID").getInt(null), Integer.valueOf(uid))
        val rule = ruleB.getMethod("build").invoke(rb)

        val fmt = AudioFormat.Builder().setSampleRate(SR)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val mb = mixB.getConstructor(ruleCls).newInstance(rule)
        mixB.getMethod("setRouteFlags", I).invoke(mb, mixCls.getField("ROUTE_FLAG_LOOP_BACK").getInt(null))
        mixB.getMethod("setFormat", AudioFormat::class.java).invoke(mb, fmt)
        val mix = mixB.getMethod("build").invoke(mb)

        val pb = polB.getConstructor(Context::class.java).newInstance(ctx)
        polB.getMethod("addMix", mixCls).invoke(pb, mix)
        val pol = polB.getMethod("build").invoke(pb)

        val rc = AudioManager::class.java.getMethod("registerAudioPolicy", polCls).invoke(am, pol) as Int
        if (rc != 0) throw IllegalStateException("registerAudioPolicy returned $rc")
        policy = pol

        // createAudioTrackSource() labels the track with our app's package while we run as uid 2000;
        // Android 16's audioserver rejects that mismatch. On 14+ build the same track by hand with the
        // shell-identity context first, then fall back to createAudioTrackSource().
        val errs = ArrayList<String>()
        val ways = if (Build.VERSION.SDK_INT >= 34) listOf("manual", "src") else listOf("src")
        for (w in ways) {
            val t = runCatching {
                if (w == "manual") manualTrack(mix, mixCls)
                else polCls.getMethod("createAudioTrackSource", mixCls).invoke(pol, mix) as AudioTrack?
            }.onFailure { errs += "$w: ${it.message}" }.getOrNull()
            if (t != null && t.state == AudioTrack.STATE_INITIALIZED) {
                track = t; return
            }
            if (t != null) { errs += "$w: state=${t.state}"; runCatching { t.release() } }
        }
        throw IllegalStateException("injection track not created: ${errs.joinToString("; ")}")
    }

    /** What createAudioTrackSource() does internally, but with our shell-identity context */
    private fun manualTrack(mix: Any, mixCls: Class<*>): AudioTrack {
        val reg = mixCls.getMethod("getRegistration").invoke(mix) as String?
        if (reg.isNullOrEmpty()) throw IllegalStateException("mix has no registration")
        val tf = AudioFormat.Builder().setSampleRate(SR)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val usageVirtualSource = runCatching { android.media.AudioAttributes::class.java.getField("USAGE_VIRTUAL_SOURCE").getInt(null) }.getOrDefault(15)
        val ab = android.media.AudioAttributes.Builder().setUsage(usageVirtualSource)
        android.media.AudioAttributes.Builder::class.java.getMethod("addTag", String::class.java)
            .invoke(ab, if (reg.startsWith("addr=")) reg else "addr=$reg")
        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val b = AudioTrack.Builder().setAudioAttributes(ab.build()).setAudioFormat(tf)
            .setBufferSizeInBytes(maxOf(minBuf, FRAME * 4 * 3))
            .setTransferMode(AudioTrack.MODE_STREAM)
        AudioTrack.Builder::class.java.getMethod("setContext", Context::class.java).invoke(b, ctx)
        return b.build()
    }

    private fun closeMic() {
        runCatching { aec?.release() }; runCatching { ns?.release() }; aec = null; ns = null
        runCatching { rec?.stop() }; runCatching { rec?.release() }; rec = null
    }

    @SuppressLint("MissingPermission")
    private fun openMic(source: Int): AudioRecord? = runCatching {
        val fmt = AudioFormat.Builder().setSampleRate(SR)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val b = AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(min, FRAME * 2 * 4))
        if (Build.VERSION.SDK_INT >= 31) runCatching { b.setContext(ctx) }
        // Not "privacy sensitive", so the system lets us record at the same time as the game
        if (Build.VERSION.SDK_INT >= 30) runCatching { b.setPrivacySensitive(false) }
        val r = b.build()
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); throw IllegalStateException("AudioRecord state=${r.state}") }
        r.startRecording()
        micSource = source
        if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
            // The call path normally has echo cancellation built in; also ask for the effects explicitly
            val sid = r.audioSessionId
            aec = runCatching { if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) android.media.audiofx.AcousticEchoCanceler.create(sid)?.apply { enabled = true } else null }.getOrNull()
            ns = runCatching { if (android.media.audiofx.NoiseSuppressor.isAvailable()) android.media.audiofx.NoiseSuppressor.create(sid)?.apply { enabled = true } else null }.getOrNull()
            echoState = "on"
        }
        r
    }.onFailure { Log.e(TAG, "openMic failed", it); lastError = "mic: ${it.message}" }.getOrNull()

    // ---------------------------------------------------------------- mixer

    /**
     * Called from the mixer thread every 0.5 s while recording on the call path. Some phones (seen on
     * OnePlus) mute our call-path recording once the game opens its own call-path mic, or attach it to
     * the same input we're injecting into (we'd hear ourselves). Either way, fall back to the plain mic.
     */
    private fun checkMic() {
        if (micSource != MediaRecorder.AudioSource.VOICE_COMMUNICATION) return
        val r = rec ?: return
        val sid = r.audioSessionId
        val cfg = runCatching { am.activeRecordingConfigurations.firstOrNull { it.clientAudioSessionId == sid } }.getOrNull() ?: return
        val dev = runCatching { cfg.audioDevice?.type }.getOrNull()
        val loopedBack = dev == android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX
        val silenced = cfg.isClientSilenced
        silencedChecks = if (silenced) silencedChecks + 1 else 0
        if (loopedBack || silencedChecks >= 3) {
            val why = if (loopedBack) "the phone routed it into the injected audio" else "the phone muted it while ${targetName()} uses the mic"
            Log.w(TAG, "call-path mic unusable ($why): switching to plain MIC")
            closeMic()
            rec = openMic(MediaRecorder.AudioSource.MIC)
            echoState = "not available on this phone ($why)"
            silencedChecks = 0
        }
    }

    private fun targetName(): String = runCatching {
        val pm = appCtx.packageManager
        val pkg = pm.getPackagesForUid(targetUid)?.firstOrNull() ?: return "the game"
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault("the game")

    private fun loop() {
        var ticks = 0
        val mic = ShortArray(FRAME)
        val out = ShortArray(FRAME * 2)
        val acc = FloatArray(FRAME)
        val rnd = Random()
        while (running) {
            if (++ticks % 25 == 0) runCatching { checkMic() }.onFailure { Log.w(TAG, "checkMic", it) }
            val r = rec
            var n = if (r != null) r.read(mic, 0, FRAME) else -1
            if (n <= 0) {
                // no mic: keep the 20 ms clock ourselves
                if (!running) break
                java.util.Arrays.fill(mic, 0.toShort()); n = FRAME
                if (r == null) Thread.sleep(20)
            }
            val mg = micGain; val sg = memeGain
            var peak = 0
            for (i in 0 until n) {
                val m = mic[i].toInt()
                if (m > peak) peak = m else if (-m > peak) peak = -m
                acc[i] = m * mg
            }
            micPeak = peak
            synchronized(voices) {
                val it = voices.iterator()
                while (it.hasNext()) {
                    val v = it.next()
                    val cnt = minOf(n, v.data.size - v.pos)
                    for (i in 0 until cnt) acc[i] += v.data[v.pos + i] * sg
                    v.pos += cnt
                    if (v.pos >= v.data.size) it.remove()
                }
            }
            synchronized(liveAudioLock) {
                var i = 0

                while (i < n) {
                    if (liveAudioPos >= liveAudioCurrent.size) {
                        liveAudioCurrent = liveAudioQueue.pollFirst() ?: ShortArray(0)
                        liveAudioPos = 0

                    if (liveAudioCurrent.isEmpty()) break
                    }

                    val cnt = minOf(n - i, liveAudioCurrent.size - liveAudioPos)

                    for (j in 0 until cnt) {
                        acc[i + j] += liveAudioCurrent[liveAudioPos + j] * sg
                    }

                    i += cnt
                    liveAudioPos += cnt
                }
            }
            for (i in 0 until n) {
                // tiny dither: some apps treat an all-zero stream as "mic disabled / broken"
                var s = acc[i].toInt() + rnd.nextInt(7) - 3
                if (s > 32767) s = 32767 else if (s < -32768) s = -32768
                out[2 * i] = s.toShort(); out[2 * i + 1] = s.toShort()
            }
            val t = track ?: break
            val w = t.write(out, 0, n * 2, AudioTrack.WRITE_BLOCKING)
            if (w < 0) { Log.w(TAG, "track write returned $w"); if (!running) break; Thread.sleep(20) }
            else framesWritten += n
        }
    }

    // ---------------------------------------------------------------- status

    /** Is the target app recording right now, and is it receiving our audio? */
    private fun status(): String {
        val sb = StringBuilder()
        sb.append("running=").append(running)
        sb.append("\nmic=").append(rec != null)
        sb.append("\necho=").append(echoState)
        sb.append("\nmicLevel=").append(micPeak)
        sb.append("\nwritten=").append(framesWritten)
        sb.append("\nplaying=").append(synchronized(voices) { voices.size })
        var targetRec = false; var silenced = false
        runCatching {
            for (c in am.activeRecordingConfigurations) {
                val u = c.javaClass.getMethod("getClientUid").invoke(c) as Int
                if (u == targetUid) {
                    targetRec = true
                    if (Build.VERSION.SDK_INT >= 29 && c.isClientSilenced) silenced = true
                }
            }
        }
        sb.append("\ntargetRecording=").append(targetRec)
        sb.append("\ntargetSilenced=").append(silenced)
        if (lastError.isNotEmpty()) sb.append("\nerror=").append(lastError)
        return sb.toString()
    }
}
