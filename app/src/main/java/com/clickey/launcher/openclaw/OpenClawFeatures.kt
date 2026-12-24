package com.clickey.launcher.openclaw

import android.util.Base64
import com.clickey.launcher.R
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class OcSkill(
    val key: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
    val installed: Boolean,
    val version: String?,
    val source: String?,
    val missing: List<String>
)

data class OcSkillSearchResult(
    val slug: String,
    val name: String,
    val description: String,
    val version: String?
)

data class OcCronJob(
    val id: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
    val scheduleText: String,
    val sessionTarget: String,
    val payloadText: String,
    val nextRunAtMs: Long?,
    val lastRunAtMs: Long?,
    val lastRunStatus: String?,
    val lastRunError: String?
)

data class OcCronRun(
    val runId: String,
    val jobId: String,
    val status: String,
    val startedAtMs: Long?,
    val finishedAtMs: Long?,
    val summary: String,
    val error: String?
)

data class OcWorkspaceEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long?,
    val modifiedAt: Long?
)

data class OcWorkspaceFile(
    val path: String,
    val content: String,
    val truncated: Boolean,
    val mimeType: String?
)

data class OcAgent(
    val id: String,
    val name: String,
    val workspace: String?
)

suspend fun OpenClawClient.skillsStatus(agentId: String? = null): List<OcSkill> {
    val res = rpc("skills.status", buildJsonObject {
        if (!agentId.isNullOrBlank()) put("agentId", agentId)
    })
    val arr = res.arr("skills") ?: res.arr("items") ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val key = obj["skillKey"].str() ?: obj["key"].str() ?: obj["name"].str() ?: return@mapNotNull null
        OcSkill(
            key = key,
            name = obj["name"].str() ?: key,
            description = obj["description"].str().orEmpty(),
            enabled = obj["enabled"].bool() ?: true,
            installed = obj["installed"].bool() ?: true,
            version = obj["version"].str(),
            source = obj["source"].str(),
            missing = obj.arr("missing")?.mapNotNull { it.str() }.orEmpty()
        )
    }
}

suspend fun OpenClawClient.skillsSearch(query: String, limit: Int = 20): List<OcSkillSearchResult> {
    val res = rpc("skills.search", buildJsonObject {
        put("query", query)
        put("limit", limit)
    })
    val arr = res.arr("results") ?: res.arr("skills") ?: res.arr("items") ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val slug = obj["slug"].str() ?: obj["name"].str() ?: return@mapNotNull null
        OcSkillSearchResult(
            slug = slug,
            name = obj["name"].str() ?: obj["displayName"].str() ?: slug,
            description = obj["description"].str().orEmpty(),
            version = obj["version"].str()
        )
    }
}

suspend fun OpenClawClient.skillsDetail(skillKey: String, agentId: String? = null): JsonObject =
    rpc("skills.detail", buildJsonObject {
        put("skillKey", skillKey)
        if (!agentId.isNullOrBlank()) put("agentId", agentId)
    })

suspend fun OpenClawClient.skillsSetEnabled(skillKey: String, enabled: Boolean) {
    rpc("skills.update", buildJsonObject {
        put("skillKey", skillKey)
        put("enabled", enabled)
    })
}

suspend fun OpenClawClient.skillsInstall(slug: String, agentId: String? = null, version: String? = null) {
    rpc("skills.install", buildJsonObject {
        put("source", "clawhub")
        put("slug", slug)
        if (!version.isNullOrBlank()) put("version", version)
        if (!agentId.isNullOrBlank()) put("agentId", agentId)
    }, timeoutMs = 90_000L)
}

suspend fun OpenClawClient.skillsUpdate(slug: String? = null, all: Boolean = false, agentId: String? = null) {
    rpc("skills.update", buildJsonObject {
        put("source", "clawhub")
        if (all) put("all", true) else if (!slug.isNullOrBlank()) put("slug", slug)
        if (!agentId.isNullOrBlank()) put("agentId", agentId)
    }, timeoutMs = 90_000L)
}

suspend fun OpenClawClient.cronStatus(): JsonObject = rpc("cron.status")

