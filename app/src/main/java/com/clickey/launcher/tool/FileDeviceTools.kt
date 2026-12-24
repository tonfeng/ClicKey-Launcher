package com.clickey.launcher.tool

import android.content.Context
import com.clickey.launcher.data.AiCapability
import com.clickey.launcher.data.SafException
import com.clickey.launcher.data.SafFileAccess
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object FileDeviceTools {
    fun create(context: Context): List<DeviceTool> = listOf(
        listFiles(context),
        readFile(context),
        writeFile(context)
    )

    private fun listFiles(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "files.list",
            title = "列出文件",
            description = "列出已授权文件夹内的文件和子文件夹（相对路径，留空列出根目录）",
            capability = AiCapability.FILES,
            inputSchema = objectSchema(
                mapOf(
                    "path" to stringParam("可选：授权文件夹内的相对目录路径，留空为根目录"),
                    "limit" to intParam("返回数量上限", default = 30, minimum = 1, maximum = 100)
                )
            )
        )
    ) { args, _ ->
        val path = args.optString("path")
        val limit = args.optInt("limit", 30).coerceIn(1, 100)
        try {
            val entries = SafFileAccess.list(context, path, limit)
            val arr = buildJsonArray {
                entries.forEach { e ->
                    add(buildJsonObject {
                        put("name", e.name)
                        put("path", e.path)
                        put("type", if (e.isDirectory) "dir" else "file")
                        if (!e.isDirectory) put("sizeBytes", e.sizeBytes)
                        if (e.lastModified > 0L) put("lastModified", e.lastModified)
                    })
                }
            }
            val label = if (path.isNullOrBlank()) "根目录" else path
            DeviceToolResult.success("「$label」返回 ${entries.size} 项", arr)
        } catch (e: SafException) {
            DeviceToolResult.error(e.code, e.message ?: "列出文件失败")
        }
    }

    private fun readFile(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "files.read",
            title = "读取文件",
            description = "读取已授权文件夹内的文本文件或 Office/Excel/PPT/PDF 文档内容（自动提取文字，超长自动截断）",
            capability = AiCapability.FILES,
            inputSchema = objectSchema(
                mapOf(
                    "path" to stringParam("授权文件夹内的相对文件路径"),
                    "maxChars" to intParam("最多返回字符数", default = 12000, minimum = 200, maximum = 30000)
                ),
                required = listOf("path")
            )
        )
    ) { args, _ ->
        val path = args.optString("path")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少文件路径 path")
        val maxChars = args.optInt("maxChars", 12000).coerceIn(200, 30000)
        try {
            val result = try {
                SafFileAccess.readText(context, path, maxChars)
            } catch (e: SafException) {
                if (e.code in setOf("BINARY_FILE", "FILE_TOO_LARGE") && com.clickey.launcher.cli.ModelFileCapabilities.isExtractableDocument(path)) {
                    SafFileAccess.extractDocument(context, path, maxChars)
                } else throw e
            }
            val data = buildJsonObject {
                put("path", result.entry.path)
                put("sizeBytes", result.entry.sizeBytes)
                put("truncated", result.truncated)
                put("content", result.text)
            }
            val suffix = if (result.truncated) "，内容已截断" else ""
            DeviceToolResult.success("已读取 ${result.entry.path}（${result.text.length} 字符$suffix）", data)
        } catch (e: SafException) {
            DeviceToolResult.error(e.code, e.message ?: "读取文件失败")
        }
    }

    private fun writeFile(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "files.write",
            title = "写入文件",
            description = "在已授权文件夹内创建或覆盖文本文件（写操作，默认不覆盖已有文件）",
            capability = AiCapability.FILES,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "path" to stringParam("授权文件夹内的相对文件路径，如 notes/todo.txt"),
                    "content" to stringParam("要写入的文本内容"),
                    "overwrite" to booleanParam("文件已存在时是否覆盖", default = false)
                ),
                required = listOf("path", "content")
            )
        )
    ) { args, _ ->
        val path = args.optString("path")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少文件路径 path")
        val content = (args["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", "缺少写入内容 content")
        val overwrite = args.optBoolean("overwrite", false)
        try {
            val result = SafFileAccess.writeText(context, path, content, overwrite)
            val data = buildJsonObject {
                put("path", result.entry.path)
                put("bytesWritten", result.bytesWritten)
                put("overwritten", result.overwritten)
            }
            val action = if (result.overwritten) "已覆盖" else "已创建"
            DeviceToolResult.success("$action ${result.entry.path}（${result.bytesWritten} 字节）", data)
        } catch (e: SafException) {
            DeviceToolResult.error(e.code, e.message ?: "写入文件失败")
        }
    }
}
