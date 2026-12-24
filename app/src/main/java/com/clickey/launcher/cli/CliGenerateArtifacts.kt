package com.clickey.launcher.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * 生成型能力的产物提取。
 *
 * mmx 的三类生成命令（image generate / speech synthesize / video generate）
 * 输出 JSON 中均带 `saved` 数组，元素为落盘后的绝对路径。
 */
object CliGenerateArtifacts {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 从 CLI 原始输出中解析 saved 路径列表。 */
    fun parseSavedPaths(raw: String): List<String> {
        val text = raw.trim()
        if (!text.startsWith("{")) return emptyList()
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val obj = root as? JsonObject ?: return emptyList()
        // saved 既可能是数组（image generate），也可能是单个字符串（speech synthesize / video generate）
        return when (val saved = obj["saved"]) {
            is JsonArray -> saved.mapNotNull { it.jsonPrimitive.contentOrNullSafe() }
            is JsonPrimitive -> listOfNotNull(saved.contentOrNullSafe())
            else -> emptyList()
        }
    }

    /**
     * 解析产物文件列表。
     *
     * 优先用 saved 里的路径；路径不存在时按文件名回退到输出目录查找。
     * saved 缺失时依次回退到指定输出文件、输出目录中的全部文件。
     */
    fun collect(raw: String, outDir: File, outFile: File): List<File> {
        val fromJson: List<File> = parseSavedPaths(raw).flatMap { path ->
            val f = File(path)
            when {
                f.isFile -> listOf(f)
                // saved 可能是目录（image generate 的 --out-dir 场景）
                f.isDirectory -> f.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
                else -> listOfNotNull(File(outDir, f.name).takeIf { it.isFile })
            }
        }
        if (fromJson.isNotEmpty()) return fromJson
        if (outFile.isFile) return listOf(outFile)
        // 按文件名排序保证确定性（mmx 产物形如 image_001.jpg，名字序即生成序）
        return outDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
    }

    private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? =
        runCatching { this.content }.getOrNull()
}
