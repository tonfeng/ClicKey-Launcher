package com.clickey.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.clickey.launcher.assistant.AssistantSessionController
import com.clickey.launcher.assistant.VoiceNoteController

class Func1PttReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        context ?: return
        when (intent?.action) {
            "android.intent.action.PTT.down" -> {
                Func1State.setPressed(true)
                if (android.provider.Settings.canDrawOverlays(context)) {
                    Func1OverlayManager.show(context)
                }
                // 只带语音的入口：抢到会话才继续，抢不到（助理正在用）就只保留红点
                val owned = AssistantSessionController.begin(
                    AssistantSessionController.Entry.PTT,
                    AssistantSessionController.EndMode.PUSH_TO_TALK
                )
                if (owned) {
                    // PTT 语义是按住说话、松开发送，不靠静音自动收尾
                    VoiceNoteController.start(context, autoStopOnSilence = false)
                }
            }
            "android.intent.action.PTT.up" -> {
                Func1State.setPressed(false)
                Func1OverlayManager.hide()
                if (AssistantSessionController.isOwnedBy(AssistantSessionController.Entry.PTT)) {
                    VoiceNoteController.stopAndSend()
                }
                AssistantSessionController.endIf(AssistantSessionController.Entry.PTT)
            }
        }
    }
}
