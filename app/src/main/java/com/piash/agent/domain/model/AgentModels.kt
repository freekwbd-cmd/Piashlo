package com.piash.agent.domain.model

import java.util.concurrent.CopyOnWriteArrayList

enum class ProviderType(
    val displayName: String,
    val defaultBaseUrl: String,
    val requiresApiKey: Boolean,
    val supportsStreaming: Boolean,
    val badge: String
) {
    GOOGLE_GEMINI(
        displayName = "Google Gemini (Firebase AI Logic)",
        defaultBaseUrl = "firebase://ai-logic/gemini",
        requiresApiKey = false,
        supportsStreaming = true,
        badge = "NATIVE"
    ),
    GOOGLE_GEMINI_API(
        displayName = "Google Gemini (API Key)",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        requiresApiKey = true,
        supportsStreaming = true,
        badge = "GEMINI"
    ),
    ANTHROPIC_CLAUDE(
        displayName = "Anthropic Claude",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        requiresApiKey = true,
        supportsStreaming = true,
        badge = "CLAUDE"
    ),
    OPENAI(
        displayName = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1",
        requiresApiKey = true,
        supportsStreaming = true,
        badge = "OPENAI"
    ),
    DEEPSEEK(
        displayName = "DeepSeek",
        defaultBaseUrl = "https://api.deepseek.com/v1",
        requiresApiKey = true,
        supportsStreaming = true,
        badge = "DEEPSEEK"
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        requiresApiKey = true,
        supportsStreaming = true,
        badge = "ROUTER"
    ),
    OLLAMA(
        displayName = "Ollama (Local / LAN Endpoint)",
        defaultBaseUrl = "http://127.0.0.1:11434/api",
        requiresApiKey = false,
        supportsStreaming = true,
        badge = "OLLAMA"
    ),
    OPENAI_COMPATIBLE(
        displayName = "OpenAI-Compatible Endpoint",
        defaultBaseUrl = "https://api.together.xyz/v1",
        requiresApiKey = true,
        supportsStreaming = true,
        badge = "CUSTOM"
    )
}

data class AiModelSpec(
    val id: String,
    val displayName: String,
    val provider: ProviderType,
    val contextWindowTokens: Int,
    val supportsTools: Boolean = true,
    val supportsVision: Boolean = true,
    val inputCostPerMillion: Double = 0.15,
    val outputCostPerMillion: Double = 0.60,
    val description: String = ""
)