suspend fun OpenClawClient.cronList(includeDisabled: Boolean = true): List<OcCronJob> {
    val res = rpc("cron.list", buildJsonObject {
        put("includeDisabled", includeDisabled)
        put("limit", 200)
    })
    val arr = res.arr("jobs") ?: res.arr("items") ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val id = obj["id"].str() ?: obj["jobId"].str() ?: return@mapNotNull null
        val schedule = obj.obj("schedule")
        val scheduleText = when (schedule?.get("kind").str()) {
            "cron" -> "cron: ${schedule?.get("expr").str().orEmpty()}"
            "every" -> str(R.string.core_cron_every, (schedule?.get("everyMs").long() ?: 0L) / 1000)
            "at" -> str(R.string.core_cron_once, schedule?.get("at").str().orEmpty())
            else -> schedule?.get("kind").str() ?: str(R.string.core_cron_unknown_schedule)
        }
        val payload = obj.obj("payload")
        val state = obj.obj("state")
        OcCronJob(
            id = id,
            name = obj["name"].str() ?: obj["displayName"].str() ?: id,
            description = obj["description"].str().orEmpty(),
            enabled = obj["enabled"].bool() ?: true,
            scheduleText = scheduleText,
            sessionTarget = obj["sessionTarget"].str().orEmpty(),
            payloadText = payload?.get("message").str() ?: payload?.get("text").str() ?: payload?.get("kind").str().orEmpty(),
            nextRunAtMs = obj["nextRunAtMs"].long() ?: state?.get("nextRunAtMs").long(),
            lastRunAtMs = obj["lastRunAtMs"].long() ?: state?.get("lastRunAtMs").long(),
            lastRunStatus = obj["lastRunStatus"].str() ?: state?.get("lastRunStatus").str(),
            lastRunError = obj["lastRunError"].str() ?: state?.get("lastRunError").str()
        )
    }
}

suspend fun OpenClawClient.cronAdd(
    name: String,
    scheduleKind: String,
    scheduleValue: String,
    message: String,
    sessionTarget: String = "isolated",
    tz: String = java.util.TimeZone.getDefault().id
) {
    val schedule = when (scheduleKind) {
        "every" -> buildJsonObject {
            put("kind", "every")
            put("everyMs", scheduleValue.toLong())
        }
        "at" -> buildJsonObject {
            put("kind", "at")
            put("at", scheduleValue)
        }
        else -> buildJsonObject {
            put("kind", "cron")
            put("expr", scheduleValue)
            put("tz", tz)
        }
    }
    rpc("cron.add", buildJsonObject {
        put("name", name)
        put("enabled", true)
        put("schedule", schedule)
        put("sessionTarget", sessionTarget)
        put("wakeMode", "now")
        put("payload", buildJsonObject {
            put("kind", "agentTurn")
            put("message", message)
        })
        put("delivery", buildJsonObject {
            put("mode", "announce")
        })
    })
}

suspend fun OpenClawClient.cronSetEnabled(job: OcCronJob, enabled: Boolean) {
    rpc("cron.update", buildJsonObject {
        put("id", job.id)
        put("patch", buildJsonObject { put("enabled", enabled) })
    })
}

suspend fun OpenClawClient.cronRemove(id: String) {
    rpc("cron.remove", buildJsonObject { put("id", id) })
}

suspend fun OpenClawClient.cronRun(id: String) {
    rpc("cron.run", buildJsonObject {
        put("id", id)
        put("mode", "force")
    })
}

suspend fun OpenClawClient.cronRuns(jobId: String? = null, limit: Int = 30): List<OcCronRun> {
    val res = rpc("cron.runs", buildJsonObject {
        if (!jobId.isNullOrBlank()) put("jobId", jobId)
        put("limit", limit)
    })
    val arr = res.arr("entries") ?: res.arr("runs") ?: res.arr("items") ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        OcCronRun(
            runId = obj["runId"].str().orEmpty(),
            jobId = obj["jobId"].str().orEmpty(),
            status = obj["status"].str() ?: obj["completionStatus"].str().orEmpty(),
            startedAtMs = obj["startedAtMs"].long() ?: obj["ts"].long(),
            finishedAtMs = obj["finishedAtMs"].long(),
            summary = obj["summary"].str() ?: obj.obj("result")?.get("summary").str().orEmpty(),
            error = obj["error"].str()
        )
    }
}

