package com.clickey.launcher.cli

import com.clickey.launcher.data.AiRuntimeMode
import com.clickey.launcher.openclaw.OcConnectionState

enum class AiIndicatorLevel {
    GRAY,
    RED,
    GREEN,
    BLINKING_GREEN,
    YELLOW,
    BLINKING_YELLOW,
    BLINKING_BLUE
}

fun resolveAiIndicator(
    localMode: Boolean,
    aiMode: AiRuntimeMode,
    ocConfigured: Boolean,
    ocState: OcConnectionState,
    ocPendingApprovals: Int,
    cliSelected: Boolean,
    cliAuthReady: Boolean,
    executing: Boolean,
    lastSessionFailed: Boolean,
    awaitingPrompt: Boolean = false,
    sessionRunning: Boolean = false,
    locationRunning: Boolean = false
): AiIndicatorLevel {
    if (locationRunning) return AiIndicatorLevel.BLINKING_BLUE
    if (localMode) return AiIndicatorLevel.GRAY
    if (aiMode == AiRuntimeMode.OPENCLAW) {
        if (ocPendingApprovals > 0) return AiIndicatorLevel.YELLOW
        if (!ocConfigured || ocState == OcConnectionState.DISCONNECTED || ocState == OcConnectionState.CONNECTING) {
            return AiIndicatorLevel.GRAY
        }
        if (ocState == OcConnectionState.ERROR) return AiIndicatorLevel.RED
        if (executing || sessionRunning) return AiIndicatorLevel.BLINKING_GREEN
        if (awaitingPrompt) return AiIndicatorLevel.YELLOW
        return AiIndicatorLevel.GREEN
    }
    if (!cliSelected) return AiIndicatorLevel.GRAY
    if (!cliAuthReady) return AiIndicatorLevel.RED
    if (awaitingPrompt) return AiIndicatorLevel.YELLOW
    if (executing) return AiIndicatorLevel.BLINKING_GREEN
    if (lastSessionFailed) return AiIndicatorLevel.RED
    return AiIndicatorLevel.GREEN
}

fun isLastHistoryEntryError(history: List<CliHistoryEntry>): Boolean =
    (history.lastOrNull() as? CliHistoryEntry.Command)?.result?.isError == true
