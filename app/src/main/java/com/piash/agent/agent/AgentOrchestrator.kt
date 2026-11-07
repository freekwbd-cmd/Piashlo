package com.piash.agent.agent

import com.piash.agent.data.local.MemoryEntryEntity
import com.piash.agent.data.local.MessageEntity
import com.piash.agent.data.local.ProjectEntity
import com.piash.agent.data.local.SkillEntity
import com.piash.agent.domain.model.AgentRole
import com.piash.agent.domain.model.AgentTaskStatus
import com.piash.agent.domain.model.FileDiffPreview
import com.piash.agent.domain.model.ModelCatalog
import com.piash.agent.domain.model.PendingPermissionRequest
import com.piash.agent.domain.model.PermissionPolicy
import com.piash.agent.domain.model.ToolExecutionRecord
import com.piash.agent.execution.NativeWorkspaceEngine
import com.piash.agent.providers.AiProviderGateway
import com.piash.agent.security.SecureKeyVault
import com.piash.agent.tools.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AgentStepUpdate(
    val phaseLabel: String,
    val thinkingLog: String,
    val streamingText: String,
    val executedTools: List<ToolExecutionRecord>,
    val fileDiffs: List<FileDiffPreview>,
    val totalTokensUsed: Int,
    val estimatedCostUsd: Double
)

/**
 * Core Tool-Using AI Agent Engine & Multi-Agent Orchestrator.
 *
 * Implements the full Agent Loop:
 * User Request -> Context Collection -> Planning -> Tool Selection -> Permission Check ->
 * Tool Execution -> Result Observation -> Next Action -> Verification -> Final Response.
 */
