package com.clickey.launcher.assistant

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.clickey.launcher.ClicKeyApp
import com.clickey.launcher.R
import com.clickey.launcher.data.PendingSharedFile
import com.clickey.launcher.data.SharedFileReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * 语音便签：录一小段音频 → 存进 shared_inbox → 复用 CLI 分享附件的通道送到默认会话。
 *
 * PTT 按住说话、松开发送；助理唤起后靠静音自动收尾。
 * 暂存文件发送后即删除，与分享附件走同一套回收逻辑（另有 cleanupStaleInbox 兜底）。
 */
object VoiceNoteController {

    sealed class Status {
        object Idle : Status()
        object Recording : Status()
        object Sending : Status()
        data class Done(val ok: Boolean, val message: String) : Status()
    }

    private const val SAMPLE_RATE = 16_000
    private const val MAX_DURATION_MS = 60_000L
    // 短于这个时长的录音视为误触，不发送
    private const val MIN_DURATION_MS = 1_000L
    private const val NO_SPEECH_TIMEOUT_MS = 8_000L
    private const val SILENCE_AFTER_SPEECH_MS = 1_200L
    private const val SPEECH_RMS = 800.0
    private const val SILENCE_RMS = 500.0

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status

    /** 录音剩余秒数（供助理浮层倒计时，PTT 不展示） */
    private val _remainingSeconds = MutableStateFlow((MAX_DURATION_MS / 1000).toInt())
    val remainingSeconds: StateFlow<Int> = _remainingSeconds

    private var scope: CoroutineScope? = null
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var stopRequested = false
    @Volatile private var autoStopOnSilence = false
    private var screenContext: String? = null
    /** 触发录音那一刻的锁屏/熄屏状态，发送时使用（录音过程中屏幕可能已被点亮） */
    private var lockNote: String? = null

    val isRecording: Boolean get() = _status.value == Status.Recording

    /** 助理的屏幕上下文，在发送时一并带给 AI */
    fun attachScreenContext(text: String?) {
        screenContext = text?.takeIf { it.isNotBlank() }
    }

