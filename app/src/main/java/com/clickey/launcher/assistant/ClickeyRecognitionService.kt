package com.clickey.launcher.assistant

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * 占位识别服务：只为满足系统对助理应用的组件要求。
 * 实际的识别在助理会话 / PTT 里由 SpeechRecognizer 完成，这里不参与识别。
 */
class ClickeyRecognitionService : RecognitionService() {

    override fun onStartListening(intent: Intent, listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_CLIENT)
    }

    override fun onCancel(listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_CLIENT)
    }

    override fun onStopListening(listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_CLIENT)
    }
}