object ModelCatalog {
    val models: List<AiModelSpec> = listOf(
        // Google Gemini with the user's own AI Studio API key, via Google's
        // OpenAI-compatible endpoint. This is the Gemini path that works on
        // sideloaded / self-built installs (no Firebase or App Check involved).
        AiModelSpec(
            id = "gemini-2.5-flash",
            displayName = "Gemini 2.5 Flash",
            provider = ProviderType.GOOGLE_GEMINI_API,
            contextWindowTokens = 1_048_576,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 0.30,
            outputCostPerMillion = 2.50,
            description = "Fast, capable agent model for coding, planning & tools (own API key)"
        ),
        AiModelSpec(
            id = "gemini-2.5-flash-lite",
            displayName = "Gemini 2.5 Flash-Lite",
            provider = ProviderType.GOOGLE_GEMINI_API,
            contextWindowTokens = 1_048_576,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 0.10,
            outputCostPerMillion = 0.40,
            description = "Ultra-fast sub-agent model for quick research & context compaction (own API key)"
        ),
        AiModelSpec(
            id = "gemini-2.0-flash",
            displayName = "Gemini 2.0 Flash",
            provider = ProviderType.GOOGLE_GEMINI_API,
            contextWindowTokens = 1_048_576,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 0.10,
            outputCostPerMillion = 0.40,
            description = "Previous-generation Flash, widely available on free-tier keys (own API key)"
        ),
        // Google Gemini via Firebase AI Logic. Only usable on builds that ship a
        // real Firebase configuration; on self-built installs it fails fast with
        // guidance (see AiProviderGateway). Kept for properly configured builds.
        AiModelSpec(
            id = "gemini-2.5-pro",
            displayName = "Gemini 2.5 Pro (Firebase)",
            provider = ProviderType.GOOGLE_GEMINI,
            contextWindowTokens = 1_048_576,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 1.25,
            outputCostPerMillion = 10.00,
            description = "Deep reasoning via Firebase AI Logic — requires a Firebase-configured build"
        ),
        // Anthropic Claude models
        AiModelSpec(
            id = "claude-sonnet-4-5",
            displayName = "Claude Sonnet 4.5",
            provider = ProviderType.ANTHROPIC_CLAUDE,
            contextWindowTokens = 200_000,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 3.00,
            outputCostPerMillion = 15.00,
            description = "High-precision software engineering & code synthesis"
        ),
        AiModelSpec(
            id = "claude-haiku-4-5",
            displayName = "Claude Haiku 4.5",
            provider = ProviderType.ANTHROPIC_CLAUDE,
            contextWindowTokens = 200_000,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 1.00,
            outputCostPerMillion = 5.00,
            description = "Fast coding assistant & review sub-agent"
        ),
        // OpenAI models
        AiModelSpec(
            id = "gpt-4o",
            displayName = "GPT-4o",
            provider = ProviderType.OPENAI,
            contextWindowTokens = 128_000,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 2.50,
            outputCostPerMillion = 10.00,
            description = "Flagship OpenAI coding and tool execution model"
        ),
        AiModelSpec(
            id = "gpt-4o-mini",
            displayName = "GPT-4o mini",
            provider = ProviderType.OPENAI,
            contextWindowTokens = 128_000,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 0.15,
            outputCostPerMillion = 0.60,
            description = "Fast, low-cost OpenAI model for sub-agents and quick tasks"
        ),
        // DeepSeek models
        AiModelSpec(
            id = "deepseek-chat",
            displayName = "DeepSeek V3 Chat",
            provider = ProviderType.DEEPSEEK,
            contextWindowTokens = 64_000,
            supportsTools = true,
            supportsVision = false,
            inputCostPerMillion = 0.27,
            outputCostPerMillion = 1.10,
            description = "Efficient code generation & tool calling"
        ),
        AiModelSpec(
            id = "deepseek-reasoner",
            displayName = "DeepSeek R1 Reasoner",
            provider = ProviderType.DEEPSEEK,
            contextWindowTokens = 64_000,
            supportsTools = true,
            supportsVision = false,
            inputCostPerMillion = 0.55,
            outputCostPerMillion = 2.19,
            description = "Chain-of-thought reasoning specialist"
        ),
        // OpenRouter
        AiModelSpec(
            id = "anthropic/claude-3.7-sonnet",
            displayName = "OpenRouter: Claude 3.7 Sonnet",
            provider = ProviderType.OPENROUTER,
            contextWindowTokens = 200_000,
            supportsTools = true,
            supportsVision = true,
            inputCostPerMillion = 3.00,
            outputCostPerMillion = 15.00,
            description = "Unified OpenRouter gateway model"
        ),
        // Ollama
        AiModelSpec(
            id = "qwen2.5-coder:7b",
            displayName = "Ollama: Qwen 2.5 Coder",
            provider = ProviderType.OLLAMA,
            contextWindowTokens = 32_768,
            supportsTools = true,
            supportsVision = false,
            inputCostPerMillion = 0.0,
            outputCostPerMillion = 0.0,
            description = "Self-hosted Ollama LAN model"
        ),
        // Custom OpenAI Compatible
        AiModelSpec(
            id = "meta-llama/Llama-3.3-70B-Instruct-Turbo",
            displayName = "Compatible: Llama 3.3 70B",
            provider = ProviderType.OPENAI_COMPATIBLE,
            contextWindowTokens = 128_000,
            supportsTools = true,
            supportsVision = false,
            inputCostPerMillion = 0.60,
            outputCostPerMillion = 0.60,
            description = "Custom OpenAI-compatible v1/chat/completions endpoint"
        )
    )

    // ---------------------------------------------------------------------
    // Runtime-registered models: ids fetched live from a provider's /models
    // endpoint, or typed in manually in Settings. Aggregator / self-hosted
    // endpoints serve model ids that no static catalog can know, so these
    // specs are created on demand and bound to the provider they came from.
    // Chat, agent roles and Test Connection all resolve through findById,
    // so a registered id behaves exactly like a catalog model everywhere.
    // The persisted copy lives in UserPreferencesStore (providerCustomModels);
    // the ViewModel re-registers the persisted ids on every settings emission.
    // ---------------------------------------------------------------------
    private val dynamicModels = CopyOnWriteArrayList<AiModelSpec>()

    /**
     * Registers [modelId] as a selectable model of [provider] and returns its
     * spec. Idempotent: a catalog model with the same provider+id wins and is
     * returned unchanged; re-registering an existing dynamic model is a no-op.
     */
    fun registerCustomModel(provider: ProviderType, modelId: String): AiModelSpec {
        val id = modelId.trim()
        require(id.isNotBlank()) { "Model id must not be blank." }
        models.firstOrNull { it.provider == provider && it.id == id }?.let { return it }
        dynamicModels.firstOrNull { it.provider == provider && it.id == id }?.let { return it }
        val spec = AiModelSpec(
            id = id,
            displayName = id,
            provider = provider,
            contextWindowTokens = 128_000,
            supportsTools = true,
            supportsVision = false,
            inputCostPerMillion = 0.0,
            outputCostPerMillion = 0.0,
            description = "Custom model — fetched from the endpoint or entered manually (cost not estimated)"
        )
        dynamicModels.add(spec)
        return spec
    }

