package com.clickey.launcher.cli

import android.content.Context
import com.clickey.launcher.R
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 用户态 TCP NAT 端口映射器：在 0.0.0.0:externalPort 接收局域网连接，
 * 转发至扩展进程所在的 127.0.0.1:internalPort，无需 root 即可实现受控端口暴露。
 */
class ExtensionNatRelay(
    private val context: Context,
    private val alias: String,
    private val externalPort: Int,
    initialInternalPort: Int,
    private val scope: CoroutineScope,
    private val onLog: (String) -> Unit
) {
    @Volatile
    var internalPort: Int = initialInternalPort
        private set

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val isRunning: Boolean get() = running.get()

    @Throws(IOException::class)
    fun start() {
        if (!running.compareAndSet(false, true)) return
        val server = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), externalPort), 32)
            }
        } catch (e: IOException) {
            running.set(false)
            throw e
        }
        serverSocket = server
        onLog(context.getString(R.string.rt_nat_listening, externalPort, internalPort))
        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && running.get()) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    if (running.get()) onLog(context.getString(R.string.rt_nat_accept_failed, e.message.orEmpty()))
                    null
                } ?: break
                launch(Dispatchers.IO) { forward(client) }
            }
        }
    }

    fun updateInternalPort(port: Int) {
        if (port in 1..65535 && port != internalPort) {
            internalPort = port
            onLog(context.getString(R.string.rt_nat_target_updated, port))
        }
    }

    private suspend fun forward(client: Socket) {
        val upstream = Socket()
        try {
            client.tcpNoDelay = true
            var connected = false
            repeat(15) {
                if (connected || !running.get()) return@repeat
                runCatching {
                    upstream.connect(InetSocketAddress("127.0.0.1", internalPort), 500)
                    connected = true
                }.onFailure { delay(150L) }
            }
            if (!connected) {
                onLog(context.getString(R.string.rt_nat_connect_failed, internalPort, client.inetAddress?.hostAddress.orEmpty()))
                runCatching { client.close() }
                return
            }
            upstream.tcpNoDelay = true
            val up = upstream
            val downJob = scope.launch(Dispatchers.IO) {
                runCatching { up.inputStream.copyTo(client.outputStream) }
                runCatching { client.shutdownOutput() }
            }
            runCatching { client.inputStream.copyTo(up.outputStream) }
            runCatching { up.shutdownOutput() }
            downJob.join()
        } catch (_: IOException) {
            // 对端断开或实例停止属正常流程
        } finally {
            runCatching { client.close() }
            runCatching { upstream.close() }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        acceptJob?.cancel()
        runCatching { serverSocket?.close() }
        serverSocket = null
        onLog(context.getString(R.string.rt_nat_stopped, externalPort))
    }
}
