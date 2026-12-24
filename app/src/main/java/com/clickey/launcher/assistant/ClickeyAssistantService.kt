package com.clickey.launcher.assistant

import android.service.voice.VoiceInteractionService

/**
 * 让系统把本应用列为可选数字助理。
 * 角色本身不承载任何交互，单次会话由 [ClickeyAssistantSessionService] 创建。
 */
class ClickeyAssistantService : VoiceInteractionService()
