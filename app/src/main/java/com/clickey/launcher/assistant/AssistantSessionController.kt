package com.clickey.launcher.assistant

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * PTT 与默认助理共用的语音会话状态机。
 *
 * 入口只负责「开始 / 结束 / 上报文本 / 附上屏幕上下文」，能力差异全部收敛到 screen 字段：
 * PTT 只带语音（screen 为 null），助理唤起时由系统把屏幕快照和视图树递过来。
 * 并发策略是先到先得：已有会话时新入口的 begin 返回 false，由调用方决定怎么处理。
 */
object AssistantSessionController {

    enum class Entry { PTT, ASSIST }

    /** PTT 靠松手结束；助理会话没有松手事件，靠静音超时或主动收尾 */
    enum class EndMode { PUSH_TO_TALK, AUTO_SILENCE }

    enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }

    /** 助理唤起时系统递过来的屏幕快照与视图树 */
    data class ScreenContext(
        val screenshot: Bitmap?,
        val structureText: String?,
        val packageName: String?,
        val capturedAt: Long
    )

    data class Session(
        val entry: Entry,
        val endMode: EndMode,
        val phase: Phase,
        val screen: ScreenContext? = null,
        val transcript: String = ""
    )

    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session

    fun begin(entry: Entry, endMode: EndMode, screen: ScreenContext? = null): Boolean {
        if (_session.value != null) return false
        _session.value = Session(entry = entry, endMode = endMode, phase = Phase.LISTENING, screen = screen)
        return true
    }

    /** 助理的读屏结果通常晚于会话建立到达，只允许补到助理自己的会话上 */
    fun attachScreen(screen: ScreenContext): Boolean {
        val current = _session.value ?: return false
        if (current.entry != Entry.ASSIST) return false
        _session.value = current.copy(screen = screen)
        return true
    }

    fun setTranscript(text: String) {
        _session.value = _session.value?.copy(transcript = text)
    }

    fun setPhase(phase: Phase) {
        _session.value = _session.value?.copy(phase = phase)
    }

    fun end() {
        _session.value = null
    }

    fun endIf(entry: Entry) {
        if (_session.value?.entry == entry) end()
    }

    fun isOwnedBy(entry: Entry): Boolean = _session.value?.entry == entry
}
