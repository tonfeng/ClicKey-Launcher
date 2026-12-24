package com.clickey.launcher.cli

import android.content.Context
import com.clickey.launcher.R
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

object CliAdapterCatalog {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()

    @Volatile
    private var cachedSpecs: Map<String, CliAdapterSpec>? = null

    @Serializable
    data class CliAdapterSpec(
        val aiEntry: String = "",
        val aiCapable: Boolean = true,
        val model: String = "",
        val auth: CliExtAuthSpec? = null,
        val aiOutput: CliExtOutputSpec? = null,
        val visionEntry: String = "",
        val transcribeEntry: String = "",
        val documentEntry: String = "",
        val documentMimeTypes: List<String> = emptyList(),
        val capabilities: List<CliExtCapability> = emptyList(),
        val imageEntry: String = "",
        val videoEntry: String = "",
        val speechEntry: String = "",
        val searchEntry: String = ""
    )

    fun load(context: Context): Map<String, CliAdapterSpec> {
        cachedSpecs?.let { return it }
        val remote = File(context.filesDir, "cli_adapters.json")
        val raw = if (remote.isFile) {
            runCatching { remote.readText() }.getOrNull()
        } else null
        val bundled = raw ?: runCatching {
            context.assets.open("cli_adapters.json").bufferedReader().use { it.readText() }
        }.getOrDefault("{}")
        return parseSpecs(bundled).also { cachedSpecs = it }
    }

    fun parseSpecs(raw: String): Map<String, CliAdapterSpec> =
        runCatching { json.decodeFromString<Map<String, CliAdapterSpec>>(raw) }
            .getOrDefault(emptyMap())
            .mapKeys { (key, _) -> key.lowercase().removePrefix("/") }

    fun applyTo(
        manifest: CliExtManifest,
        packageName: String = "",
        specs: Map<String, CliAdapterSpec>,
        probed: List<CliExtCapability> = emptyList()
    ): CliExtManifest {
        val binName = manifest.entry.substringBefore(" ").substringAfterLast('/')
        val keys = listOf(manifest.id, manifest.name, packageName, binName)
            .map { it.lowercase().removePrefix("/") }
            .filter { it.isNotBlank() }
        val spec = keys.firstNotNullOfOrNull { specs[it] }
        // 能力声明优先级：manifest 内联声明（作者）> 适配表（人工维护）> 探测结果（自动发现）
        val capabilities = CliCapabilityProbe.mergeCapabilities(
            probed,
            spec?.capabilities.orEmpty(),
            manifest.capabilities
        )
        if (spec == null) return manifest.copy(
            visionEntry = manifest.visionEntry.ifBlank { builtinMediaEntry(keys, vision = true) },
            transcribeEntry = manifest.transcribeEntry.ifBlank { builtinMediaEntry(keys, vision = false) },
            capabilities = capabilities
        )
        val specAuth = spec.auth
        val mergedAuth = if (specAuth == null) manifest.auth else manifest.auth.copy(
            mode = if (manifest.auth.mode == "api_key" && specAuth.mode.isNotBlank()) specAuth.mode else manifest.auth.mode,
            env = if ((manifest.auth.env.isBlank() || manifest.auth.env == "CLICKEY_API_KEY") && specAuth.env.isNotBlank()) specAuth.env else manifest.auth.env,
            loginUrl = manifest.auth.loginUrl.ifBlank { specAuth.loginUrl },
            loginArgs = manifest.auth.loginArgs.ifBlank { specAuth.loginArgs }
        )
        return manifest.copy(
            aiEntry = manifest.aiEntry.ifBlank { spec.aiEntry },
            aiCapable = manifest.aiCapable || spec.aiCapable,
            model = manifest.model.ifBlank { spec.model },
            auth = mergedAuth,
            aiOutput = if (manifest.aiOutput == CliExtOutputSpec(mode = "auto")) spec.aiOutput ?: manifest.aiOutput else manifest.aiOutput,
            visionEntry = manifest.visionEntry.ifBlank { spec.visionEntry }.ifBlank { builtinMediaEntry(keys, vision = true) },
            transcribeEntry = manifest.transcribeEntry.ifBlank { spec.transcribeEntry }.ifBlank { builtinMediaEntry(keys, vision = false) },
            documentEntry = manifest.documentEntry.ifBlank { spec.documentEntry },
            documentMimeTypes = manifest.documentMimeTypes.ifEmpty { spec.documentMimeTypes },
            capabilities = capabilities,
            imageEntry = manifest.imageEntry.ifBlank { spec.imageEntry },
            videoEntry = manifest.videoEntry.ifBlank { spec.videoEntry },
            speechEntry = manifest.speechEntry.ifBlank { spec.speechEntry },
            searchEntry = manifest.searchEntry.ifBlank { spec.searchEntry }
        )
    }

    private fun builtinMediaEntry(keys: List<String>, vision: Boolean): String {
        val isMinimax = keys.any { it == "mmx" || it == "mmx-cli" || "minimax" in it }
        if (!isMinimax) return ""
        return if (vision) {
            "vision describe --image \"{file}\" --prompt \"{prompt}\" --output json --non-interactive --no-color"
        } else {
            "speech transcribe --file \"{file}\" --output json --non-interactive --no-color"
        }
    }

    fun applyTo(context: Context, manifest: CliExtManifest, packageName: String = ""): CliExtManifest =
        applyTo(manifest, packageName, load(context))

    fun updateFromUrl(context: Context, url: String): String {
        require(url.startsWith("http://") || url.startsWith("https://")) { context.getString(R.string.cli_ext_catalog_invalid_url) }
        val body = http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val specs = parseSpecs(body)
        require(specs.isNotEmpty()) { context.getString(R.string.cli_ext_catalog_empty) }
        File(context.filesDir, "cli_adapters.json").writeText(body)
        cachedSpecs = specs
        return context.getString(R.string.cli_ext_catalog_updated, specs.size)
    }

    fun reset(context: Context) {
        File(context.filesDir, "cli_adapters.json").delete()
        cachedSpecs = null
    }

    fun serializeSpecs(specs: Map<String, CliAdapterSpec>): String = json.encodeToString(specs)
}