suspend fun OpenClawClient.agentsListTyped(): List<OcAgent> {
    val res = rpc("agents.list")
    val arr = res.arr("agents") ?: res.arr("items") ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val id = obj["id"].str() ?: obj["agentId"].str() ?: return@mapNotNull null
        OcAgent(
            id = id,
            name = obj["name"].str() ?: obj["displayName"].str() ?: id,
            workspace = obj["workspace"].str()
        )
    }
}

suspend fun OpenClawClient.workspaceList(
    agentId: String,
    path: String = "",
    offset: Int = 0,
    limit: Int = 100
): List<OcWorkspaceEntry> {
    val res = rpc("agents.workspace.list", buildJsonObject {
        put("agentId", agentId)
        if (path.isNotBlank()) put("path", path)
        put("offset", offset)
        put("limit", limit)
    })
    val arr = res.arr("entries") ?: res.arr("items") ?: res.arr("files") ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val entryPath = obj["path"].str() ?: obj["name"].str() ?: return@mapNotNull null
        val kind = obj["kind"].str() ?: obj["type"].str()
        OcWorkspaceEntry(
            path = entryPath,
            name = obj["name"].str() ?: entryPath.substringAfterLast('/'),
            isDirectory = obj["isDirectory"].bool() ?: (kind == "directory" || kind == "dir"),
            size = obj["size"].long() ?: obj["sizeBytes"].long(),
            modifiedAt = obj["modifiedAt"].long() ?: obj["mtimeMs"].long()
        )
    }
}

suspend fun OpenClawClient.workspaceGet(agentId: String, path: String): OcWorkspaceFile {
    val res = rpc("agents.workspace.get", buildJsonObject {
        put("agentId", agentId)
        put("path", path)
    })
    val encoding = res["encoding"].str()
    val raw = res["content"].str() ?: res["text"].str().orEmpty()
    val text = if (encoding == "base64") {
        runCatching { String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault(raw)
    } else raw
    return OcWorkspaceFile(
        path = path,
        content = text,
        truncated = res["truncated"].bool() == true,
        mimeType = res["mimeType"].str()
    )
}

suspend fun OpenClawClient.terminalOpen(agentId: String? = null, sessionKey: String? = null, cols: Int = 80, rows: Int = 24): JsonObject =
    rpcLong("terminal.open", buildJsonObject {
        if (!agentId.isNullOrBlank()) put("agentId", agentId)
        if (!sessionKey.isNullOrBlank()) put("sessionKey", sessionKey)
        put("cols", cols)
        put("rows", rows)
    }, timeoutMs = 30_000L)

suspend fun OpenClawClient.terminalAttach(sessionId: String): JsonObject =
    rpc("terminal.attach", buildJsonObject { put("sessionId", sessionId) })

suspend fun OpenClawClient.terminalInput(sessionId: String, data: String) {
    rpc("terminal.input", buildJsonObject {
        put("sessionId", sessionId)
        put("data", data)
    })
}

suspend fun OpenClawClient.terminalResize(sessionId: String, cols: Int, rows: Int) {
    rpc("terminal.resize", buildJsonObject {
        put("sessionId", sessionId)
        put("cols", cols)
        put("rows", rows)
    })
}

suspend fun OpenClawClient.terminalClose(sessionId: String) {
    rpc("terminal.close", buildJsonObject { put("sessionId", sessionId) })
}

suspend fun OpenClawClient.terminalList(): JsonObject = rpc("terminal.list")

suspend fun OpenClawClient.talkSpeak(text: String, voiceId: String? = null): JsonObject =
    rpc("talk.speak", buildJsonObject {
        put("text", text)
        if (!voiceId.isNullOrBlank()) put("voiceId", voiceId)
    }, timeoutMs = 30_000L)
