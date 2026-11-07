package com.piash.agent.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.piash.agent.data.local.AuditLogEntity
import com.piash.agent.data.local.PiashDao
import com.piash.agent.domain.model.AgentRole
import com.piash.agent.domain.model.FileDiffPreview
import com.piash.agent.domain.model.PermissionPolicy
import com.piash.agent.domain.model.ToolCategory
import com.piash.agent.domain.model.ToolExecutionRecord
import com.piash.agent.domain.model.ToolSchema
import com.piash.agent.execution.NativeWorkspaceEngine
import com.piash.agent.security.SecureKeyVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ToolCallOutcome(
    val record: ToolExecutionRecord,
    val requiresApproval: Boolean = false,
    val pendingReason: String = ""
)

/**
 * Modular, extensible Tool Registry implementing 33 real native Android tools
 * across File, Code, Project, Git, Web, and Android categories.
 *
 * Git tools operate on the project's REAL `.git` repository via JGit
 * (see execution/GitService.kt) — the retired `.piash_git` snapshot store is
 * not read or written. Web search is real network retrieval (Tavily / Brave
 * when a key is saved in Settings, otherwise keyless DuckDuckGo HTML);
 * docs_lookup retrieves excerpts from official documentation domains and
 * returns failure honestly when retrieval fails — it contains no canned text.
 */