    /** 开始录音。autoStopOnSilence=true 时检测到说话结束会自动发送（助理场景） */
    fun start(context: Context, autoStopOnSilence: Boolean): Boolean {
        if (_status.value == Status.Recording || _status.value == Status.Sending) return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            _status.value = Status.Done(false, context.getString(R.string.ui_voice_no_mic_permission))
            return false
        }
        this.autoStopOnSilence = autoStopOnSilence
        stopRequested = false
        screenContext = null
        lockNote = lockStateNote(context)
        _remainingSeconds.value = (MAX_DURATION_MS / 1000).toInt()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        _status.value = Status.Recording
        newScope.launch { recordLoop(context.applicationContext) }
        return true
    }

    /** PTT 松开：停止录音并发送 */
    fun stopAndSend() {
        stopRequested = true
    }

    fun cancel() {
        stopRequested = true
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        scope?.cancel()
        scope = null
        screenContext = null
        _status.value = Status.Idle
    }

    private suspend fun recordLoop(context: Context) {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val audio = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, 4096)
            )
        } catch (e: Exception) {
            _status.value = Status.Done(false, context.getString(R.string.ui_voice_init_failed, e.message))
            return
        }
        recorder = audio
        val pcm = ByteArrayOutputStream()
        var heardSpeech = false
        var speechEndedAt = 0L
        val startedAt = System.currentTimeMillis()
        var failure: String? = null
        val framesDb = ArrayList<Double>(512)
        try {
            audio.startRecording()
            val buffer = ShortArray(1024)
            while (scope?.isActive == true && !stopRequested) {
                val n = audio.read(buffer, 0, buffer.size)
                if (n <= 0) continue
                for (i in 0 until n) {
                    pcm.write(buffer[i].toInt() and 0xFF)
                    pcm.write((buffer[i].toInt() shr 8) and 0xFF)
                }
                val rms = rms(buffer, n)
                framesDb.add(20 * kotlin.math.log10(rms / 32768.0 + 1e-9))
                val now = System.currentTimeMillis()
                if (rms > SPEECH_RMS) {
                    heardSpeech = true
                    speechEndedAt = 0L
                } else if (heardSpeech && rms < SILENCE_RMS) {
                    if (speechEndedAt == 0L) speechEndedAt = now
                }
                val elapsed = now - startedAt
                val remain = ((MAX_DURATION_MS - elapsed) / 1000).toInt().coerceAtLeast(0)
                if (remain != _remainingSeconds.value) _remainingSeconds.value = remain
                when {
                    elapsed > MAX_DURATION_MS -> break
                    autoStopOnSilence && !heardSpeech && elapsed > NO_SPEECH_TIMEOUT_MS -> break
                    autoStopOnSilence && heardSpeech && speechEndedAt > 0 &&
                        now - speechEndedAt > SILENCE_AFTER_SPEECH_MS -> break
                }
            }
        } catch (e: Exception) {
            failure = context.getString(R.string.ui_voice_record_failed, e.message)
        } finally {
            runCatching { audio.stop() }
            runCatching { audio.release() }
            recorder = null
        }

        val bytes = pcm.toByteArray()
        if (failure != null) {
            _status.value = Status.Done(false, failure)
            scope = null
            return
        }
        if (bytes.isEmpty()) {
            _status.value = Status.Done(false, context.getString(R.string.ui_voice_no_audio))
            scope = null
            return
        }
        // 太短的录音不发（多为误触），助理场景下若有屏幕内容则退回只发屏幕
        val durationMs = bytes.size * 1000L / (SAMPLE_RATE * 2)
        if (durationMs < MIN_DURATION_MS) {
            if (autoStopOnSilence && !screenContext.isNullOrBlank()) {
                send(context, null)
            } else {
                _status.value = Status.Done(false, context.getString(R.string.ui_voice_too_short))
                scope = null
            }
            return
        }
        // 是否真有人声由整段音频判定，避免把底噪或一次敲击当成语音发出去
        if (!hasSpeech(framesDb)) {
            if (autoStopOnSilence && !screenContext.isNullOrBlank()) {
                send(context, null)
            } else {
                _status.value = Status.Done(false, context.getString(R.string.ui_voice_no_sound))
                scope = null
            }
            return
        }
        send(context, wav(bytes))
    }

    /**
     * 人声判定（录音结束后执行）：
     * 1. 噪声底取最低 20% 帧，门限 = 噪声底 + 13 dB（自适应，不写死绝对电平）
     * 2. 越线帧必须连续 ≥300ms，孤立的一次冲击（敲桌、落物）直接判否
     * 3. 越线帧占空比 ≥25%，大段静音的录音判否
     */
    private fun hasSpeech(framesDb: List<Double>): Boolean {
        if (framesDb.size < 3) return false
        val sorted = framesDb.sorted()
        val noiseFloor = sorted.take(maxOf(1, sorted.size / 5)).average()
        val threshold = noiseFloor + 13.0
        val voiced = framesDb.map { it > threshold }
        val voicedCount = voiced.count { it }
        if (voicedCount.toDouble() / framesDb.size < 0.25) return false
        val minConsecutive = 5 // 5 × 64ms ≈ 320ms
        var run = 0
        var maxRun = 0
        for (v in voiced) {
            run = if (v) run + 1 else 0
            if (run > maxRun) maxRun = run
        }
        return maxRun >= minConsecutive
    }

    /** wav 为 null 表示没检测到语音，只把屏幕内容发出去 */
    private suspend fun send(context: Context, wav: ByteArray?) {
        _status.value = Status.Sending
        val app = ClicKeyApp.instance
        if (app == null) {
            _status.value = Status.Done(false, context.getString(R.string.ui_voice_app_not_ready))
            scope = null
            return
        }
        val settings = app.settingsRepo.settings.first()
        if (settings.localMode || settings.aiRuntimeMode != com.clickey.launcher.data.AiRuntimeMode.OPENCLAW) {
            _status.value = Status.Done(false, context.getString(R.string.ui_voice_ai_mode_disabled))
            scope = null
            return
        }
        val pending = wav?.let {
            val staged = writeStaged(context, it)
            PendingSharedFile(staged.absolutePath, staged.name, "audio/wav", staged.length())
        }
        try {
            val screen = screenContext
            val lock = lockNote
            val prompt = if (wav != null) {
                buildString {
                    append("用户通过语音发起请求，请识别这段语音的内容并直接处理其中的请求。")
                    if (!screen.isNullOrBlank()) {
                        append("\n\n用户当前屏幕内容（供结合理解）：\n")
                        append(screen.take(12_000))
                    }
                    if (lock != null) append("\n\n").append(lock)
                }
            } else {
                buildString {
                    append("用户没有说话，以下是他当前屏幕上的内容，请理解后主动给出有帮助的回应（例如总结要点或指出可执行的操作）：\n\n")
                    append(screen?.take(12_000).orEmpty())
                    if (lock != null) append("\n\n").append(lock)
                }
            }
            val attachments = wav?.let { bytes ->
                kotlinx.serialization.json.buildJsonArray {
                    add(kotlinx.serialization.json.buildJsonObject {
                        put("type", "file")
                        put("fileName", pending!!.name)
                        put("mimeType", "audio/wav")
                        put("sizeBytes", bytes.size)
                        put("content", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                    })
                }
            }
            // 只等 chat.send 的回执，不等 AI 处理结果，发送成功即结束
            val sessionKey = settings.openClawDefaultSession.ifBlank { "main" }
            val ok = app.openClawRepo.sendMessage(sessionKey, prompt, attachments?.toString())
            _status.value = if (ok) {
                Status.Done(
                    true,
                    if (wav != null) context.getString(R.string.ui_voice_sent)
                    else context.getString(R.string.ui_voice_screen_sent)
                )
            } else {
                Status.Done(false, app.openClawRepo.lastError.value ?: context.getString(R.string.ui_voice_send_failed))
            }
        } catch (e: Exception) {
            _status.value = Status.Done(false, context.getString(R.string.ui_voice_send_failed_reason, e.message))
        } finally {
            pending?.let { SharedFileReader.deleteStaged(it) }
            screenContext = null
            lockNote = null
            scope = null
        }
    }

    /**
     * 锁屏/熄屏状态提示：这类情况下的语音多半是误触，让 AI 先确认再动手。
     * 无锁屏密码的设备不会进入 isKeyguardLocked，只能靠屏幕是否点亮判断。
     */
    private fun lockStateNote(context: Context): String? {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km != null && km.isDeviceLocked) {
            return "[设备状态] 用户发出这条消息时设备处于锁屏且未解锁，很可能是误触。如果内容没有明确可执行的意图，请先用一句话确认，不要直接执行操作。"
        }
        if (km != null && km.isKeyguardLocked) {
            return "[设备状态] 用户发出这条消息时设备处于锁屏界面，可能是误触。若意图不明确，请先确认再执行。"
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (pm != null && !pm.isInteractive) {
            return "[设备状态] 用户发出这条消息时设备处于熄屏状态，可能是误触。若意图不明确，请先确认再执行。"
        }
        return null
    }

    private fun writeStaged(context: Context, wav: ByteArray): File {
        val dir = File(context.cacheDir, "shared_inbox").apply { mkdirs() }
        val file = File(dir, "${System.currentTimeMillis()}_voice.wav")
        file.writeBytes(wav)
        return file
    }

    private fun rms(buffer: ShortArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n) {
            val v = buffer[i].toDouble()
            sum += v * v
        }
        return kotlin.math.sqrt(sum / n)
    }

    /** PCM 16bit mono → WAV */
    private fun wav(pcm: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        fun int(v: Int) = byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
        )
        fun short(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        val byteRate = SAMPLE_RATE * 2
        out.write("RIFF".toByteArray()); out.write(int(36 + pcm.size)); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); out.write(int(16)); out.write(short(1)); out.write(short(1))
        out.write(int(SAMPLE_RATE)); out.write(int(byteRate)); out.write(short(2)); out.write(short(16))
        out.write("data".toByteArray()); out.write(int(pcm.size)); out.write(pcm)
        return out.toByteArray()
    }
}
