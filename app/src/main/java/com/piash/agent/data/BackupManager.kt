package com.piash.agent.data

import android.content.Context
import com.piash.agent.data.local.ConversationEntity
import com.piash.agent.data.local.MemoryEntryEntity
import com.piash.agent.data.local.MessageEntity
import com.piash.agent.data.local.PiashDao
import com.piash.agent.data.local.ProjectEntity
import com.piash.agent.data.local.SkillEntity
import com.piash.agent.data.local.UserPreferencesStore
import com.piash.agent.domain.model.AgentRole
import com.piash.agent.domain.model.PermissionPolicy
import com.piash.agent.domain.model.ProviderType
import com.piash.agent.security.SecureKeyVault
import com.piash.agent.ui.theme.AccentPreset
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Full workspace backup / restore as a single `.zip`, exchanged through the
 * Android Storage Access Framework (callers supply the streams).
 *
 * Contents: conversations + messages, the on-disk skills directory, project
 * metadata, memory entries, app settings, and provider endpoint configuration.
 *
 * API KEYS ARE NEVER EXPORTED. Keys live only in the Android Keystore vault
 * ([SecureKeyVault]) and must be re-entered after restoring on a new install.
 * Import validates the entire archive before any state is modified.
 */
class BackupManager(
    context: Context,
    private val dao: PiashDao,
    private val keyVault: SecureKeyVault,
    private val preferencesStore: UserPreferencesStore
) {
    private val appContext: Context = context.applicationContext
    private val skillsRootDir = File(appContext.filesDir, "skills")

    suspend fun exportBackup(output: OutputStream): Result<String> {
        return try {
            val projects = dao.getAllProjects()
            val conversations = dao.observeAllConversations().first()
            val skills = dao.getAllSkills()
            val memories = dao.observeAllMemories().first()
            val settings = preferencesStore.settingsFlow.first()

            val messages = mutableListOf<MessageEntity>()
            for (conv in conversations) {
                messages.addAll(dao.getMessagesForConversation(conv.id))
            }

            ZipOutputStream(output.buffered()).use { zip ->
                writeEntry(zip, "backup.json", JSONObject().apply {
                    put("app", "PiashAgent")
                    put("formatVersion", FORMAT_VERSION)
                    put("exportedAt", System.currentTimeMillis())
                }.toString(2))
                writeEntry(zip, "data/projects.json", projectsToJson(projects).toString())
                writeEntry(zip, "data/conversations.json", conversationsToJson(conversations).toString())
                writeEntry(zip, "data/messages.json", messagesToJson(messages).toString())
                writeEntry(zip, "data/memories.json", memoriesToJson(memories).toString())
                writeEntry(zip, "data/skills.json", skillsToJson(skills).toString())
                writeEntry(zip, "data/settings.json", settingsToJson().apply {
                    put("darkTheme", settings.darkTheme)
                    put("amoledMode", settings.amoledMode)
                    put("accentPreset", settings.accentPreset.name)
                    put("selectedModelId", settings.selectedModelId)
                    put("maxIterations", settings.maxIterations)
                    put("timeoutSeconds", settings.timeoutSeconds)
                    put("maxTokenBudget", settings.maxTokenBudget)
                    put("sessionCostLimitUsd", settings.sessionCostLimitUsd)
                    put("autoCompactContext", settings.autoCompactContext)
                    put("agentModels", JSONObject().apply {
                        settings.agentModels.forEach { (role, modelId) -> put(role.name, modelId) }
                    })
                    put("toolPolicies", JSONObject().apply {
                        settings.toolPolicies.forEach { (tool, policy) -> put(tool, policy.name) }
                    })
                }.toString())

                // On-disk skill packages (source of truth for SKILL.md content).
                if (skillsRootDir.isDirectory) {
                    skillsRootDir.listFiles()
                        ?.filter { it.isDirectory }
                        ?.sortedBy { it.name }
                        ?.forEach { dir ->
                            val skillFile = File(dir, "SKILL.md")
                            if (skillFile.isFile) {
                                zip.putNextEntry(ZipEntry("skills/${dir.name}/SKILL.md"))
                                zip.write(skillFile.readBytes())
                                zip.closeEntry()
                            }
                        }
                }
            }

            Result.success(
                "Backup exported: ${conversations.size} conversations, ${messages.size} messages, " +
                    "${skills.size} skills, ${projects.size} projects, ${memories.size} memories. " +
                    "API keys are not included."
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun importBackup(input: InputStream): Result<String> {
        return try {
            val entries = readZipEntries(input)

            // ---- Validation phase: parse everything before touching any state. ----
            val manifestBytes = entries["backup.json"]
                ?: throw IllegalArgumentException("Not a PiashAgent backup: backup.json is missing.")
            val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
            require(manifest.optString("app") == "PiashAgent") {
                "Not a PiashAgent backup file."
            }
            require(manifest.optInt("formatVersion", -1) == FORMAT_VERSION) {
                "Unsupported backup format version ${manifest.optInt("formatVersion", -1)} (expected $FORMAT_VERSION)."
            }

            val projects = parseProjects(requiredJsonArray(entries, "data/projects.json"))
            val conversations = parseConversations(requiredJsonArray(entries, "data/conversations.json"))
            val messages = parseMessages(requiredJsonArray(entries, "data/messages.json"))
            val memories = parseMemories(requiredJsonArray(entries, "data/memories.json"))
            val skills = parseSkills(requiredJsonArray(entries, "data/skills.json"))
            val settings = parseSettings(requiredJsonObject(entries, "data/settings.json"))

            // Skill file entries must be exactly skills/<id>/SKILL.md with a safe id.
            val skillFiles = mutableMapOf<String, ByteArray>()
            for ((name, bytes) in entries) {
                if (!name.startsWith("skills/")) continue
                val match = SKILL_ENTRY_REGEX.matchEntire(name)
                    ?: throw IllegalArgumentException("Unexpected skill path in backup: $name")
                val skillId = match.groupValues[1]
                require(skillId != "." && skillId != "..") { "Unsafe skill id in backup: $skillId" }
                skillFiles[skillId] = bytes
            }

            // ---- Apply phase: everything parsed and validated above. ----
            projects.forEach { dao.upsertProject(it) }
            conversations.forEach { dao.upsertConversation(it) }
            messages.forEach { dao.upsertMessage(it) }
            memories.forEach { dao.upsertMemory(it) }

            val skillEntitiesById = skills.associateBy { it.id }
            val allSkillIds = skillEntitiesById.keys + skillFiles.keys
            for (skillId in allSkillIds) {
                val dir = File(skillsRootDir, skillId).apply { mkdirs() }
                val file = File(dir, "SKILL.md")
                val content = skillFiles[skillId]
                    ?: skillEntitiesById[skillId]?.rawSkillMd?.takeIf { it.isNotBlank() }
                        ?.toByteArray(Charsets.UTF_8)
                if (content != null) {
                    file.writeBytes(content)
                }
                val entity = skillEntitiesById[skillId]
                if (entity != null) {
                    dao.upsertSkill(entity.copy(filePath = file.absolutePath))
                }
            }

            preferencesStore.updateTheme(settings.darkTheme, settings.amoledMode, settings.accentPreset)
            preferencesStore.setSelectedModel(settings.selectedModelId)
            settings.agentModels.forEach { (role, modelId) ->
                preferencesStore.setAgentRoleModel(role, modelId)
            }
            settings.toolPolicies.forEach { (tool, policy) ->
                preferencesStore.setToolPolicy(tool, policy)
            }
            preferencesStore.updateAgentLimits(
                settings.maxIterations,
                settings.timeoutSeconds,
                settings.maxTokenBudget,
                settings.sessionCostLimitUsd,
                settings.autoCompactContext
            )
            settings.providerEndpoints.forEach { (provider, url) ->
                keyVault.saveEndpointUrl(provider, url)
            }

            Result.success(
                "Backup restored: ${conversations.size} conversations, ${messages.size} messages, " +
                    "${skills.size} skills, ${projects.size} projects, ${memories.size} memories, plus settings. " +
                    "API keys were not part of the backup — re-enter them in Settings > AI Providers."
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ------------------------------------------------------------------ I/O --

    private fun writeEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun readZipEntries(input: InputStream): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        var totalBytes = 0L
        ZipInputStream(input.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val bytes = zip.readBytes()
                    require(bytes.size <= MAX_ENTRY_BYTES) {
                        "Backup entry is too large: ${entry.name}"
                    }
                    totalBytes += bytes.size
                    require(totalBytes <= MAX_TOTAL_BYTES) { "Backup archive is too large." }
                    map[entry.name] = bytes
                }
                entry = zip.nextEntry
            }
        }
        return map
    }

    private fun requiredJsonArray(entries: Map<String, ByteArray>, name: String): JSONArray {
        val bytes = entries[name]
            ?: throw IllegalArgumentException("Backup is missing $name.")
        return JSONArray(String(bytes, Charsets.UTF_8))
    }

    private fun requiredJsonObject(entries: Map<String, ByteArray>, name: String): JSONObject {
        val bytes = entries[name]
            ?: throw IllegalArgumentException("Backup is missing $name.")
        return JSONObject(String(bytes, Charsets.UTF_8))
    }

    // -------------------------------------------------------------- Export --

    private fun projectsToJson(projects: List<ProjectEntity>): JSONArray {
        val arr = JSONArray()
        projects.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("description", p.description)
                put("rootPath", p.rootPath)
                put("instructions", p.instructions)
                put("gitBranch", p.gitBranch)
                put("activeSkillsCsv", p.activeSkillsCsv)
                put("createdAt", p.createdAt)
                put("updatedAt", p.updatedAt)
            })
        }
        return arr
    }

    private fun conversationsToJson(conversations: List<ConversationEntity>): JSONArray {
        val arr = JSONArray()
        conversations.forEach { c ->
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("projectId", c.projectId)
                put("title", c.title)
                put("parentConversationId", c.parentConversationId ?: JSONObject.NULL)
                put("modelId", c.modelId)
                put("providerName", c.providerName)
                put("totalTokens", c.totalTokens)
                put("estimatedCostUsd", c.estimatedCostUsd)
                put("createdAt", c.createdAt)
                put("updatedAt", c.updatedAt)
            })
        }
        return arr
    }

    private fun messagesToJson(messages: List<MessageEntity>): JSONArray {
        val arr = JSONArray()
        messages.forEach { m ->
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("conversationId", m.conversationId)
                put("role", m.role)
                put("content", m.content)
                put("thinkingSummary", m.thinkingSummary)
                put("toolCallsJson", m.toolCallsJson)
                put("fileDiffsJson", m.fileDiffsJson)
                put("attachmentsCsv", m.attachmentsCsv)
                put("modelUsed", m.modelUsed)
                put("tokensEstimated", m.tokensEstimated)
                put("createdAt", m.createdAt)
            })
        }
        return arr
    }

    private fun memoriesToJson(memories: List<MemoryEntryEntity>): JSONArray {
        val arr = JSONArray()
        memories.forEach { m ->
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("level", m.level)
                put("scopeId", m.scopeId)
                put("memoryKey", m.memoryKey)
                put("memoryValue", m.memoryValue)
                put("updatedAt", m.updatedAt)
            })
        }
        return arr
    }

    private fun skillsToJson(skills: List<SkillEntity>): JSONArray {
        val arr = JSONArray()
        skills.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("description", s.description)
                put("version", s.version)
                put("instructions", s.instructions)
                put("requiredToolsCsv", s.requiredToolsCsv)
                put("permissionsCsv", s.permissionsCsv)
                put("referencesText", s.referencesText)
                put("isBuiltIn", s.isBuiltIn)
                put("isEnabled", s.isEnabled)
                put("rawSkillMd", s.rawSkillMd)
                put("updatedAt", s.updatedAt)
            })
        }
        return arr
    }

    /**
     * Provider endpoints are configuration, not secrets, so custom endpoints
     * are backed up. Only non-default URLs are written. API keys (and the
     * Firebase pseudo-endpoint) are never included.
     */
    private fun settingsToJson(): JSONObject {
        val endpoints = JSONObject()
        ProviderType.entries
            .filter { it != ProviderType.GOOGLE_GEMINI }
            .forEach { provider ->
                val url = keyVault.getEndpointUrl(provider)
                if (url != provider.defaultBaseUrl) {
                    endpoints.put(provider.name, url)
                }
            }
        return JSONObject().put("providerEndpoints", endpoints)
    }

    // -------------------------------------------------------------- Import --

    private fun requiredId(obj: JSONObject, what: String): String {
        val id = obj.optString("id")
        require(id.isNotBlank()) { "Backup contains a $what entry without an id." }
        return id
    }

    private fun parseProjects(arr: JSONArray): List<ProjectEntity> {
        val out = mutableListOf<ProjectEntity>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                ProjectEntity(
                    id = requiredId(o, "project"),
                    name = o.optString("name"),
                    description = o.optString("description"),
                    rootPath = o.optString("rootPath"),
                    instructions = o.optString("instructions"),
                    gitBranch = o.optString("gitBranch", "main"),
                    activeSkillsCsv = o.optString("activeSkillsCsv"),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    private fun parseConversations(arr: JSONArray): List<ConversationEntity> {
        val out = mutableListOf<ConversationEntity>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                ConversationEntity(
                    id = requiredId(o, "conversation"),
                    projectId = o.optString("projectId"),
                    title = o.optString("title"),
                    parentConversationId = if (o.isNull("parentConversationId")) {
                        null
                    } else {
                        o.optString("parentConversationId").ifBlank { null }
                    },
                    modelId = o.optString("modelId", "deepseek-chat"),
                    providerName = o.optString("providerName", "DEEPSEEK"),
                    totalTokens = o.optInt("totalTokens", 0),
                    estimatedCostUsd = o.optDouble("estimatedCostUsd", 0.0),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    private fun parseMessages(arr: JSONArray): List<MessageEntity> {
        val out = mutableListOf<MessageEntity>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                MessageEntity(
                    id = requiredId(o, "message"),
                    conversationId = o.optString("conversationId"),
                    role = o.optString("role", "USER"),
                    content = o.optString("content"),
                    thinkingSummary = o.optString("thinkingSummary"),
                    toolCallsJson = o.optString("toolCallsJson", "[]"),
                    fileDiffsJson = o.optString("fileDiffsJson", "[]"),
                    attachmentsCsv = o.optString("attachmentsCsv"),
                    modelUsed = o.optString("modelUsed", "deepseek-chat"),
                    tokensEstimated = o.optInt("tokensEstimated", 0),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    private fun parseMemories(arr: JSONArray): List<MemoryEntryEntity> {
        val out = mutableListOf<MemoryEntryEntity>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                MemoryEntryEntity(
                    id = requiredId(o, "memory"),
                    level = o.optString("level", "PROJECT"),
                    scopeId = o.optString("scopeId", "GLOBAL"),
                    memoryKey = o.optString("memoryKey"),
                    memoryValue = o.optString("memoryValue"),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    private fun parseSkills(arr: JSONArray): List<SkillEntity> {
        val out = mutableListOf<SkillEntity>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = requiredId(o, "skill")
            out.add(
                SkillEntity(
                    id = id,
                    name = o.optString("name", id),
                    description = o.optString("description"),
                    version = o.optString("version", "1.0.0"),
                    instructions = o.optString("instructions"),
                    requiredToolsCsv = o.optString("requiredToolsCsv"),
                    permissionsCsv = o.optString("permissionsCsv"),
                    referencesText = o.optString("referencesText"),
                    isBuiltIn = o.optBoolean("isBuiltIn", false),
                    isEnabled = o.optBoolean("isEnabled", true),
                    // Recomputed against this install's filesDir when applied.
                    filePath = "",
                    rawSkillMd = o.optString("rawSkillMd"),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    private data class ParsedSettings(
        val darkTheme: Boolean,
        val amoledMode: Boolean,
        val accentPreset: AccentPreset,
        val selectedModelId: String,
        val maxIterations: Int,
        val timeoutSeconds: Int,
        val maxTokenBudget: Int,
        val sessionCostLimitUsd: Double,
        val autoCompactContext: Boolean,
        val agentModels: Map<AgentRole, String>,
        val toolPolicies: Map<String, PermissionPolicy>,
        val providerEndpoints: Map<ProviderType, String>
    )

    private fun parseSettings(o: JSONObject): ParsedSettings {
        val roleModels = mutableMapOf<AgentRole, String>()
        val roleJson = o.optJSONObject("agentModels") ?: JSONObject()
        for (key in roleJson.keys()) {
            val role = AgentRole.entries.firstOrNull { it.name == key } ?: continue
            val modelId = roleJson.optString(key)
            if (modelId.isNotBlank()) roleModels[role] = modelId
        }

        val toolPolicies = mutableMapOf<String, PermissionPolicy>()
        val policyJson = o.optJSONObject("toolPolicies") ?: JSONObject()
        for (key in policyJson.keys()) {
            val policy = PermissionPolicy.entries.firstOrNull { it.name == policyJson.optString(key) }
            if (policy != null) toolPolicies[key] = policy
        }

        val endpoints = mutableMapOf<ProviderType, String>()
        val endpointJson = o.optJSONObject("providerEndpoints") ?: JSONObject()
        for (key in endpointJson.keys()) {
            val provider = ProviderType.entries.firstOrNull { it.name == key } ?: continue
            if (provider == ProviderType.GOOGLE_GEMINI) continue // Firebase pseudo-endpoint, not a URL.
            val url = endpointJson.optString(key)
            if (url.isNotBlank()) endpoints[provider] = url
        }

        return ParsedSettings(
            darkTheme = o.optBoolean("darkTheme", true),
            amoledMode = o.optBoolean("amoledMode", true),
            accentPreset = AccentPreset.entries.firstOrNull { it.name == o.optString("accentPreset") }
                ?: AccentPreset.CYAN,
            selectedModelId = o.optString("selectedModelId", "deepseek-chat"),
            maxIterations = o.optInt("maxIterations", 6),
            timeoutSeconds = o.optInt("timeoutSeconds", 60),
            maxTokenBudget = o.optInt("maxTokenBudget", 128_000),
            sessionCostLimitUsd = o.optDouble("sessionCostLimitUsd", 5.0),
            autoCompactContext = o.optBoolean("autoCompactContext", true),
            agentModels = roleModels,
            toolPolicies = toolPolicies,
            providerEndpoints = endpoints
        )
    }

    companion object {
        const val FORMAT_VERSION = 1
        private const val MAX_ENTRY_BYTES = 32 * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 128 * 1024 * 1024
        private val SKILL_ENTRY_REGEX = Regex("^skills/([A-Za-z0-9._-]+)/SKILL\\.md$")
    }
}
