package com.clickey.launcher.tool

import android.content.Context
import com.clickey.launcher.R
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
            title = context.getString(R.string.rt_files_list_title),
            description = context.getString(R.string.rt_files_list_desc),
            capability = AiCapability.FILES,
            inputSchema = objectSchema(
                mapOf(
                    "path" to stringParam(context.getString(R.string.rt_files_param_path_list)),
                    "limit" to intParam(context.getString(R.string.rt_files_param_limit), default = 30, minimum = 1, maximum = 100)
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
            val label = if (path.isNullOrBlank()) context.getString(R.string.rt_files_root) else path
            DeviceToolResult.success(context.getString(R.string.rt_files_list_success, label, entries.size), arr)
        } catch (e: SafException) {
            DeviceToolResult.error(e.code, e.message ?: context.getString(R.string.rt_files_list_failed))
        }
    }

    private fun readFile(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "files.read",
            title = context.getString(R.string.rt_files_read_title),
            description = context.getString(R.string.rt_files_read_desc),
            capability = AiCapability.FILES,
            inputSchema = objectSchema(
                mapOf(
                    "path" to stringParam(context.getString(R.string.rt_files_param_path_read)),
                    "maxChars" to intParam(context.getString(R.string.rt_files_param_max_chars), default = 12000, minimum = 200, maximum = 30000)
                ),
                required = listOf("path")
            )
        )
    ) { args, _ ->
        val path = args.optString("path")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.rt_files_missing_path))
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
            val suffix = if (result.truncated) context.getString(R.string.rt_files_truncated_suffix) else ""
            DeviceToolResult.success(
                context.getString(R.string.rt_files_read_success, result.entry.path, result.text.length, suffix),
                data
            )
        } catch (e: SafException) {
            DeviceToolResult.error(e.code, e.message ?: context.getString(R.string.rt_files_read_failed))
        }
    }

    private fun writeFile(context: Context) = DeviceTool(
        spec = DeviceToolSpec(
            name = "files.write",
            title = context.getString(R.string.rt_files_write_title),
            description = context.getString(R.string.rt_files_write_desc),
            capability = AiCapability.FILES,
            risk = DeviceToolRisk.WRITE,
            inputSchema = objectSchema(
                mapOf(
                    "path" to stringParam(context.getString(R.string.rt_files_param_path_write)),
                    "content" to stringParam(context.getString(R.string.rt_files_param_content)),
                    "overwrite" to booleanParam(context.getString(R.string.rt_files_param_overwrite), default = false)
                ),
                required = listOf("path", "content")
            )
        )
    ) { args, _ ->
        val path = args.optString("path")
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.rt_files_missing_path))
        val content = (args["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: return@DeviceTool DeviceToolResult.error("INVALID_ARGS", context.getString(R.string.rt_files_missing_content))
        val overwrite = args.optBoolean("overwrite", false)
        try {
            val result = SafFileAccess.writeText(context, path, content, overwrite)
            val data = buildJsonObject {
                put("path", result.entry.path)
                put("bytesWritten", result.bytesWritten)
                put("overwritten", result.overwritten)
            }
            val action = if (result.overwritten) {
                context.getString(R.string.rt_files_action_overwritten)
            } else {
                context.getString(R.string.rt_files_action_created)
            }
            DeviceToolResult.success(
                context.getString(R.string.rt_files_write_success, action, result.entry.path, result.bytesWritten),
                data
            )
        } catch (e: SafException) {
            DeviceToolResult.error(e.code, e.message ?: context.getString(R.string.rt_files_write_failed))
        }
    }
}