    /** Dynamic (fetched / manually entered) specs registered for [provider]. */
    fun customModelsFor(provider: ProviderType): List<AiModelSpec> =
        dynamicModels.filter { it.provider == provider }

    /** Curated catalog plus every runtime-registered custom model. */
    fun allModels(): List<AiModelSpec> = models + dynamicModels

    /** Exact resolution without the unknown-id fallback: catalog first, then dynamic. */
    fun lookup(id: String): AiModelSpec? =
        models.firstOrNull { it.id == id }
            ?: dynamicModels.firstOrNull { it.id == id }

    /** The provider [id] actually belongs to, or null when the id is unknown. */
    fun providerOf(id: String): ProviderType? = lookup(id)?.provider

    fun findById(id: String): AiModelSpec =
        // Unknown or legacy ids (e.g. model names stored by older builds)
        // resolve to the working key-based default, never to a Firebase model.
        lookup(id)
            ?: models.first { it.id == "deepseek-chat" }
}

enum class AgentRole(
    val title: String,
    val badge: String,
    val description: String,
    val defaultModelId: String
) {
    MAIN_AGENT(
        title = "Main Coordinator Agent",
        badge = "MAIN",
        description = "Orchestrates user requests, synthesizes results, and manages tool permissions.",
        defaultModelId = "deepseek-chat"
    ),
    PLANNER_AGENT(
        title = "Planner Agent",
        badge = "PLAN",
        description = "Decomposes complex goals into structured step-by-step execution plans.",
        defaultModelId = "deepseek-chat"
    ),
    RESEARCH_AGENT(
        title = "Research Agent",
        badge = "RSRCH",
        description = "Searches files, code references, documentation, and web sources.",
        defaultModelId = "deepseek-chat"
    ),
    CODING_AGENT(
        title = "Coding Agent",
        badge = "CODE",
        description = "Authors, refactors, and patches project source files with diff previews.",
        defaultModelId = "deepseek-chat"
    ),
    REVIEW_AGENT(
        title = "Review Agent",
        badge = "REVW",
        description = "Audits code diffs for bugs, security risks, and style compliance.",
        defaultModelId = "deepseek-chat"
    ),
    TESTING_AGENT(
        title = "Testing Agent",
        badge = "TEST",
        description = "Runs syntax diagnostics, static verification, and task checks.",
        defaultModelId = "deepseek-chat"
    )
}

enum class ToolCategory(val label: String) {
    FILE("File System"),
    CODE("Code Intelligence"),
    PROJECT("Project & Build"),
    GIT("Git & VCS"),
    WEB("Web & Docs"),
    ANDROID("Android Native"),
    MCP("MCP Protocol")
}

enum class PermissionPolicy(val label: String) {
    AUTO_ALLOW("Auto-Allow"),
    ASK_APPROVAL("Ask Approval"),
    DENY("Always Deny")
}

data class ToolSchema(
    val name: String,
    val category: ToolCategory,
    val description: String,
    val parametersDescription: String,
    val defaultPolicy: PermissionPolicy,
    val isDestructive: Boolean = false
)

data class ToolExecutionRecord(
    val id: String,
    val toolName: String,
    val category: ToolCategory,
    val agentRole: AgentRole,
    val argumentsJson: String,
    val status: String, // RUNNING, COMPLETED, FAILED, DENIED
    val output: String,
    val durationMs: Long,
    val fileDiff: FileDiffPreview? = null
)

data class FileDiffPreview(
    val relativePath: String,
    val oldContent: String,
    val newContent: String,
    val unifiedDiff: String,
    val additions: Int,
    val deletions: Int,
    val applied: Boolean = true
)

data class PendingPermissionRequest(
    val id: String,
    val toolName: String,
    val category: ToolCategory,
    val agentRole: AgentRole,
    val argumentsJson: String,
    val reason: String,
    val diffPreview: FileDiffPreview? = null
)

data class AgentTaskStatus(
    val role: AgentRole,
    val assignedModelId: String,
    val state: String, // IDLE, QUEUED, RUNNING, COMPLETED, ERROR, SKIPPED, FAILED
    val currentStep: String,
    val lockedFiles: List<String> = emptyList(),
    val lastSummary: String = ""
)