class AgentOrchestrator(
    private val providerGateway: AiProviderGateway,
    private val toolRegistry: ToolRegistry,
    private val workspaceEngine: NativeWorkspaceEngine
) {
    // Active file lock table preventing concurrent multi-agent edits on the same file
    private val fileLocks = ConcurrentHashMap<String, AgentRole>()

    private val _agentStatuses = MutableStateFlow<Map<AgentRole, AgentTaskStatus>>(
        AgentRole.entries.associateWith { role ->
            AgentTaskStatus(
                role = role,
                assignedModelId = role.defaultModelId,
                state = "IDLE",
                currentStep = "Standby"
            )
        }
    )
    val agentStatuses: StateFlow<Map<AgentRole, AgentTaskStatus>> = _agentStatuses.asStateFlow()

    private val _pendingPermission = MutableStateFlow<PendingPermissionRequest?>(null)
    val pendingPermission: StateFlow<PendingPermissionRequest?> = _pendingPermission.asStateFlow()

    private var permissionDecisionDeferred: CompletableDeferred<Boolean>? = null

    fun resolvePermissionRequest(approved: Boolean) {
        permissionDecisionDeferred?.complete(approved)
        permissionDecisionDeferred = null
        _pendingPermission.value = null
    }

    fun acquireFileLock(relativePath: String, role: AgentRole): Boolean {
        val normalized = relativePath.trim().removePrefix("/")
        val currentOwner = fileLocks.putIfAbsent(normalized, role)
        return currentOwner == null || currentOwner == role
    }

    fun releaseAgentLocks(role: AgentRole) {
        val keysToRemove = fileLocks.entries.filter { it.value == role }.map { it.key }
        keysToRemove.forEach { fileLocks.remove(it) }
    }

    /**
     * Executes the complete iterative Agent Loop for a user prompt.
     */
    suspend fun executeAgentLoop(
        userPrompt: String,
        project: ProjectEntity,
        conversationHistory: List<MessageEntity>,
        activeSkills: List<SkillEntity>,
        memories: List<MemoryEntryEntity>,
        selectedModelId: String,
        roleModels: Map<AgentRole, String>,
        toolPolicies: Map<String, PermissionPolicy>,
        maxIterations: Int,
        timeoutSeconds: Int,
        onUpdate: suspend (AgentStepUpdate) -> Unit
    ): AgentStepUpdate {
        val projectRoot = File(project.rootPath).apply { mkdirs() }
        val executedTools = mutableListOf<ToolExecutionRecord>()
        val fileDiffs = mutableListOf<FileDiffPreview>()
        val thinkingBuilder = StringBuilder()
        var cumulativeTokens = 0
        var cumulativeCost = 0.0
        val modelSpec = ModelCatalog.findById(selectedModelId)
        val timeoutMs = (timeoutSeconds * 1000L).coerceIn(30_000L, 60_000L)

        try {
            updateRoleStatus(AgentRole.MAIN_AGENT, selectedModelId, "RUNNING", "Collecting workspace context…")
            thinkingBuilder.appendLine("1. [Context Collection] Project '${project.name}' on branch '${project.gitBranch}'")

            // Gather workspace file tree summary
            val workspaceFiles = projectRoot.walkTopDown()
                .onEnter { it.name != ".piash_git" && it.name != ".git" }
                .filter { it.isFile }
                .map { "${it.relativeTo(projectRoot).path} (${it.length()} B)" }
                .toList()

            thinkingBuilder.appendLine("   • Indexed ${workspaceFiles.size} workspace files & ${activeSkills.size} active skills.")
            onUpdate(
                AgentStepUpdate(
                    phaseLabel = "Collecting Context & Planning…",
                    thinkingLog = thinkingBuilder.toString(),
                    streamingText = "",
                    executedTools = executedTools.toList(),
                    fileDiffs = fileDiffs.toList(),
                    totalTokensUsed = cumulativeTokens,
                    estimatedCostUsd = cumulativeCost
                )
            )

            // Build system prompt with tool schemas, active skills, and 3-level memory
            val systemPrompt = buildSystemPrompt(
                project = project,
                workspaceFiles = workspaceFiles,
                activeSkills = activeSkills,
                memories = memories,
                conversationHistory = conversationHistory
            )

            var iteration = 0
            var workingContext = userPrompt
            var finalResponseText = ""

            while (iteration < maxIterations.coerceIn(1, 10)) {
                iteration++
                updateRoleStatus(
                    AgentRole.MAIN_AGENT,
                    selectedModelId,
                    "RUNNING",
                    "Iteration $iteration/$maxIterations — Reasoning & Tool Selection"
                )

                val streamedBuilder = StringBuilder()
                providerGateway.streamCompletion(
                    modelSpec = modelSpec,
                    systemPrompt = systemPrompt,
                    userPrompt = workingContext,
                    timeoutMs = timeoutMs
                ).collect { partial ->
                    streamedBuilder.clear()
                    streamedBuilder.append(partial)
                    onUpdate(
                        AgentStepUpdate(
                            phaseLabel = "Streaming Response (Step $iteration)…",
                            thinkingLog = thinkingBuilder.toString(),
                            streamingText = stripRawToolBlocksForDisplay(partial),
                            executedTools = executedTools.toList(),
                            fileDiffs = fileDiffs.toList(),
                            totalTokensUsed = cumulativeTokens,
                            estimatedCostUsd = cumulativeCost
                        )
                    )
                }

                val modelOutput = streamedBuilder.toString()
                val inTokens = AiProviderGateway.estimateTokens(systemPrompt + workingContext)
                val outTokens = AiProviderGateway.estimateTokens(modelOutput)
                cumulativeTokens += (inTokens + outTokens)
                cumulativeCost += AiProviderGateway.estimateCostUsd(modelSpec, inTokens, outTokens)

                val parsedCalls = extractToolCalls(modelOutput)
                if (parsedCalls.isEmpty()) {
                    finalResponseText = modelOutput.trim()
                    thinkingBuilder.appendLine("2. [Verification] Completed in $iteration iteration(s) ($cumulativeTokens tokens).")
                    break
                }

                // Execute requested tools sequentially with permission checks & file lock checks
                val toolResultsSummary = StringBuilder()
                for ((toolName, argsJson) in parsedCalls) {
                    thinkingBuilder.appendLine("• [Tool Selection] $toolName($argsJson)")
                    val record = checkPermissionAndExecuteTool(
                        toolName = toolName,
                        argsJson = argsJson,
                        project = project,
                        projectRoot = projectRoot,
                        agentRole = AgentRole.MAIN_AGENT,
                        toolPolicies = toolPolicies,
                        onWaitingPermission = {
                            onUpdate(
                                AgentStepUpdate(
                                    phaseLabel = "Awaiting User Permission for '$toolName'…",
                                    thinkingLog = thinkingBuilder.toString(),
                                    streamingText = stripRawToolBlocksForDisplay(modelOutput),
                                    executedTools = executedTools.toList(),
                                    fileDiffs = fileDiffs.toList(),
                                    totalTokensUsed = cumulativeTokens,
                                    estimatedCostUsd = cumulativeCost
                                )
                            )
                        }
                    )
                    executedTools.add(record)
                    record.fileDiff?.let { fileDiffs.add(it) }
                    thinkingBuilder.appendLine("  -> [${record.status}] ${record.toolName} (${record.durationMs}ms)")

                    toolResultsSummary.appendLine("Tool `${record.toolName}` status=${record.status}:")
                    toolResultsSummary.appendLine(record.output.take(2500))
                    toolResultsSummary.appendLine()

                    onUpdate(
                        AgentStepUpdate(
                            phaseLabel = "Executed ${record.toolName} (${record.durationMs}ms)",
                            thinkingLog = thinkingBuilder.toString(),
                            streamingText = stripRawToolBlocksForDisplay(modelOutput),
                            executedTools = executedTools.toList(),
                            fileDiffs = fileDiffs.toList(),
                            totalTokensUsed = cumulativeTokens,
                            estimatedCostUsd = cumulativeCost
                        )
                    )
                }

                // Prepare next loop iteration context with observed tool outputs
                workingContext = buildString {
                    appendLine("Original User Request: $userPrompt")
                    appendLine()
                    appendLine("Previous Assistant Output:")
                    appendLine(modelOutput)
                    appendLine()
                    appendLine("Observed Tool Execution Results:")
                    appendLine(toolResultsSummary.toString())
                    appendLine("Now verify the tool results and provide the final helpful response (or invoke another <tool_call> only if further actions are required).")
                }
                finalResponseText = stripRawToolBlocksForDisplay(modelOutput)
            }

            updateRoleStatus(
                AgentRole.MAIN_AGENT,
                selectedModelId,
                "COMPLETED",
                "Completed (${executedTools.size} tools, $cumulativeTokens tokens)"
            )

            return AgentStepUpdate(
                phaseLabel = "Ready",
                thinkingLog = thinkingBuilder.toString().trim(),
                streamingText = finalResponseText.ifBlank { "Task completed. Check the executed tool cards above for details." },
                executedTools = executedTools.toList(),
                fileDiffs = fileDiffs.toList(),
                totalTokensUsed = cumulativeTokens,
                estimatedCostUsd = cumulativeCost
            )
        } catch (e: CancellationException) {
            updateRoleStatus(AgentRole.MAIN_AGENT, selectedModelId, "IDLE", "Cancelled by user")
            throw e
        } catch (e: Exception) {
            updateRoleStatus(AgentRole.MAIN_AGENT, selectedModelId, "ERROR", e.localizedMessage ?: "Failed")
            throw e
        } finally {
            releaseAgentLocks(AgentRole.MAIN_AGENT)
        }
    }

    /**
     * Multi-Agent Orchestration Pipeline — REAL per-role execution.
     *
     * Pipeline order: Planner -> Research -> Coding -> Review -> Testing.
     * Every role makes its OWN gateway call with that role's configured model
     * (Settings per-role model selection) and a role-specific system prompt;
     * each role's output feeds the next role's context, bounded by truncation.
     * Research may use READ-ONLY tools in a small bounded loop; Coding uses
     * the full tool engine with the existing permission gates and file locks.
     *
     * Guardrails: [maxIterations] is the TOTAL model-call budget across all
     * roles (Coding stops early to reserve calls for Review/Testing once it
     * has made changes). Cancellation halts the pipeline between roles. A role
     * whose provider is not configured is marked SKIPPED with a reason —
     * except Coding, which is mandatory: if it is not configured the pipeline
     * stops with a clear message and preserves the earlier roles' output.
     * Single-agent mode ([executeAgentLoop]) is unaffected.
     */
    suspend fun runMultiAgentOrchestration(
        goal: String,
        project: ProjectEntity,
        activeSkills: List<SkillEntity>,
        roleModels: Map<AgentRole, String>,
        toolPolicies: Map<String, PermissionPolicy>,
        maxIterations: Int,
        timeoutSeconds: Int,
        onUpdate: suspend (AgentStepUpdate) -> Unit
    ): AgentStepUpdate {
        val projectRoot = File(project.rootPath).apply { mkdirs() }
        val executedTools = mutableListOf<ToolExecutionRecord>()
        val fileDiffs = mutableListOf<FileDiffPreview>()
        val thinking = StringBuilder()
        val report = StringBuilder()
        var totalTokens = 0
        var totalCost = 0.0
        val timeoutMs = (timeoutSeconds * 1000L).coerceIn(30_000L, 60_000L)

        val callBudget = maxIterations.coerceIn(1, 15)
        var callsUsed = 0

        val pipelineRoles = listOf(
            AgentRole.PLANNER_AGENT,
            AgentRole.RESEARCH_AGENT,
            AgentRole.CODING_AGENT,
            AgentRole.REVIEW_AGENT,
            AgentRole.TESTING_AGENT
        )
        fun modelOf(role: AgentRole): String = roleModels[role] ?: role.defaultModelId
        fun notConfiguredReason(role: AgentRole): String {
            val spec = ModelCatalog.findById(modelOf(role))
            return "'${spec.displayName}' (${spec.provider}) is not configured — add its API key in Settings > AI Providers."
        }
        fun deltaSummary(role: AgentRole, tokensBefore: Int, costBefore: Double): String =
            "${modelOf(role)} • ${totalTokens - tokensBefore} tokens • " +
                String.format(Locale.US, "$%.4f", totalCost - costBefore)

        suspend fun push(phase: String, streaming: String) {
            onUpdate(
                AgentStepUpdate(
                    phaseLabel = phase,
                    thinkingLog = thinking.toString().trim(),
                    streamingText = streaming,
                    executedTools = executedTools.toList(),
                    fileDiffs = fileDiffs.toList(),
                    totalTokensUsed = totalTokens,
                    estimatedCostUsd = totalCost
                )
            )
        }

        // One gateway call for a role; returns null when the shared budget is exhausted.
        suspend fun roleCall(
            role: AgentRole,
            systemPrompt: String,
            userPrompt: String,
            phase: String
        ): String? {
            if (callsUsed >= callBudget) return null
            callsUsed++
            val spec = ModelCatalog.findById(modelOf(role))
            val acc = StringBuilder()
            providerGateway.streamCompletion(
                modelSpec = spec,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                timeoutMs = timeoutMs
            ).collect { partial ->
                acc.clear()
                acc.append(partial)
                push(phase, stripRawToolBlocksForDisplay(partial))
            }
            val text = acc.toString()
            val inTok = AiProviderGateway.estimateTokens(systemPrompt + userPrompt)
            val outTok = AiProviderGateway.estimateTokens(text)
            totalTokens += inTok + outTok
            totalCost += AiProviderGateway.estimateCostUsd(spec, inTok, outTok)
            return text
        }

        try {
            updateRoleStatus(
                AgentRole.MAIN_AGENT, modelOf(AgentRole.MAIN_AGENT), "RUNNING",
                "Coordinating multi-agent pipeline (model-call budget: $callBudget)"
            )
            pipelineRoles.forEach { role ->
                updateRoleStatus(role, modelOf(role), "QUEUED", "Waiting in pipeline")
            }
            thinking.appendLine("• [Pipeline] Planner -> Research -> Coding -> Review -> Testing. Model-call budget: $callBudget.")

            // ================= 1. PLANNER =================
            val plannerRole = AgentRole.PLANNER_AGENT
            var planText = goal
            currentCoroutineContext().ensureActive()
            if (!providerGateway.isModelConfigured(modelOf(plannerRole))) {
                val reason = notConfiguredReason(plannerRole)
                updateRoleStatus(plannerRole, modelOf(plannerRole), "SKIPPED", reason, summary = reason)
                thinking.appendLine("• [Planner Agent] SKIPPED — $reason The goal itself is used as the plan.")
                report.appendLine("### Planner Agent — SKIPPED")
                report.appendLine(reason)
                report.appendLine()
            } else {
                val t0 = totalTokens; val c0 = totalCost
                updateRoleStatus(plannerRole, modelOf(plannerRole), "RUNNING", "Creating the step plan")
                val res = roleCall(
                    plannerRole,
                    systemPrompt = "You are the Planner Agent inside PiashAgent. Produce a concrete, ordered, step-by-step implementation plan for the Coding Agent. You do NOT write code and you do NOT call tools. Keep the plan under 12 steps.",
                    userPrompt = buildString {
                        appendLine("Project: ${project.name}")
                        appendLine("Project instructions: ${project.instructions}")
                        appendLine("User goal: $goal")
                        appendLine()
                        appendLine("Return only the numbered plan.")
                    },
                    phase = "Planner Agent creating execution plan…"
                )
                if (res == null) {
                    updateRoleStatus(plannerRole, modelOf(plannerRole), "SKIPPED", "Model-call budget exhausted before planning", summary = "Call budget exhausted")
                    thinking.appendLine("• [Planner Agent] SKIPPED — call budget exhausted.")
                } else {
                    planText = res.ifBlank { goal }
                    updateRoleStatus(plannerRole, modelOf(plannerRole), "COMPLETED", "Execution plan finalized", summary = deltaSummary(plannerRole, t0, c0))
                    thinking.appendLine("• [Planner Agent] Plan ready (${totalTokens - t0} tokens).")
                    report.appendLine("### Planner Agent — Execution Plan")
                    report.appendLine(stripRawToolBlocksForDisplay(planText).take(3000))
                    report.appendLine()
                }
            }
            push("Research Agent gathering context…", report.toString())

            // ================= 2. RESEARCH =================
            val researchRole = AgentRole.RESEARCH_AGENT
            var researchFindings = ""
            currentCoroutineContext().ensureActive()
            if (!providerGateway.isModelConfigured(modelOf(researchRole))) {
                val reason = notConfiguredReason(researchRole)
                updateRoleStatus(researchRole, modelOf(researchRole), "SKIPPED", reason, summary = reason)
                thinking.appendLine("• [Research Agent] SKIPPED — $reason")
                report.appendLine("### Research Agent — SKIPPED")
                report.appendLine(reason)
                report.appendLine()
            } else {
                val t0 = totalTokens; val c0 = totalCost
                updateRoleStatus(researchRole, modelOf(researchRole), "RUNNING", "Gathering workspace & web context (read-only tools)")
                val inspectRecord = toolRegistry.executeTool(
                    toolName = "project_inspect",
                    argumentsJson = "{}",
                    projectId = project.id,
                    projectRoot = projectRoot,
                    agentRole = researchRole
                )
                executedTools.add(inspectRecord)
                var working = buildString {
                    appendLine("User goal: $goal")
                    appendLine()
                    appendLine("Execution plan:")
                    appendLine(planText.take(3000))
                    appendLine()
                    appendLine("Workspace Inspection:")
                    appendLine(inspectRecord.output.take(2500))
                    appendLine()
                    appendLine("Gather any additional context you need with READ-ONLY tools only (read_file, list_directory, search_files, search_code, find_references, code_analysis, syntax_diagnostics, project_inspect, dependency_inspect, git_status, git_diff, git_log, web_search, fetch_webpage, docs_lookup, saf_workspace_info). Then finish with a concise findings brief for the Coding Agent: relevant files, key facts, risks, and source URLs.")
                }
                var brief: String? = null
                var rounds = 0
                while (rounds < 2) {
                    currentCoroutineContext().ensureActive()
                    val res = roleCall(
                        researchRole,
                        systemPrompt = buildSystemPrompt(project, workspaceFilesLite(projectRoot), activeSkills, emptyList(), emptyList()),
                        userPrompt = working,
                        phase = "Research Agent gathering context…"
                    ) ?: break
                    rounds++
                    val calls = extractToolCalls(res)
                    val allowed = calls.filter { it.first.lowercase() in RESEARCH_READ_ONLY_TOOLS }
                    val rejected = calls.map { it.first }.filter { it.lowercase() !in RESEARCH_READ_ONLY_TOOLS }
                    if (rejected.isNotEmpty()) {
                        thinking.appendLine("• [Research Agent] Ignored non-read-only tool request(s): ${rejected.joinToString(", ")}")
                    }
                    if (allowed.isEmpty()) {
                        brief = res
                        break
                    }
                    val results = StringBuilder()
                    for ((toolName, argsJson) in allowed.take(4)) {
                        val rec = checkPermissionAndExecuteTool(
                            toolName = toolName,
                            argsJson = argsJson,
                            project = project,
                            projectRoot = projectRoot,
                            agentRole = researchRole,
                            toolPolicies = toolPolicies,
                            onWaitingPermission = { push("Research Agent awaiting permission for '$toolName'…", report.toString()) }
                        )
                        executedTools.add(rec)
                        thinking.appendLine("• [Research -> $toolName] ${rec.status} (${rec.durationMs}ms)")
                        results.appendLine("Tool `${rec.toolName}` status=${rec.status}:")
                        results.appendLine(rec.output.take(1200))
                        results.appendLine()
                    }
                    working = buildString {
                        appendLine("User goal: $goal")
                        appendLine()
                        appendLine("Research tool results:")
                        appendLine(results.toString().take(5000))
                        appendLine("Now write the final findings brief for the Coding Agent (no more tool calls).")
                    }
                }
                researchFindings = stripRawToolBlocksForDisplay(
                    brief ?: "Research rounds completed; see the executed tool cards for the gathered context."
                )
                updateRoleStatus(researchRole, modelOf(researchRole), "COMPLETED", "Findings brief ready", summary = deltaSummary(researchRole, t0, c0))
                thinking.appendLine("• [Research Agent] Brief ready (${totalTokens - t0} tokens).")
                report.appendLine("### Research Agent — Findings")
                report.appendLine(researchFindings.take(3000))
                report.appendLine()
            }
            push("Coding Agent implementing changes…", report.toString())

            // ================= 3. CODING (mandatory) =================
            val codingRole = AgentRole.CODING_AGENT
            currentCoroutineContext().ensureActive()
            if (!providerGateway.isModelConfigured(modelOf(codingRole))) {
                val reason = "Coding Agent cannot run: ${notConfiguredReason(codingRole)} " +
                    "The pipeline stops here — the plan/research output above is preserved, but no code was changed."
                updateRoleStatus(codingRole, modelOf(codingRole), "ERROR", reason, summary = reason)
                updateRoleStatus(AgentRole.REVIEW_AGENT, modelOf(AgentRole.REVIEW_AGENT), "SKIPPED", "Pipeline stopped: Coding Agent not configured")
                updateRoleStatus(AgentRole.TESTING_AGENT, modelOf(AgentRole.TESTING_AGENT), "SKIPPED", "Pipeline stopped: Coding Agent not configured")
                updateRoleStatus(AgentRole.MAIN_AGENT, modelOf(AgentRole.MAIN_AGENT), "ERROR", "Stopped: Coding Agent not configured")
                thinking.appendLine("• [Coding Agent] STOPPED — $reason")
                report.appendLine("### Coding Agent — STOPPED")
                report.appendLine(reason)
                val stopped = AgentStepUpdate(
                    phaseLabel = "Pipeline stopped — Coding Agent not configured",
                    thinkingLog = thinking.toString().trim(),
                    streamingText = report.toString().trim(),
                    executedTools = executedTools.toList(),
                    fileDiffs = fileDiffs.toList(),
                    totalTokensUsed = totalTokens,
                    estimatedCostUsd = totalCost
                )
                onUpdate(stopped)
                return stopped
            }

            updateRoleStatus(codingRole, modelOf(codingRole), "RUNNING", "Implementing the plan")
            val codingT0 = totalTokens; val codingC0 = totalCost
            val codingSystem = buildSystemPrompt(project, workspaceFilesLite(projectRoot), activeSkills, emptyList(), emptyList())
            var codingWorking = buildString {
                appendLine("User goal: $goal")
                appendLine()
                appendLine("Execution plan from the Planner Agent:")
                appendLine(planText.take(3000))
                if (researchFindings.isNotBlank()) {
                    appendLine()
                    appendLine("Research findings:")
                    appendLine(researchFindings.take(3000))
                }
                appendLine()
                appendLine("Implement the plan now using <tool_call> blocks. When everything is done, reply with a plain summary and NO tool calls.")
            }
            var codingIterations = 0
            var changesMade = 0
            var codingSummary = ""
            while (true) {
                currentCoroutineContext().ensureActive()
                if (callsUsed >= callBudget) {
                    thinking.appendLine("• [Coding Agent] Stopping — model-call budget exhausted.")
                    break
                }
                if (codingIterations > 0 && changesMade > 0 && (callBudget - callsUsed - 1) <= 2) {
                    thinking.appendLine("• [Coding Agent] Stopping — reserving the remaining call budget for Review & Testing.")
                    break
                }
                val res = roleCall(codingRole, codingSystem, codingWorking, "Coding Agent implementing changes…") ?: break
                codingIterations++
                val calls = extractToolCalls(res)
                if (calls.isEmpty()) {
                    codingSummary = stripRawToolBlocksForDisplay(res)
                    break
                }
                val results = StringBuilder()
                for ((toolName, argsJson) in calls) {
                    val path = runCatching { JSONObject(argsJson).optString("path") }.getOrDefault("")
                    if (path.isNotBlank() && !acquireFileLock(path, codingRole)) {
                        thinking.appendLine("• [Conflict Guard] Skipped concurrent edit on locked file '$path'")
                        results.appendLine("Tool `$toolName`: SKIPPED — file '$path' is locked by another agent.")
                        continue
                    }
                    val rec = checkPermissionAndExecuteTool(
                        toolName = toolName,
                        argsJson = argsJson,
                        project = project,
                        projectRoot = projectRoot,
                        agentRole = codingRole,
                        toolPolicies = toolPolicies,
                        onWaitingPermission = { push("Coding Agent awaiting permission for '$toolName'…", report.toString()) }
                    )
                    executedTools.add(rec)
                    rec.fileDiff?.let { fileDiffs.add(it) }
                    if (rec.status == "COMPLETED") changesMade++
                    thinking.appendLine("• [Coding -> $toolName] ${rec.status} (${rec.durationMs}ms)")
                    results.appendLine("Tool `${rec.toolName}` status=${rec.status}:")
                    results.appendLine(rec.output.take(1500))
                    results.appendLine()
                    push("Coding Agent executed $toolName…", report.toString())
                }
                codingWorking = buildString {
                    appendLine("User goal: $goal")
                    appendLine()
                    appendLine("Tool results from your last actions:")
                    appendLine(results.toString().take(5000))
                    appendLine("Continue implementing the plan with more <tool_call> blocks, or finish with a plain summary and NO tool calls.")
                }
            }
            releaseAgentLocks(codingRole)
            updateRoleStatus(
                codingRole, modelOf(codingRole), "COMPLETED",
                "Finished: $changesMade tool action(s) applied in $codingIterations model round(s)",
                summary = deltaSummary(codingRole, codingT0, codingC0)
            )
            thinking.appendLine("• [Coding Agent] Done — $changesMade change(s), ${totalTokens - codingT0} tokens.")
            report.appendLine("### Coding Agent — Summary")
            report.appendLine(codingSummary.ifBlank { "Applied $changesMade tool action(s). See the executed tool cards and diffs for details." })
            report.appendLine()
            push("Review Agent auditing changes…", report.toString())

            // Shared change description for Review & Testing.
            val changeSummary = buildString {
                appendLine("Goal: $goal")
                appendLine("Plan: ${planText.take(1200)}")
                appendLine("Coding summary: ${codingSummary.ifBlank { "$changesMade tool action(s) applied" }}")
                if (fileDiffs.isNotEmpty()) {
                    appendLine()
                    appendLine("File changes (unified diffs):")
                    var remainingChars = 6000
                    for (d in fileDiffs) {
                        if (remainingChars <= 0) break
                        val slice = d.unifiedDiff.take(remainingChars)
                        appendLine("--- ${d.relativePath} (+${d.additions}/-${d.deletions}) ---")
                        appendLine(slice)
                        remainingChars -= slice.length
                    }
                } else {
                    appendLine("No file diffs were produced.")
                }
            }

            // ================= 4. REVIEW =================
            val reviewRole = AgentRole.REVIEW_AGENT
            currentCoroutineContext().ensureActive()
            if (!providerGateway.isModelConfigured(modelOf(reviewRole))) {
                val reason = notConfiguredReason(reviewRole)
                updateRoleStatus(reviewRole, modelOf(reviewRole), "SKIPPED", reason, summary = reason)
                thinking.appendLine("• [Review Agent] SKIPPED — $reason")
                report.appendLine("### Review Agent — SKIPPED")
                report.appendLine(reason)
                report.appendLine()
            } else {
                val t0 = totalTokens; val c0 = totalCost
                updateRoleStatus(reviewRole, modelOf(reviewRole), "RUNNING", "Reviewing changes & diffs")
                val res = roleCall(
                    reviewRole,
                    systemPrompt = "You are the Review Agent inside PiashAgent — a strict code reviewer. Audit the changes for correctness bugs, security issues (hardcoded secrets, path traversal, unsafe input handling), and style problems. List findings by severity (Critical / Warning / Nit). If the changes are sound, say so explicitly. You do NOT modify files.",
                    userPrompt = changeSummary,
                    phase = "Review Agent auditing changes…"
                )
                if (res == null) {
                    updateRoleStatus(reviewRole, modelOf(reviewRole), "SKIPPED", "Model-call budget exhausted before review", summary = "Call budget exhausted")
                    thinking.appendLine("• [Review Agent] SKIPPED — call budget exhausted.")
                    report.appendLine("### Review Agent — SKIPPED (call budget exhausted)")
                    report.appendLine()
                } else {
                    updateRoleStatus(reviewRole, modelOf(reviewRole), "COMPLETED", "Review finished", summary = deltaSummary(reviewRole, t0, c0))
                    thinking.appendLine("• [Review Agent] Review finished (${totalTokens - t0} tokens).")
                    report.appendLine("### Review Agent — Critique")
                    report.appendLine(stripRawToolBlocksForDisplay(res).take(3500))
                    report.appendLine()
                }
            }
            push("Testing Agent running verification…", report.toString())

            // ================= 5. TESTING =================
            val testingRole = AgentRole.TESTING_AGENT
            currentCoroutineContext().ensureActive()
            val testingT0 = totalTokens; val testingC0 = totalCost
            updateRoleStatus(testingRole, modelOf(testingRole), "RUNNING", "Running local verification checks")
            val diagRecord = toolRegistry.executeTool(
                toolName = "syntax_diagnostics",
                argumentsJson = "{}",
                projectId = project.id,
                projectRoot = projectRoot,
                agentRole = testingRole
            )
            executedTools.add(diagRecord)
            thinking.appendLine("• [Testing Agent] Local checks: ${diagRecord.output.lines().firstOrNull().orEmpty()}")
            if (!providerGateway.isModelConfigured(modelOf(testingRole))) {
                val reason = notConfiguredReason(testingRole)
                updateRoleStatus(testingRole, modelOf(testingRole), "SKIPPED", "$reason Local check results are shown raw.", summary = reason)
                thinking.appendLine("• [Testing Agent] Interpretation SKIPPED — $reason")
                report.appendLine("### Testing Agent — Local Checks (interpretation SKIPPED)")
                report.appendLine(reason)
                report.appendLine("```")
                report.appendLine(diagRecord.output.take(2000))
                report.appendLine("```")
                report.appendLine()
            } else {
                val res = roleCall(
                    testingRole,
                    systemPrompt = "You are the Testing Agent inside PiashAgent. You are given the output of the project's local verification checks (syntax diagnostics) and a summary of what changed. Interpret the results and end with exactly one verdict line: 'VERDICT: PASS', 'VERDICT: PASS WITH WARNINGS', or 'VERDICT: FAIL', followed by a one-line justification. Base the verdict ONLY on the evidence provided.",
                    userPrompt = buildString {
                        appendLine("Local check output (syntax_diagnostics):")
                        appendLine(diagRecord.output.take(3000))
                        appendLine()
                        appendLine("Change summary:")
                        appendLine(changeSummary.take(2500))
                    },
                    phase = "Testing Agent interpreting verification results…"
                )
                if (res == null) {
                    updateRoleStatus(testingRole, modelOf(testingRole), "SKIPPED", "Model-call budget exhausted — raw local check results shown", summary = "Call budget exhausted")
                    thinking.appendLine("• [Testing Agent] Interpretation SKIPPED — call budget exhausted.")
                    report.appendLine("### Testing Agent — Local Checks (interpretation SKIPPED: call budget)")
                    report.appendLine("```")
                    report.appendLine(diagRecord.output.take(2000))
                    report.appendLine("```")
                    report.appendLine()
                } else {
                    updateRoleStatus(testingRole, modelOf(testingRole), "COMPLETED", "Verification interpreted", summary = deltaSummary(testingRole, testingT0, testingC0))
                    thinking.appendLine("• [Testing Agent] Verdict interpreted (${totalTokens - testingT0} tokens).")
                    report.appendLine("### Testing Agent — Verdict")
                    report.appendLine(stripRawToolBlocksForDisplay(res).take(3000))
                    report.appendLine()
                    report.appendLine("Local check output:")
                    report.appendLine("```")
                    report.appendLine(diagRecord.output.take(2000))
                    report.appendLine("```")
                    report.appendLine()
                }
            }

            updateRoleStatus(
                AgentRole.MAIN_AGENT, modelOf(AgentRole.MAIN_AGENT), "COMPLETED",
                "Pipeline complete ($callsUsed/$callBudget model calls, $totalTokens tokens)"
            )
            thinking.appendLine("• [Pipeline] Complete — $callsUsed model call(s), $totalTokens tokens, ${String.format(Locale.US, "$%.4f", totalCost)}.")
            val finished = AgentStepUpdate(
                phaseLabel = "Multi-Agent Workflow Complete",
                thinkingLog = thinking.toString().trim(),
                streamingText = report.toString().trim(),
                executedTools = executedTools.toList(),
                fileDiffs = fileDiffs.toList(),
                totalTokensUsed = totalTokens,
                estimatedCostUsd = totalCost
            )
            onUpdate(finished)
            return finished
        } catch (e: CancellationException) {
            pipelineRoles.forEach { role ->
                val state = _agentStatuses.value[role]?.state
                if (state == "RUNNING" || state == "QUEUED") {
                    updateRoleStatus(role, modelOf(role), "IDLE", "Cancelled by user")
                }
            }
            updateRoleStatus(AgentRole.MAIN_AGENT, modelOf(AgentRole.MAIN_AGENT), "IDLE", "Cancelled by user")
            throw e
        } catch (e: Exception) {
            updateRoleStatus(AgentRole.MAIN_AGENT, modelOf(AgentRole.MAIN_AGENT), "ERROR", e.localizedMessage ?: "Pipeline failed")
            throw e
        } finally {
            AgentRole.entries.forEach { releaseAgentLocks(it) }
        }
    }

    /** Bounded workspace file listing for pipeline role prompts (excludes VCS internals). */
    private fun workspaceFilesLite(projectRoot: File): List<String> =
        projectRoot.walkTopDown()
            .onEnter { it.name != ".piash_git" && it.name != ".git" }
            .filter { it.isFile }
            .map { "${it.relativeTo(projectRoot).path} (${it.length()} B)" }
            .take(200)
            .toList()

    private suspend fun checkPermissionAndExecuteTool(
        toolName: String,
        argsJson: String,
        project: ProjectEntity,
        projectRoot: File,
        agentRole: AgentRole,
        toolPolicies: Map<String, PermissionPolicy>,
        onWaitingPermission: suspend () -> Unit
    ): ToolExecutionRecord {
        val policy = toolRegistry.getEffectivePolicy(toolName, toolPolicies)
        val schema = toolRegistry.getSchema(toolName)

        if (policy == PermissionPolicy.DENY) {
            return ToolExecutionRecord(
                id = UUID.randomUUID().toString(),
                toolName = toolName,
                category = schema?.category ?: com.piash.agent.domain.model.ToolCategory.PROJECT,
                agentRole = agentRole,
                argumentsJson = argsJson,
                status = "DENIED",
                output = "Execution blocked by user Permission Policy (Always Deny).",
                durationMs = 1L
            )
        }

        if (policy == PermissionPolicy.ASK_APPROVAL) {
            val previewDiff = buildPreviewDiffIfApplicable(toolName, argsJson, projectRoot)
            val deferred = CompletableDeferred<Boolean>()
            permissionDecisionDeferred = deferred
            _pendingPermission.value = PendingPermissionRequest(
                id = UUID.randomUUID().toString(),
                toolName = toolName,
                category = schema?.category ?: com.piash.agent.domain.model.ToolCategory.PROJECT,
                agentRole = agentRole,
                argumentsJson = argsJson,
                reason = schema?.description ?: "Requires user approval before execution",
                diffPreview = previewDiff
            )
            onWaitingPermission()
            val approved = deferred.await()
            if (!approved) {
                return ToolExecutionRecord(
                    id = UUID.randomUUID().toString(),
                    toolName = toolName,
                    category = schema?.category ?: com.piash.agent.domain.model.ToolCategory.PROJECT,
                    agentRole = agentRole,
                    argumentsJson = argsJson,
                    status = "DENIED",
                    output = "User declined tool execution permission.",
                    durationMs = 1L
                )
            }
            return toolRegistry.executeTool(
                toolName = toolName,
                argumentsJson = argsJson,
                projectId = project.id,
                projectRoot = projectRoot,
                agentRole = agentRole,
                decisionLabel = "USER_APPROVED"
            )
        }

        return toolRegistry.executeTool(
            toolName = toolName,
            argumentsJson = argsJson,
            projectId = project.id,
            projectRoot = projectRoot,
            agentRole = agentRole,
            decisionLabel = "AUTO_ALLOWED"
        )
    }

    private fun buildPreviewDiffIfApplicable(
        toolName: String,
        argsJson: String,
        projectRoot: File
    ): FileDiffPreview? {
        return runCatching {
            val json = JSONObject(argsJson)
            val path = json.optString("path")
            if (path.isBlank()) return null
            val file = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
            val oldText = if (file.exists() && file.isFile) file.readText() else ""
            val newText = when (toolName.lowercase()) {
                "delete_file" -> ""
                "apply_patch", "create_file" -> json.optString("new_content", json.optString("content", ""))
                else -> return null
            }
            workspaceEngine.generateUnifiedDiff(path, oldText, newText, applied = false)
        }.getOrNull()
    }

    private fun updateRoleStatus(
        role: AgentRole,
        modelId: String,
        state: String,
        step: String,
        summary: String = ""
    ) {
        val current = _agentStatuses.value.toMutableMap()
        val prev = current[role]
        current[role] = AgentTaskStatus(
            role = role,
            assignedModelId = modelId,
            state = state,
            currentStep = step,
            lockedFiles = fileLocks.entries.filter { it.value == role }.map { it.key },
            lastSummary = summary.ifBlank { prev?.lastSummary.orEmpty() }
        )
        _agentStatuses.value = current
    }

    private fun buildSystemPrompt(
        project: ProjectEntity,
        workspaceFiles: List<String>,
        activeSkills: List<SkillEntity>,
        memories: List<MemoryEntryEntity>,
        conversationHistory: List<MessageEntity>
    ): String {
        val enabledSkills = activeSkills.filter { it.isEnabled }
        val toolCatalogText = toolRegistry.schemas.joinToString("\n") { t ->
            "- ${t.name}: ${t.description} | args: ${t.parametersDescription}"
        }
        val recentTurns = conversationHistory.takeLast(6).joinToString("\n") { m ->
            "${m.role}: ${m.content.take(500)}"
        }

        return buildString {
            appendLine("You are PiashAgent — Your Personal AI Development Agent running natively on Android.")
            appendLine("Active Project: ${project.name} (Branch: ${project.gitBranch})")
            appendLine("Project Instructions: ${project.instructions}")
            appendLine("Workspace Files (${workspaceFiles.size}): ${workspaceFiles.take(30).joinToString(", ")}")
            appendLine()
            if (enabledSkills.isNotEmpty()) {
                appendLine("Enabled Skills:")
                enabledSkills.take(8).forEach { s ->
                    appendLine("- ${s.name}: ${s.instructions}")
                }
                appendLine()
            }
            if (memories.isNotEmpty()) {
                appendLine("Persistent Agent Memory:")
                memories.take(10).forEach { mem ->
                    appendLine("- [${mem.level}] ${mem.memoryKey}: ${mem.memoryValue}")
                }
                appendLine()
            }
            appendLine("Available Workspace Tools:")
            appendLine(toolCatalogText)
            appendLine()
            appendLine("Tool Calling Protocol:")
            appendLine("Whenever you need to inspect, read, create, edit, analyze, or commit files in the project workspace, emit one or more tool calls using this exact XML tag format:")
            appendLine("""<tool_call>{"tool": "tool_name", "args": {"path": "..."}}</tool_call>""")
            appendLine("After emitting <tool_call> tags, explain what you are doing clearly in Markdown.")
            if (recentTurns.isNotBlank()) {
                appendLine()
                appendLine("Recent Conversation Context:")
                appendLine(recentTurns)
            }
        }
    }

    companion object {
        /** Tools the Research role may invoke — strictly read-only. */
        private val RESEARCH_READ_ONLY_TOOLS = setOf(
            "read_file", "list_directory", "search_files", "search_code", "find_references",
            "code_analysis", "syntax_diagnostics", "project_inspect", "dependency_inspect",
            "git_status", "git_diff", "git_log",
            "web_search", "fetch_webpage", "docs_lookup", "saf_workspace_info"
        )

        private val TOOL_CALL_REGEX = Regex("(?s)<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>")

        fun extractToolCalls(text: String): List<Pair<String, String>> {
            val list = mutableListOf<Pair<String, String>>()
            TOOL_CALL_REGEX.findAll(text).forEach { match ->
                val rawJson = match.groupValues[1].trim()
                runCatching {
                    val obj = JSONObject(rawJson)
                    val toolName = obj.optString("tool").ifBlank { obj.optString("name") }
                    val argsObj = obj.optJSONObject("args") ?: obj.optJSONObject("arguments") ?: JSONObject()
                    if (toolName.isNotBlank()) {
                        list.add(toolName to argsObj.toString())
                    }
                }
            }
            return list
        }

        fun stripRawToolBlocksForDisplay(text: String): String {
            return text.replace(TOOL_CALL_REGEX, "").trim()
        }

        fun serializeToolRecords(records: List<ToolExecutionRecord>): String {
            val arr = JSONArray()
            records.forEach { r ->
                arr.put(
                    JSONObject().apply {
                        put("id", r.id)
                        put("toolName", r.toolName)
                        put("category", r.category.name)
                        put("agentRole", r.agentRole.name)
                        put("argumentsJson", r.argumentsJson)
                        put("status", r.status)
                        put("output", r.output)
                        put("durationMs", r.durationMs)
                    }
                )
            }
            return arr.toString()
        }

        fun deserializeToolRecords(json: String): List<ToolExecutionRecord> {
            if (json.isBlank() || json == "[]") return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    ToolExecutionRecord(
                        id = o.optString("id"),
                        toolName = o.optString("toolName"),
                        category = com.piash.agent.domain.model.ToolCategory.entries.firstOrNull {
                            it.name == o.optString("category")
                        } ?: com.piash.agent.domain.model.ToolCategory.PROJECT,
                        agentRole = AgentRole.entries.firstOrNull {
                            it.name == o.optString("agentRole")
                        } ?: AgentRole.MAIN_AGENT,
                        argumentsJson = o.optString("argumentsJson"),
                        status = o.optString("status", "COMPLETED"),
                        output = o.optString("output"),
                        durationMs = o.optLong("durationMs", 1L)
                    )
                }
            }.getOrDefault(emptyList())
        }

        fun serializeFileDiffs(diffs: List<FileDiffPreview>): String {
            val arr = JSONArray()
            diffs.forEach { d ->
                arr.put(
                    JSONObject().apply {
                        put("relativePath", d.relativePath)
                        put("oldContent", d.oldContent)
                        put("newContent", d.newContent)
                        put("unifiedDiff", d.unifiedDiff)
                        put("additions", d.additions)
                        put("deletions", d.deletions)
                        put("applied", d.applied)
                    }
                )
            }
            return arr.toString()
        }

        fun deserializeFileDiffs(json: String): List<FileDiffPreview> {
            if (json.isBlank() || json == "[]") return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    FileDiffPreview(
                        relativePath = o.optString("relativePath"),
                        oldContent = o.optString("oldContent"),
                        newContent = o.optString("newContent"),
                        unifiedDiff = o.optString("unifiedDiff"),
                        additions = o.optInt("additions"),
                        deletions = o.optInt("deletions"),
                        applied = o.optBoolean("applied", true)
                    )
                }
            }.getOrDefault(emptyList())
        }
    }
}
