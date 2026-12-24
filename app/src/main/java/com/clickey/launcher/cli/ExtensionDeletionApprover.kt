package com.clickey.launcher.cli

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

data class PendingExtensionDeletion(
    val alias: String,
    val name: String,
    val detail: String,
    val requestedAt: Long = System.currentTimeMillis()
)

/**
 * 扩展删除审批：挂起当前 AI 工具调用，等待用户在底部状态栏批准或拒绝后继续后续轮次。
 */
class ExtensionDeletionApprover(
    private val timeoutMs: Long = 120_000L
) {
    private val _pending = MutableStateFlow<PendingExtensionDeletion?>(null)
    val pending: StateFlow<PendingExtensionDeletion?> = _pending.asStateFlow()

    private class Waiter(
        val request: PendingExtensionDeletion,
        val deferred: CompletableDeferred<Boolean> = CompletableDeferred()
    )

    private val waiter = AtomicReference<Waiter?>(null)

    suspend fun requestApproval(request: PendingExtensionDeletion): Boolean {
        val w = Waiter(request)
        waiter.getAndSet(w)?.deferred?.complete(false)
        _pending.value = request
        return try {
            withTimeoutOrNull(timeoutMs) { w.deferred.await() } ?: false
        } finally {
            if (waiter.compareAndSet(w, null)) {
                _pending.value = null
            }
        }
    }

    fun resolve(approved: Boolean) {
        val w = waiter.getAndSet(null) ?: return
        _pending.value = null
        w.deferred.complete(approved)
    }
}
