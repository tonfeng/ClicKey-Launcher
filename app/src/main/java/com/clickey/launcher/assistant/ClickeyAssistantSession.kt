package com.clickey.launcher.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.clickey.launcher.Func1State
import com.clickey.launcher.R
import kotlinx.coroutines.launch

/**
 * 默认助理的一次会话：系统唤起后把当前界面的视图树交过来，再交给统一状态机。
 *
 * 视觉上是右下角「红点 + 正在听取语音」，红点与 PTT 的悬浮红点同一位置，
 * 直接画在会话视图里，不额外走 WindowManager 悬浮窗；无操作一段时间后自动退出。
 *
 * 注意：SDK 只暴露 AssistStructure / AssistContent，没有屏幕位图。
 */
class ClickeyAssistantSession(context: Context) : VoiceInteractionSession(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val autoDismiss = Runnable { hide() }
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
    )
    private var statusJob: kotlinx.coroutines.Job? = null
    private var labelView: TextView? = null
    private var dotView: View? = null

    private fun setLabel(text: String) {
        labelView?.text = text
    }

    /** 启动录音并跟随语音管线状态更新浮层；任务完成后自动退出 */
    private fun startVoice() {
        statusJob?.cancel()
        statusJob = scope.launch {
            kotlinx.coroutines.flow.combine(
                VoiceNoteController.status,
                VoiceNoteController.remainingSeconds
            ) { st, remain -> st to remain }.collect { (st, remain) ->
                // 只有录音中显示红点，其余状态（含「没有听到声音」）红点先消失，文案再停留后退出
                dotView?.visibility =
                    if (st is VoiceNoteController.Status.Recording) View.VISIBLE else View.GONE
                when (st) {
                    is VoiceNoteController.Status.Recording -> setLabel(context.getString(R.string.ui_assistant_listening, "${remain}s"))
                    is VoiceNoteController.Status.Sending -> setLabel(context.getString(R.string.ui_assistant_sending))
                    is VoiceNoteController.Status.Done -> {
                        setLabel(st.message)
                        handler.removeCallbacks(autoDismiss)
                        handler.postDelayed(autoDismiss, if (st.ok) 1_500L else 2_000L)
                    }
                    is VoiceNoteController.Status.Idle -> Unit
                }
            }
        }
        VoiceNoteController.start(context, autoStopOnSilence = true)
        // 兜底需覆盖 60 秒最长录音和最长 30 秒发送回执，避免正常流程被提前关掉
        handler.removeCallbacks(autoDismiss)
        handler.postDelayed(autoDismiss, FALLBACK_DISMISS_MS)
    }

    override fun onCreate() {
        super.onCreate()
        val density = context.resources.displayMetrics.density
        fun dp(value: Float) = (value * density).toInt()

        val dotSize = dp(8f)
        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(context, android.R.color.holo_red_light))
            }
            layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
        }
        dotView = dot
        val label = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
            text = context.getString(R.string.ui_assistant_listening_short)
        }
        labelView = label
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label)
            addView(dot, LinearLayout.LayoutParams(dotSize, dotSize).apply {
                marginStart = dp(8f)
            })
        }

        // 与 Func1OverlayManager 的红点位置保持一致：锁图标左侧、贴近右下角
        val lockCenter = Func1State.lockCenterPx.value
        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels
        val marginEnd: Int
        val marginBottom: Int
        if (lockCenter != null) {
            marginEnd = screenW - lockCenter.first + dp(11f)
            marginBottom = screenH - lockCenter.second - dp(14f)
        } else {
            marginEnd = dp(30f)
            marginBottom = dp(30f)
        }

        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(row, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                this.marginEnd = marginEnd
                bottomMargin = marginBottom
            })
        }
        setContentView(root)
        window?.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // 会话窗口绘制到状态栏区域，不被系统栏裁掉
            setFlags(
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            )
            decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                attributes.layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (!ensureSession()) {
            // 已有会话在跑（例如 PTT 按住中），这一轮助理让给先到的入口
            hide()
            return
        }
        scheduleAutoDismiss()
    }

    override fun onHide() {
        handler.removeCallbacks(autoDismiss)
        statusJob?.cancel()
        statusJob = null
        if (VoiceNoteController.isRecording) VoiceNoteController.cancel()
        AssistantSessionController.endIf(AssistantSessionController.Entry.ASSIST)
        super.onHide()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onHandleAssist(state: AssistState) {
        super.onHandleAssist(state)
        handleStructure(state.assistStructure)
    }

    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        super.onHandleAssist(data, structure, content)
        handleStructure(structure)
    }

    private fun handleStructure(structure: AssistStructure?) {
        if (!ensureSession()) {
            hide()
            return
        }
        val structureText = structure?.let { flatten(it) }
        val packageName = structure?.activityComponent?.packageName
        AssistantSessionController.attachScreen(
            AssistantSessionController.ScreenContext(
                screenshot = null,
                structureText = structureText,
                packageName = packageName,
                capturedAt = System.currentTimeMillis()
            )
        )
        // 屏幕上下文随语音一起送给 AI
        val screenText = buildString {
            if (!packageName.isNullOrBlank()) append("应用：").append(packageName).append('\n')
            if (!structureText.isNullOrBlank()) append(structureText)
        }
        VoiceNoteController.attachScreenContext(screenText.ifBlank { null })
    }

    private fun scheduleAutoDismiss() {
        startVoice()
    }

    private fun ensureSession(): Boolean {
        if (AssistantSessionController.session.value?.entry == AssistantSessionController.Entry.ASSIST) return true
        return AssistantSessionController.begin(
            AssistantSessionController.Entry.ASSIST,
            AssistantSessionController.EndMode.AUTO_SILENCE
        )
    }

    /** 把视图树压成「可读文本」，供后续送给模型；节点数与总长度都做上限 */
    private fun flatten(structure: AssistStructure): String {
        val out = StringBuilder()
        var visited = 0

        fun visit(node: AssistStructure.ViewNode, depth: Int) {
            if (visited >= MAX_NODES || out.length >= MAX_CHARS || depth > MAX_DEPTH) return
            visited++
            val line = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.hint?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (line != null) out.append(line.take(MAX_LINE)).append('\n')
            for (index in 0 until node.childCount) visit(node.getChildAt(index), depth + 1)
        }

        for (index in 0 until structure.windowNodeCount) {
            val root = structure.getWindowNodeAt(index).rootViewNode ?: continue
            visit(root, 0)
            if (out.length >= MAX_CHARS) break
        }
        return out.toString().trim()
    }

    private companion object {
        const val FALLBACK_DISMISS_MS = 95_000L
        // 尽量完整地把可读取的屏幕文本交给 AI，仅在极端大页面上限流
        const val MAX_NODES = 1_500
        const val MAX_CHARS = 12_000
        const val MAX_LINE = 200
        const val MAX_DEPTH = 60
    }
}
