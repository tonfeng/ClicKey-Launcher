package com.clickey.launcher.cli

import android.content.Context
import androidx.annotation.StringRes
import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText
import java.io.File
import kotlinx.serialization.json.Json

/**
 * 扩展网络暴露门控：通过 NODE_OPTIONS 预加载脚本接管 Node 的 net/dgram 监听。
 * 未开启「网络暴露」时，将 0.0.0.0 / :: / 非回环地址强制收敛到 127.0.0.1，仅允许本机回环访问；
 * 开启后允许监听局域网地址，并在状态栏与设置页展示局域网访问 URL。
 */
enum class ExtensionNetworkMode(
    /** 中文原文，仅用于日志与无 Context 回退；UI 请使用 [labelRes] */
    private val labelText: String,
    /** 中文原文，仅用于日志与无 Context 回退；UI 请使用 [descriptionRes] */
    private val descriptionText: String
) {
    LOOPBACK("内部回环", "仅监听 127.0.0.1，仅本机与 AI 可访问"),
    NAT("NAT 映射", "进程仅监听回环，由 ClicKey 转发指定外部端口到局域网"),
    PASSTHROUGH("透传", "不限制监听地址与协议，直接绑定任意网卡/IPv6/广播");

    /** 模式名称（无 Context：优先读 Application 资源，无上下文时回退中文原文） */
    val label: String get() = rtText(labelRes(), labelText)

    /** 模式说明（无 Context：优先读 Application 资源，无上下文时回退中文原文） */
    val description: String get() = rtText(descriptionRes(), descriptionText)

    /** 模式名称的字符串资源 */
    @StringRes
    fun labelRes(): Int = when (this) {
        LOOPBACK -> R.string.label_net_loopback
        NAT -> R.string.label_net_nat
        PASSTHROUGH -> R.string.label_net_passthrough
    }

    /** 模式说明的字符串资源 */
    @StringRes
    fun descriptionRes(): Int = when (this) {
        LOOPBACK -> R.string.label_net_loopback_desc
        NAT -> R.string.label_net_nat_desc
        PASSTHROUGH -> R.string.label_net_passthrough_desc
    }

    companion object {
        fun from(raw: String?): ExtensionNetworkMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LOOPBACK
    }
}

object ExtensionNetGuard {
    const val ENV_NETWORK_EXPOSED = "CLICKEY_NETWORK_EXPOSED"
    const val ENV_NETWORK_MODE = "CLICKEY_NETWORK_MODE"
    private const val GUARD_FILE_NAME = "clickey_net_guard.cjs"

    fun guardFile(context: Context): File {
        val dir = File(context.filesDir, "guard").apply { mkdirs() }
        val file = File(dir, GUARD_FILE_NAME)
        val content = script(context)
        if (!file.isFile || runCatching { file.readText() != content }.getOrDefault(true)) {
            file.writeText(content, Charsets.UTF_8)
        }
        return file
    }

    fun applyTo(env: MutableMap<String, String>, guardScript: File, networkExposed: Boolean) {
        applyMode(env, guardScript, if (networkExposed) ExtensionNetworkMode.PASSTHROUGH else ExtensionNetworkMode.LOOPBACK)
    }

    fun applyMode(env: MutableMap<String, String>, guardScript: File, mode: ExtensionNetworkMode) {
        env[ENV_NETWORK_MODE] = mode.name.lowercase()
        env[ENV_NETWORK_EXPOSED] = if (mode == ExtensionNetworkMode.PASSTHROUGH) "1" else "0"
        val requireFlag = "--require=${quoteIfNeeded(guardScript.absolutePath)}"
        val existing = env["NODE_OPTIONS"].orEmpty().trim()
        env["NODE_OPTIONS"] = when {
            existing.isBlank() -> requireFlag
            existing.contains(guardScript.name) -> existing
            else -> "$existing $requireFlag"
        }
    }

    private fun quoteIfNeeded(path: String): String =
        if (path.any { it.isWhitespace() }) "\"${path.replace("\"", "\\\"")}\"" else path

    private val json = Json

    private fun jsLiteral(text: String): String =
        json.encodeToString(kotlinx.serialization.serializer<String>(), text)

    internal fun script(context: Context? = null): String {
        val clampPrefix = jsLiteral(
            context?.getString(R.string.rt_net_guard_clamp_prefix)
                ?: "[clickey-net-guard] 未开启「网络暴露」，监听地址 "
        )
        val clampSuffix = jsLiteral(
            context?.getString(R.string.rt_net_guard_clamp_suffix)
                ?: " 已限制为 127.0.0.1（仅本机可访问）\n"
        )
        return """
'use strict';
if (!global.__clickeyNetGuardInstalled) {
  global.__clickeyNetGuardInstalled = true;
  const exposed = process.env.CLICKEY_NETWORK_EXPOSED === '1';
  const clampPrefix = $clampPrefix;
  const clampSuffix = $clampSuffix;
  if (!exposed) {
    const net = require('net');
    const os = require('os');
    const loopbackNames = new Set(['localhost', 'ip6-localhost', '127.0.0.1', '::1']);
    const isLoopback = (host) => {
      if (host === undefined || host === null) return true;
      const h = String(host).trim().toLowerCase().replace(/^\[|\]$/g, '');
      if (loopbackNames.has(h) || h.startsWith('127.')) return true;
      if (h === '::1' || h.startsWith('::ffff:127.')) return true;
      return false;
    };
    const clampHost = (host) => {
      if (isLoopback(host)) return host;
      try {
        process.stderr.write(clampPrefix + String(host) + clampSuffix);
      } catch (_) {}
      return '127.0.0.1';
    };
    const origListen = net.Server.prototype.listen;
    net.Server.prototype.listen = function (...args) {
      if (args.length > 0) {
        const first = args[0];
        if (typeof first === 'object' && first !== null && !Array.isArray(first) &&
            !(first instanceof net.Socket) && !Buffer.isBuffer(first)) {
          if ('host' in first) first.host = clampHost(first.host);
          else if ('port' in first) first.host = '127.0.0.1';
        } else if (typeof first === 'number' || (typeof first === 'string' && /^\d+$/.test(first))) {
          if (args.length > 1 && typeof args[1] === 'string') {
            args[1] = clampHost(args[1]);
          } else if (args.length > 1) {
            args.splice(1, 0, '127.0.0.1');
          } else {
            args.push('127.0.0.1');
          }
        }
      }
      return origListen.apply(this, args);
    };
    try {
      const dgram = require('dgram');
      const origBind = dgram.Socket.prototype.bind;
      dgram.Socket.prototype.bind = function (...args) {
        if (args.length > 0 && typeof args[0] === 'object' && args[0] !== null) {
          if ('address' in args[0]) args[0].address = clampHost(args[0].address);
        } else if (typeof args[1] === 'string') {
          args[1] = clampHost(args[1]);
        }
        return origBind.apply(this, args);
      };
    } catch (_) {}
  }
}
""".trimIndent() + "\n"
    }

    /** 获取本机局域网 IPv4 地址（用于展示网络暴露后的访问 URL）。 */
    fun localLanIpv4(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList()
            ?.filter { it.isUp && !it.isLoopback }
            ?.flatMap { it.inetAddresses.toList() }
            ?.firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }
            ?.hostAddress
    }.getOrNull()
}