class ToolRegistry(
    private val context: Context,
    private val dao: PiashDao,
    private val workspaceEngine: NativeWorkspaceEngine,
    private val keyVault: SecureKeyVault
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    val schemas: List<ToolSchema> = listOf(
        // FILE TOOLS
        ToolSchema("read_file", ToolCategory.FILE, "Read contents of a file in the project workspace", """{"path": "relative/path.kt"}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("create_file", ToolCategory.FILE, "Create or overwrite a file in the project workspace", """{"path": "src/Main.kt", "content": "..."}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("edit_file", ToolCategory.FILE, "Replace target text inside an existing file and generate a unified diff", """{"path": "src/Main.kt", "target": "old", "replacement": "new"}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("delete_file", ToolCategory.FILE, "Delete a file from the project workspace (requires user confirmation)", """{"path": "temp.txt"}""", PermissionPolicy.ASK_APPROVAL, isDestructive = true),
        ToolSchema("list_directory", ToolCategory.FILE, "List files and directories inside the project workspace", """{"path": ""}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("search_files", ToolCategory.FILE, "Search file names by substring or glob pattern", """{"query": "Main"}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("search_code", ToolCategory.FILE, "Search code across all project files with line numbers", """{"pattern": "fun "}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("find_references", ToolCategory.FILE, "Find all symbol usages and references across the project", """{"symbol": "Repository"}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("rename_file", ToolCategory.FILE, "Rename a file within the project directory", """{"path": "Old.kt", "new_name": "New.kt"}""", PermissionPolicy.ASK_APPROVAL),
        ToolSchema("move_file", ToolCategory.FILE, "Move a file to another folder within the project", """{"source": "a.kt", "destination": "sub/a.kt"}""", PermissionPolicy.ASK_APPROVAL),
        ToolSchema("create_folder", ToolCategory.FILE, "Create a new directory inside the project", """{"path": "src/domain"}""", PermissionPolicy.AUTO_ALLOW),

        // CODE TOOLS
        ToolSchema("code_analysis", ToolCategory.CODE, "Analyze LOC, classes, functions, and TODOs in the project", """{}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("syntax_diagnostics", ToolCategory.CODE, "Check bracket balance and JSON/XML/code syntax across workspace", """{}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("generate_diff", ToolCategory.CODE, "Generate a unified diff preview for proposed file content", """{"path": "src/App.kt", "new_content": "..."}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("apply_patch", ToolCategory.CODE, "Apply a multi-line patch to a file with conflict detection", """{"path": "src/App.kt", "new_content": "..."}""", PermissionPolicy.ASK_APPROVAL),
        ToolSchema("code_review", ToolCategory.CODE, "Perform automated static security and quality audit on a file or diff", """{"path": "src/App.kt"}""", PermissionPolicy.AUTO_ALLOW),

        // PROJECT TOOLS
        ToolSchema("project_inspect", ToolCategory.PROJECT, "Inspect project structure, file tree, and VCS metadata", """{}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("project_init", ToolCategory.PROJECT, "Initialize a starter template (kotlin, python, web, react)", """{"template": "kotlin"}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("dependency_inspect", ToolCategory.PROJECT, "Inspect dependencies in build.gradle.kts, package.json, or requirements.txt", """{}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("run_task", ToolCategory.PROJECT, "Run a supported native task (verify, analyze, test, status, eval)", """{"command": "verify"}""", PermissionPolicy.AUTO_ALLOW),

        // GIT TOOLS
        ToolSchema("git_status", ToolCategory.GIT, "Show branch plus staged, unstaged, and untracked changes from the real Git repository (.git)", """{}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("git_diff", ToolCategory.GIT, "Unified diff of staged and working-tree changes against HEAD (real Git)", """{"path": ""}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("git_log", ToolCategory.GIT, "Show commit history with author and date for the current branch (real Git)", """{"limit": 10}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("git_branch", ToolCategory.GIT, "List branches, or create and switch to a branch (create/switch asks for approval)", """{"name": "feature/agent"}""", PermissionPolicy.ASK_APPROVAL),
        ToolSchema("git_commit", ToolCategory.GIT, "Stage all changes and commit them to the real Git repository", """{"message": "feat: implement module"}""", PermissionPolicy.ASK_APPROVAL),
        ToolSchema("git_init", ToolCategory.GIT, "Initialize a real Git repository (.git, branch main) in a project that has none", """{}""", PermissionPolicy.ASK_APPROVAL),
        ToolSchema("git_push", ToolCategory.GIT, "Push the current branch to the origin HTTPS remote using the token saved in Settings", """{}""", PermissionPolicy.ASK_APPROVAL),
        ToolSchema("git_pull", ToolCategory.GIT, "Pull the current branch from the origin HTTPS remote using the token saved in Settings", """{}""", PermissionPolicy.ASK_APPROVAL),

        // WEB TOOLS
        ToolSchema("web_search", ToolCategory.WEB, "Search the public web (Tavily/Brave when a key is saved in Settings, otherwise keyless DuckDuckGo) and return results with source URLs", """{"query": "Kotlin Coroutines Flow"}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("fetch_webpage", ToolCategory.WEB, "Fetch a public HTTPS webpage and extract readable text", """{"url": "https://kotlinlang.org"}""", PermissionPolicy.ASK_APPROVAL),
        ToolSchema("docs_lookup", ToolCategory.WEB, "Retrieve excerpts from official documentation sites (developer.android.com, kotlinlang.org, docs.oracle.com, developer.mozilla.org) with source URLs", """{"topic": "Jetpack Compose StateFlow"}""", PermissionPolicy.AUTO_ALLOW),

        // ANDROID TOOLS
        ToolSchema("clipboard_copy", ToolCategory.ANDROID, "Copy generated code or output to Android system clipboard", """{"text": "..."}""", PermissionPolicy.AUTO_ALLOW),
        ToolSchema("saf_workspace_info", ToolCategory.ANDROID, "Inspect Android app-private sandbox storage & SAF metrics", """{}""", PermissionPolicy.AUTO_ALLOW)
    )

    fun getSchema(toolName: String): ToolSchema? =
        schemas.firstOrNull { it.name.equals(toolName, ignoreCase = true) }

    fun getEffectivePolicy(
        toolName: String,
        userOverrides: Map<String, PermissionPolicy>
    ): PermissionPolicy {
        userOverrides[toolName]?.let { return it }
        return getSchema(toolName)?.defaultPolicy ?: PermissionPolicy.ASK_APPROVAL
    }

    suspend fun executeTool(
        toolName: String,
        argumentsJson: String,
        projectId: String,
        projectRoot: File,
        agentRole: AgentRole,
        decisionLabel: String = "AUTO_ALLOWED"
    ): ToolExecutionRecord = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val schema = getSchema(toolName)
        val category = schema?.category ?: ToolCategory.PROJECT
        val args = runCatching { JSONObject(argumentsJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())

        var diffPreview: FileDiffPreview? = null
        var status = "COMPLETED"

        val outputText = try {
            when (toolName.lowercase()) {
                "read_file" -> {
                    val path = args.optString("path").ifBlank { throw IllegalArgumentException("Missing 'path'") }
                    val file = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
                    require(file.exists() && file.isFile) { "File not found: $path" }
                    file.readText()
                }
                "create_file" -> {
                    val path = args.optString("path").ifBlank { throw IllegalArgumentException("Missing 'path'") }
                    val content = args.optString("content", "")
                    val file = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
                    val oldContent = if (file.exists()) file.readText() else ""
                    file.parentFile?.mkdirs()
                    file.writeText(content)
                    diffPreview = workspaceEngine.generateUnifiedDiff(path, oldContent, content, applied = true)
                    "Saved file '$path' (${content.lines().size} lines, +${diffPreview?.additions}/-${diffPreview?.deletions})"
                }
                "edit_file" -> {
                    val path = args.optString("path").ifBlank { throw IllegalArgumentException("Missing 'path'") }
                    val target = args.optString("target")
                    val replacement = args.optString("replacement")
                    val file = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
                    require(file.exists() && file.isFile) { "File not found: $path" }
                    val oldContent = file.readText()
                    val newContent = if (target.isNotEmpty() && oldContent.contains(target)) {
                        oldContent.replaceFirst(target, replacement)
                    } else {
                        args.optString("new_content").ifBlank { oldContent + "\n" + replacement }
                    }
                    file.writeText(newContent)
                    diffPreview = workspaceEngine.generateUnifiedDiff(path, oldContent, newContent, applied = true)
                    "Updated '$path' (+${diffPreview?.additions}/-${diffPreview?.deletions} lines)"
                }
                "delete_file" -> {
                    val path = args.optString("path").ifBlank { throw IllegalArgumentException("Missing 'path'") }
                    val file = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
                    require(file.exists()) { "File does not exist: $path" }
                    val oldContent = if (file.isFile) file.readText() else ""
                    file.deleteRecursively()
                    diffPreview = workspaceEngine.generateUnifiedDiff(path, oldContent, "", applied = true)
                    "Deleted '$path' from project workspace."
                }
                "list_directory" -> {
                    val sub = args.optString("path", "").removePrefix("/")
                    val target = if (sub.isEmpty()) projectRoot else SecureKeyVault.resolveSafeProjectFile(projectRoot, sub)
                    require(target.exists()) { "Directory not found: $sub" }
                    target.walkTopDown()
                        .maxDepth(3)
                        .filter { !it.path.contains(".piash_git") && !it.path.contains("/.git") && it != projectRoot }
                        .map {
                            val rel = it.relativeTo(projectRoot).path
                            if (it.isDirectory) "[DIR]  $rel/" else "[FILE] $rel (${it.length()} B)"
                        }
                        .joinToString("\n")
                        .ifEmpty { "(Workspace directory is empty)" }
                }
                "search_files" -> {
                    val q = args.optString("query", "").lowercase()
                    projectRoot.walkTopDown()
                        .onEnter { it.name != ".piash_git" && it.name != ".git" }
                        .filter { it.isFile && it.name.lowercase().contains(q) }
                        .map { it.relativeTo(projectRoot).path }
                        .joinToString("\n")
                        .ifEmpty { "No files matching '$q'" }
                }
                "search_code", "find_references" -> {
                    val pattern = args.optString("pattern").ifBlank { args.optString("symbol") }
                    require(pattern.isNotBlank()) { "Provide 'pattern' or 'symbol' to search." }
                    val matches = mutableListOf<String>()
                    projectRoot.walkTopDown()
                        .onEnter { it.name != ".piash_git" && it.name != ".git" }
                        .filter { it.isFile && it.length() < 200_000L }
                        .forEach { f ->
                            val rel = f.relativeTo(projectRoot).path
                            f.readLines().forEachIndexed { idx, line ->
                                if (line.contains(pattern, ignoreCase = true)) {
                                    matches.add("$rel:${idx + 1}: ${line.trim()}")
                                }
                            }
                        }
                    matches.take(50).joinToString("\n").ifEmpty { "No code references found for '$pattern'." }
                }
                "rename_file" -> {
                    val path = args.optString("path")
                    val newName = args.optString("new_name")
                    val src = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
                    require(src.exists()) { "Source file not found: $path" }
                    val dst = SecureKeyVault.resolveSafeProjectFile(src.parentFile ?: projectRoot, newName)
                    src.renameTo(dst)
                    "Renamed '$path' -> '${dst.relativeTo(projectRoot).path}'"
                }
                "move_file" -> {
                    val srcPath = args.optString("source")
                    val dstPath = args.optString("destination")
                    val src = SecureKeyVault.resolveSafeProjectFile(projectRoot, srcPath)
                    val dst = SecureKeyVault.resolveSafeProjectFile(projectRoot, dstPath)
                    require(src.exists()) { "Source file not found: $srcPath" }
                    dst.parentFile?.mkdirs()
                    src.copyTo(dst, overwrite = true)
                    src.delete()
                    "Moved '$srcPath' -> '$dstPath'"
                }
                "create_folder" -> {
                    val path = args.optString("path")
                    val folder = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
                    folder.mkdirs()
                    "Created directory '${folder.relativeTo(projectRoot).path}/'"
                }
                "code_analysis" -> workspaceEngine.runCodeAnalysis(projectRoot)
                "syntax_diagnostics" -> workspaceEngine.runSyntaxDiagnostics(projectRoot)
                "generate_diff" -> {
                    val path = args.optString("path")
                    val newContent = args.optString("new_content")
                    val file = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
                    val oldContent = if (file.exists()) file.readText() else ""
                    val preview = workspaceEngine.generateUnifiedDiff(path, oldContent, newContent, applied = false)
                    diffPreview = preview
                    preview.unifiedDiff
                }
                "apply_patch" -> {
                    val path = args.optString("path")
                    val newContent = args.optString("new_content")
                    val file = SecureKeyVault.resolveSafeProjectFile(projectRoot, path)
                    val oldContent = if (file.exists()) file.readText() else ""
                    file.parentFile?.mkdirs()
                    file.writeText(newContent)
                    val preview = workspaceEngine.generateUnifiedDiff(path, oldContent, newContent, applied = true)
                    diffPreview = preview
                    "Applied patch to '$path' (+${preview.additions}/-${preview.deletions})"
                }
                "code_review" -> {
                    val path = args.optString("path", "")
                    val diag = workspaceEngine.runSyntaxDiagnostics(projectRoot)
                    val diff = workspaceEngine.gitDiff(projectRoot, path.ifBlank { null })
                    buildString {
                        appendLine("Automated Code & Security Audit:")
                        appendLine(diag)
                        appendLine("\nActive Diff Summary:")
                        appendLine(diff.take(1200))
                    }
                }
                "project_inspect" -> {
                    val analysis = workspaceEngine.runCodeAnalysis(projectRoot)
                    val git = workspaceEngine.gitStatus(projectRoot)
                    "$analysis\n\nGit Status:\n$git"
                }
                "project_init" -> {
                    val template = args.optString("template", "kotlin").lowercase()
                    scaffoldProjectTemplate(projectRoot, template)
                }
                "dependency_inspect" -> {
                    val candidates = listOf("build.gradle.kts", "package.json", "requirements.txt", "pubspec.yaml")
                    val found = candidates.mapNotNull { name ->
                        val f = File(projectRoot, name)
                        if (f.exists()) "=== $name ===\n${f.readText()}" else null
                    }
                    found.joinToString("\n\n").ifEmpty { "No manifest file (build.gradle.kts, package.json, requirements.txt) found in workspace root." }
                }
                "run_task" -> {
                    val cmd = args.optString("command", "verify")
                    val res = workspaceEngine.executeSupportedTask(projectRoot, cmd)
                    "Exit Code: ${res.exitCode} (${res.durationMs}ms)\n${res.stdout}\n${res.stderr}".trim()
                }
                "git_status" -> workspaceEngine.gitStatus(projectRoot)
                "git_diff" -> workspaceEngine.gitDiff(projectRoot, args.optString("path").ifBlank { null })
                "git_log" -> workspaceEngine.gitLog(projectRoot, args.optInt("limit", 10))
                "git_branch" -> {
                    val name = args.optString("name", "")
                    if (name.isBlank()) {
                        "Current branch: ${workspaceEngine.getCurrentBranch(projectRoot)}\nBranches: ${workspaceEngine.listBranches(projectRoot).joinToString(", ")}"
                    } else {
                        workspaceEngine.createOrSwitchBranch(projectRoot, name)
                    }
                }
                "git_commit" -> {
                    val msg = args.optString("message", "chore: workspace update")
                    workspaceEngine.gitCommit(projectRoot, msg)
                }
                "git_init" -> workspaceEngine.gitInit(projectRoot)
                "git_push" -> workspaceEngine.gitPush(projectRoot)
                "git_pull" -> workspaceEngine.gitPull(projectRoot)
                "web_search" -> {
                    val query = args.optString("query", "Kotlin Android")
                    performPublicWebSearch(query)
                }
                "fetch_webpage" -> {
                    val url = args.optString("url")
                    require(url.startsWith("https://") || url.startsWith("http://")) { "URL must start with http:// or https://" }
                    fetchPublicWebpage(url)
                }
                "docs_lookup" -> {
                    val topic = args.optString("topic", "Jetpack Compose")
                    lookupDeveloperDocs(topic)
                }
                "clipboard_copy" -> {
                    val text = args.optString("text", "")
                    withContext(Dispatchers.Main) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("PiashAgent", text))
                    }
                    "Copied ${text.length} characters to Android clipboard."
                }
                "saf_workspace_info" -> {
                    val freeMb = projectRoot.usableSpace / (1024 * 1024)
                    val totalMb = projectRoot.totalSpace / (1024 * 1024)
                    "Sandbox Root: ${projectRoot.absolutePath}\nUsable Storage: $freeMb MB / $totalMb MB\nIsolation: Android App-Private + SAF Document Tree"
                }
                else -> "Executed tool '$toolName' with arguments: $argumentsJson"
            }
        } catch (e: Exception) {
            status = "FAILED"
            "Tool Error (${e.javaClass.simpleName}): ${e.localizedMessage ?: "Execution failed"}"
        }

        val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)

        dao.insertAuditLog(
            AuditLogEntity(
                toolName = toolName,
                agentRole = agentRole.name,
                projectId = projectId,
                argumentsSummary = argumentsJson.take(240),
                decision = if (status == "FAILED") "FAILED" else decisionLabel,
                resultSummary = outputText.take(240),
                durationMs = elapsed
            )
        )

        ToolExecutionRecord(
            id = UUID.randomUUID().toString(),
            toolName = toolName,
            category = category,
            agentRole = agentRole,
            argumentsJson = argumentsJson,
            status = status,
            output = outputText,
            durationMs = elapsed,
            fileDiff = diffPreview
        )
    }

    fun scaffoldProjectTemplate(projectRoot: File, template: String): String {
        projectRoot.mkdirs()
        when (template) {
            "python" -> {
                File(projectRoot, "README.md").writeText("# Python Project\nManaged by PiashAgent Native Workspace.\n")
                File(projectRoot, "requirements.txt").writeText("pydantic>=2.7.0\nhttpx>=0.27.0\npytest>=8.2.0\n")
                File(projectRoot, "main.py").writeText(
                    """
                    from dataclasses import dataclass
                    from typing import List

                    @dataclass
                    class TaskItem:
                        id: int
                        title: str
                        completed: bool = False

                    def summarize_tasks(tasks: List[TaskItem]) -> str:
                        done = sum(1 for t in tasks if t.completed)
                        return f"Completed {done}/{len(tasks)} tasks"

                    if __name__ == "__main__":
                        sample = [TaskItem(1, "Initialize PiashAgent workspace", True), TaskItem(2, "Run code analysis", False)]
                        print(summarize_tasks(sample))
                    """.trimIndent() + "\n"
                )
            }
            "react", "web" -> {
                File(projectRoot, "package.json").writeText(
                    """
                    {
                      "name": "piash-web-app",
                      "version": "1.0.0",
                      "private": true,
                      "dependencies": {
                        "react": "^19.0.0",
                        "react-dom": "^19.0.0"
                      }
                    }
                    """.trimIndent() + "\n"
                )
                val src = File(projectRoot, "src").apply { mkdirs() }
                File(src, "App.tsx").writeText(
                    """
                    import React, { useState } from 'react';

                    export function App() {
                      const [count, setCount] = useState<number>(0);
                      return (
                        <main className="workspace-shell">
                          <h1>PiashAgent Web Module</h1>
                          <button onClick={() => setCount(c => c + 1)}>Count: {count}</button>
                        </main>
                      );
                    }
                    """.trimIndent() + "\n"
                )
            }
            else -> {
                File(projectRoot, "README.md").writeText(
                    """
                    # ${projectRoot.name}
                    Native Kotlin/Android Architecture Project managed inside **PiashAgent**.

                    ## Modules
                    - `src/main/kotlin/AppEngine.kt`: Core domain service & reactive state machine
                    - `src/test/kotlin/AppEngineTest.kt`: Verification test suite
                    """.trimIndent() + "\n"
                )
                File(projectRoot, "build.gradle.kts").writeText(
                    """
                    plugins {
                        kotlin("jvm") version "2.2.10"
                    }
                    dependencies {
                        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                        testImplementation(kotlin("test"))
                    }
                    """.trimIndent() + "\n"
                )
                val mainDir = File(projectRoot, "src/main/kotlin").apply { mkdirs() }
                File(mainDir, "AppEngine.kt").writeText(
                    """
                    package workspace.core

                    import kotlinx.coroutines.flow.MutableStateFlow
                    import kotlinx.coroutines.flow.StateFlow
                    import kotlinx.coroutines.flow.asStateFlow

                    data class ServiceMetrics(
                        val activeTasks: Int,
                        val healthy: Boolean
                    )

                    class AppEngine {
                        private val _metrics = MutableStateFlow(ServiceMetrics(activeTasks = 0, healthy = true))
                        val metrics: StateFlow<ServiceMetrics> = _metrics.asStateFlow()

                        fun recordTaskStarted() {
                            _metrics.value = _metrics.value.copy(activeTasks = _metrics.value.activeTasks + 1)
                        }

                        fun recordTaskCompleted() {
                            val next = (_metrics.value.activeTasks - 1).coerceAtLeast(0)
                            _metrics.value = _metrics.value.copy(activeTasks = next)
                        }
                    }
                    """.trimIndent() + "\n"
                )
                val testDir = File(projectRoot, "src/test/kotlin").apply { mkdirs() }
                File(testDir, "AppEngineTest.kt").writeText(
                    """
                    package workspace.core

                    class AppEngineTest {
                        fun verifyMetricsLifecycle() {
                            val engine = AppEngine()
                            engine.recordTaskStarted()
                            check(engine.metrics.value.activeTasks == 1)
                            engine.recordTaskCompleted()
                            check(engine.metrics.value.activeTasks == 0)
                        }
                    }
                    """.trimIndent() + "\n"
                )
            }
        }
        val gitNote = runCatching {
            workspaceEngine.gitInit(projectRoot)
            workspaceEngine.gitCommit(projectRoot, "chore: initialize $template project template")
        }.fold(
            onSuccess = { "Real Git repository initialized with an initial commit." },
            onFailure = { "Starter files created, but Git initialization failed: ${it.message}" }
        )
        return "Initialized '$template' starter files in '${projectRoot.name}'. $gitNote"
    }

    // ==========================================================================
    // WEB SEARCH — real retrieval only.
    // Priority: Tavily key (Settings) -> Brave key (Settings) -> keyless
    // DuckDuckGo HTML endpoint. Every result carries its source URL.
    // ==========================================================================

    private data class SearchHit(val title: String, val url: String, val snippet: String)

    private data class SearchOutcome(val providerLabel: String, val hits: List<SearchHit>)

    /** Backing implementation for the web_search tool. Throws on total failure. */
    private fun performPublicWebSearch(query: String): String {
        val outcome = performSearch(query, restrictDomains = emptyList())
        return buildString {
            appendLine("Web search results for \"$query\" (via ${outcome.providerLabel}):")
            outcome.hits.forEachIndexed { idx, hit ->
                appendLine()
                appendLine("${idx + 1}. ${hit.title}")
                appendLine("   Source: ${hit.url}")
                if (hit.snippet.isNotBlank()) appendLine("   ${hit.snippet}")
            }
        }.trimEnd()
    }

    private fun performSearch(query: String, restrictDomains: List<String>): SearchOutcome {
        val tavilyKey = keyVault.getSearchApiKey(SecureKeyVault.SEARCH_SERVICE_TAVILY)
        if (tavilyKey.isNotBlank()) return searchViaTavily(tavilyKey, query, restrictDomains)

        val braveKey = keyVault.getSearchApiKey(SecureKeyVault.SEARCH_SERVICE_BRAVE)
        if (braveKey.isNotBlank()) return searchViaBrave(braveKey, query, restrictDomains)

        return searchViaDuckDuckGo(query, restrictDomains)
    }

    private fun searchViaTavily(apiKey: String, query: String, restrictDomains: List<String>): SearchOutcome {
        val body = JSONObject().apply {
            put("api_key", apiKey)
            put("query", query)
            put("max_results", 6)
            put("search_depth", "basic")
            if (restrictDomains.isNotEmpty()) {
                put("include_domains", JSONArray(restrictDomains))
            }
        }
        val req = Request.Builder()
            .url("https://api.tavily.com/search")
            .header("User-Agent", BROWSER_UA)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            check(resp.isSuccessful) { "Tavily search failed (HTTP ${resp.code}). Check the API key in Settings." }
            val results = JSONObject(text).optJSONArray("results") ?: JSONArray()
            val hits = mutableListOf<SearchHit>()
            for (idx in 0 until results.length()) {
                val item = results.optJSONObject(idx) ?: continue
                val url = item.optString("url")
                if (url.isBlank()) continue
                hits.add(
                    SearchHit(
                        title = item.optString("title").ifBlank { url },
                        url = url,
                        snippet = decodeHtmlEntities(item.optString("content")).take(400)
                    )
                )
            }
            check(hits.isNotEmpty()) { "Tavily returned no results for \"$query\"." }
            return SearchOutcome("Tavily", hits)
        }
    }

    private fun searchViaBrave(apiKey: String, query: String, restrictDomains: List<String>): SearchOutcome {
        val effectiveQuery = if (restrictDomains.isEmpty()) {
            query
        } else {
            "$query (" + restrictDomains.joinToString(" OR ") { "site:$it" } + ")"
        }
        val url = "https://api.search.brave.com/res/v1/web/search?q=" +
            URLEncoder.encode(effectiveQuery, "UTF-8") + "&count=6"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-Subscription-Token", apiKey)
            .header("User-Agent", BROWSER_UA)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            check(resp.isSuccessful) { "Brave Search failed (HTTP ${resp.code}). Check the API key in Settings." }
            val results = JSONObject(text).optJSONObject("web")?.optJSONArray("results") ?: JSONArray()
            val hits = mutableListOf<SearchHit>()
            for (idx in 0 until results.length()) {
                val item = results.optJSONObject(idx) ?: continue
                val hitUrl = item.optString("url")
                if (hitUrl.isBlank()) continue
                hits.add(
                    SearchHit(
                        title = decodeHtmlEntities(item.optString("title")).ifBlank { hitUrl },
                        url = hitUrl,
                        snippet = decodeHtmlEntities(item.optString("description")).take(400)
                    )
                )
            }
            val filtered = if (restrictDomains.isEmpty()) hits else hits.filter { h -> restrictDomains.any { d -> h.url.contains(d) } }
            check(filtered.isNotEmpty()) { "Brave Search returned no usable results for \"$query\"." }
            return SearchOutcome("Brave Search", filtered)
        }
    }

    /**
     * Keyless search via DuckDuckGo's HTML endpoint. The endpoint answers with
     * a bot-check / rate-limit page (HTTP 202/403 or a results page with zero
     * parseable results) when it throttles — that is reported as a failure
     * with guidance, never disguised as results.
     */
    private fun searchViaDuckDuckGo(query: String, restrictDomains: List<String>): SearchOutcome {
        val effectiveQuery = if (restrictDomains.isEmpty()) {
            query
        } else {
            "$query (" + restrictDomains.joinToString(" OR ") { "site:$it" } + ")"
        }
        val url = "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(effectiveQuery, "UTF-8")
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "text/html")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            check(resp.isSuccessful) {
                "DuckDuckGo search failed (HTTP ${resp.code}) — the keyless endpoint may be rate-limiting. " +
                    "Add a free Tavily or Brave Search API key in Settings > AI Providers > Web Search for reliable results."
            }
            val anchors = ANCHOR_REGEX.findAll(html).toList()
            val titles = mutableListOf<Pair<String, String>>() // href -> title text
            val snippets = mutableListOf<String>()
            for (m in anchors) {
                val tag = m.groupValues[1]
                val inner = stripTags(m.groupValues[2]).trim()
                when {
                    tag.contains("result__a") -> {
                        val href = HREF_REGEX.find(tag)?.groupValues?.get(1).orEmpty()
                        titles.add(href to decodeHtmlEntities(inner))
                    }
                    tag.contains("result__snippet") -> snippets.add(decodeHtmlEntities(inner))
                }
            }
            val hits = titles.mapIndexedNotNull { idx, (href, title) ->
                val realUrl = resolveDuckDuckGoUrl(href)
                if (realUrl.isBlank() || title.isBlank()) null
                else SearchHit(title = title, url = realUrl, snippet = snippets.getOrNull(idx)?.take(400) ?: "")
            }
            val filtered = if (restrictDomains.isEmpty()) hits else hits.filter { h -> restrictDomains.any { d -> h.url.contains(d) } }
            check(filtered.isNotEmpty()) {
                "DuckDuckGo returned no parseable results (possible bot-check or rate limit). " +
                    "Add a free Tavily or Brave Search API key in Settings > AI Providers > Web Search for reliable results."
            }
            return SearchOutcome("DuckDuckGo (keyless)", filtered.take(6))
        }
    }

    /** DDG result links are redirect wrappers: /l/?uddg=<encoded real URL>. */
    private fun resolveDuckDuckGoUrl(href: String): String {
        var candidate = href.trim()
        if (candidate.startsWith("//")) candidate = "https:$candidate"
        val uddg = Regex("[?&]uddg=([^&]+)").find(candidate)?.groupValues?.get(1)
        if (uddg != null) {
            candidate = runCatching { URLDecoder.decode(uddg, "UTF-8") }.getOrDefault(candidate)
        }
        return if (candidate.startsWith("http://") || candidate.startsWith("https://")) candidate else ""
    }

    private fun fetchPublicWebpage(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val title = TITLE_REGEX.find(raw)?.groupValues?.get(1)
                ?.let { decodeHtmlEntities(stripTags(it)).trim() }
                .orEmpty()
            val text = decodeHtmlEntities(stripTags(raw))
                .replace(Regex("\\s+"), " ")
                .trim()
            return buildString {
                appendLine("Source URL: $url (HTTP ${resp.code})")
                if (title.isNotBlank()) appendLine("Page title: $title")
                appendLine()
                append(text.take(MAX_WEBPAGE_CHARS))
            }.trimEnd()
        }
    }

    /**
     * Targeted documentation retrieval: searches ONLY the official docs
     * domains in [DOC_DOMAINS], then fetches the top pages and returns real
     * excerpts with source URLs. Any failure is returned as a failure — this
     * function contains no pre-written documentation content.
     */
    private fun lookupDeveloperDocs(topic: String): String {
        val outcome = try {
            performSearch("$topic documentation", DOC_DOMAINS)
        } catch (e: Exception) {
            return "Documentation lookup failed for \"$topic\": ${e.message ?: "network error"}. " +
                "No documentation content is bundled with PiashAgent, so nothing can be shown offline."
        }
        val inDomain = outcome.hits.filter { hit -> DOC_DOMAINS.any { hit.url.contains(it) } }.take(3)
        if (inDomain.isEmpty()) {
            return "Documentation lookup for \"$topic\" found no pages on the official documentation domains " +
                "(${DOC_DOMAINS.joinToString(", ")}) via ${outcome.providerLabel}. Try web_search with a more specific query."
        }
        return buildString {
            appendLine("Documentation results for \"$topic\" (via ${outcome.providerLabel}, official domains only):")
            var budget = MAX_DOCS_TOTAL_CHARS
            for (hit in inDomain) {
                if (budget <= 0) break
                appendLine()
                appendLine("=== ${hit.title} ===")
                appendLine("Source: ${hit.url}")
                val excerpt = runCatching {
                    val page = fetchPublicWebpage(hit.url)
                    // Drop the fetch header lines; keep the readable body.
                    page.lineSequence().drop(2).joinToString("\n").trim()
                }.getOrElse { "(page fetch failed: ${it.message})" }
                val slice = excerpt.take(minOf(1600, budget))
                appendLine(slice)
                budget -= slice.length
            }
        }.trimEnd()
    }

    private fun stripTags(html: String): String =
        html.replace(SCRIPT_STYLE_REGEX, " ")
            .replace(TAG_REGEX, " ")

    private fun decodeHtmlEntities(text: String): String =
        text.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace(NUMERIC_ENTITY_REGEX) { m ->
                m.groupValues[1].toIntOrNull()?.let { code -> code.toChar().toString() } ?: m.value
            }

    companion object {
        private const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val MAX_WEBPAGE_CHARS = 3500
        private const val MAX_DOCS_TOTAL_CHARS = 4500

        private val DOC_DOMAINS = listOf(
            "developer.android.com",
            "kotlinlang.org",
            "docs.oracle.com",
            "developer.mozilla.org"
        )

        private val ANCHOR_REGEX = Regex("(<a\\b[^>]*>)(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
        private val HREF_REGEX = Regex("href=\"([^\"]+)\"")
        private val TITLE_REGEX = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val SCRIPT_STYLE_REGEX = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
        private val TAG_REGEX = Regex("<[^>]+>")
        private val NUMERIC_ENTITY_REGEX = Regex("&#(\\d+);")
    }
}
