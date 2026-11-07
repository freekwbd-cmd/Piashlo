package com.piash.agent.execution

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.CheckoutConflictException
import org.eclipse.jgit.api.errors.NoFilepatternException
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.AbstractTreeIterator
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.treewalk.filter.PathFilter
import org.eclipse.jgit.api.MergeResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** Identity used as Git author/committer. Sourced from Settings; see defaults. */
data class GitIdentity(
    val name: String,
    val email: String
) {
    companion object {
        val DEFAULT = GitIdentity("PiashAgent", "agent@piash.local")
    }
}

/**
 * Real Git implementation backed by JGit (pure Java, no native binaries, no
 * Termux/Proot/Root), operating on the project's actual `.git` directory.
 *
 * This replaces the retired `.piash_git` snapshot store: every operation here
 * reads or writes a standard Git repository that interoperates with desktop
 * Git and hosting services. Existing `.piash_git` folders on disk are never
 * touched by this class.
 *
 * Every public method opens the repository, uses it, and closes it — no
 * handles or index locks leak between calls. All methods are blocking file /
 * network I/O and must be called off the main thread.
 */
class GitService {

    fun isGitRepository(projectRoot: File): Boolean =
        File(projectRoot, ".git").isDirectory

    private fun open(projectRoot: File): Git {
        val gitDir = File(projectRoot, ".git")
        require(gitDir.isDirectory) { NOT_A_REPO }
        val repo = FileRepositoryBuilder()
            .setGitDir(gitDir)
            .setWorkTree(projectRoot)
            .setMustExist(true)
            .build()
        return Git(repo)
    }

    fun gitInit(projectRoot: File): String {
        if (isGitRepository(projectRoot)) {
            return "Already a Git repository (current branch: '${currentBranch(projectRoot)}'). Nothing to do."
        }
        projectRoot.mkdirs()
        Git.init()
            .setDirectory(projectRoot)
            .setInitialBranch("main")
            .call()
            .use { /* handle closed immediately; init result is on disk */ }
        return "Initialized empty Git repository in '${projectRoot.name}' (.git created, initial branch 'main')."
    }

    /** Current branch short name, "" when not a repository, "(detached HEAD)" when detached. */
    fun currentBranch(projectRoot: File): String {
        if (!isGitRepository(projectRoot)) return ""
        return open(projectRoot).use { git ->
            git.repository.branch ?: "(detached HEAD)"
        }
    }

    fun gitStatus(projectRoot: File): String {
        if (!isGitRepository(projectRoot)) return NOT_A_REPO
        return open(projectRoot).use { git ->
            val branch = git.repository.branch ?: "(detached HEAD)"
            val st = git.status().call()
            buildString {
                appendLine("On branch $branch")
                if (st.isClean) {
                    appendLine("nothing to commit, working tree clean")
                }
                if (st.conflicting.isNotEmpty()) {
                    appendLine("\nUnmerged paths (merge conflicts — resolve these files first):")
                    st.conflicting.sorted().forEach { appendLine("  UU $it") }
                }
                val staged = st.added.map { "  A  $it" } +
                    st.changed.map { "  M  $it" } +
                    st.removed.map { "  D  $it" }
                if (staged.isNotEmpty()) {
                    appendLine("\nChanges to be committed (staged):")
                    staged.sorted().forEach { appendLine(it) }
                }
                val unstaged = st.modified.map { "  M  $it" } +
                    st.missing.map { "  D  $it" }
                if (unstaged.isNotEmpty()) {
                    appendLine("\nChanges not staged for commit:")
                    unstaged.sorted().forEach { appendLine(it) }
                }
                if (st.untracked.isNotEmpty()) {
                    appendLine("\nUntracked files:")
                    st.untracked.sorted().forEach { appendLine("  ?? $it") }
                }
            }.trimEnd()
        }
    }

    fun gitDiff(projectRoot: File, targetPath: String? = null): String {
        if (!isGitRepository(projectRoot)) return NOT_A_REPO
        return open(projectRoot).use { git ->
            val repo = git.repository
            val path = targetPath?.removePrefix("/")?.ifBlank { null }

            // One ObjectReader for the whole diff: CanonicalTreeParser loads
            // subtrees lazily through it during the walk, so it must stay open
            // until both sections are formatted (closing it early surfaces as
            // MissingObjectException). It is closed by the caller-side `use`.
            val reader = repo.newObjectReader()

            fun headTree(): AbstractTreeIterator {
                val treeId = repo.resolve("HEAD^{tree}") ?: return EmptyTreeIterator()
                val parser = CanonicalTreeParser()
                parser.reset(reader, treeId)
                return parser
            }

            fun section(
                oldTree: () -> AbstractTreeIterator,
                newTree: () -> AbstractTreeIterator
            ): String {
                // DiffCommand.setOutputStream formats with the correct content
                // sources — a hand-rolled DiffFormatter cannot read working-tree
                // (FileTreeIterator) content and dies with MissingObjectException.
                val out = ByteArrayOutputStream()
                val cmd = git.diff()
                    .setOldTree(oldTree())
                    .setNewTree(newTree())
                    .setOutputStream(out)
                if (path != null) cmd.setPathFilter(PathFilter.create(path))
                cmd.call()
                return out.toString("UTF-8").trimEnd()
            }

            val staged: String
            val unstaged: String
            try {
                staged = section({ headTree() }, { DirCacheIterator(repo.readDirCache()) })
                unstaged = section(
                    { DirCacheIterator(repo.readDirCache()) },
                    { FileTreeIterator(repo) }
                )
            } finally {
                reader.close()
            }

            val combined = buildString {
                if (staged.isNotBlank()) {
                    appendLine("=== Changes to be committed (staged) ===")
                    appendLine(staged)
                }
                if (unstaged.isNotBlank()) {
                    if (isNotEmpty()) appendLine()
                    appendLine("=== Changes not staged for commit (working tree) ===")
                    appendLine(unstaged)
                }
            }.trimEnd()

            when {
                combined.isBlank() -> "No differences against HEAD — working tree and index match."
                combined.length > MAX_DIFF_CHARS ->
                    combined.take(MAX_DIFF_CHARS) + "\n… (diff truncated at $MAX_DIFF_CHARS characters)"
                else -> combined
            }
        }
    }

    fun gitLog(projectRoot: File, limit: Int = 15): String {
        if (!isGitRepository(projectRoot)) return NOT_A_REPO
        return open(projectRoot).use { git ->
            val repo = git.repository
            val branch = repo.branch ?: "(detached HEAD)"
            if (repo.resolve("HEAD") == null) {
                return "No commits yet on branch '$branch'. Make the first commit with git_commit."
            }
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
            val commits = git.log().setMaxCount(limit.coerceIn(1, 100)).call()
            buildString {
                commits.forEach { commit ->
                    val ident = commit.authorIdent
                    appendLine("commit ${commit.id.name}")
                    if (ident != null) {
                        sdf.timeZone = ident.timeZone
                        appendLine("Author: ${ident.name} <${ident.emailAddress}>")
                        appendLine("Date:   ${sdf.format(ident.`when`)}")
                    }
                    appendLine()
                    commit.fullMessage.trim().lines().forEach { appendLine("    $it") }
                    appendLine()
                }
            }.trimEnd().ifBlank { "No commits found." }
        }
    }

    fun listBranches(projectRoot: File): List<String> {
        if (!isGitRepository(projectRoot)) return emptyList()
        return open(projectRoot).use { git ->
            git.branchList().call().map { Repository.shortenRefName(it.name) }
        }
    }

    fun branchSummary(projectRoot: File): String {
        if (!isGitRepository(projectRoot)) return NOT_A_REPO
        val current = currentBranch(projectRoot)
        val branches = listBranches(projectRoot)
        if (branches.isEmpty()) {
            return "On branch '$current' (no commits yet — branches appear after the first commit)."
        }
        return buildString {
            appendLine("Current branch: $current")
            appendLine("Branches:")
            branches.forEach { appendLine(if (it == current) "* $it" else "  $it") }
        }.trimEnd()
    }

    fun createOrSwitchBranch(projectRoot: File, branchName: String): String {
        val sanitized = branchName.trim()
            .replace(Regex("[^a-zA-Z0-9._/-]"), "-")
            .replace("..", ".")
            .trim('/', '.', '-')
        require(sanitized.isNotBlank()) { "Branch name cannot be empty." }
        return open(projectRoot).use { git ->
            val repo = git.repository
            val exists = git.branchList().call()
                .any { Repository.shortenRefName(it.name) == sanitized }
            try {
                if (exists) {
                    git.checkout().setName(sanitized).call()
                    "Switched to branch '$sanitized'."
                } else {
                    check(repo.resolve("HEAD") != null) {
                        "Cannot create branch '$sanitized' before the first commit. Commit something first."
                    }
                    git.branchCreate().setName(sanitized).call()
                    git.checkout().setName(sanitized).call()
                    "Created and switched to new branch '$sanitized'."
                }
            } catch (e: CheckoutConflictException) {
                throw IllegalStateException(
                    "Checkout blocked by uncommitted changes in: " +
                        e.conflictingPaths.joinToString(", ") +
                        ". Commit your changes before switching branches."
                )
            }
        }
    }

    fun gitCommit(projectRoot: File, message: String, identity: GitIdentity): String {
        return open(projectRoot).use { git ->
            val repo = git.repository
            val branch = repo.branch ?: "(detached HEAD)"

            val before = git.status().call()
            if (before.isClean) {
                return@use "Nothing to commit — working tree clean on branch '$branch'."
            }

            ensureLocalIdentity(repo, identity)

            // Stage new/modified files, then stage modifications & deletions of tracked files.
            try {
                git.add().addFilepattern(".").call()
            } catch (_: NoFilepatternException) { /* nothing stageable */ }
            try {
                git.add().addFilepattern(".").setUpdate(true).call()
            } catch (_: NoFilepatternException) { /* nothing tracked yet */ }

            val staged = git.status().call()
            val stagedCount = staged.added.size + staged.changed.size + staged.removed.size
            if (stagedCount == 0) {
                return@use "Nothing to commit — no stageable changes on branch '$branch'."
            }

            val finalMessage = message.ifBlank { "Update workspace files" }
            val commit = git.commit()
                .setAuthor(identity.name, identity.email)
                .setCommitter(identity.name, identity.email)
                .setMessage(finalMessage)
                .call()
            "[$branch ${commit.id.name.take(8)}] $finalMessage ($stagedCount file(s) committed)"
        }
    }

    fun gitPush(projectRoot: File, token: String): String {
        return open(projectRoot).use { git ->
            val repo = git.repository
            val remoteUrl = repo.config.getString("remote", "origin", "url")
            if (remoteUrl.isNullOrBlank()) {
                return@use "Push not configured: this repository has no 'origin' remote. " +
                    "Add one on a desktop checkout (git remote add origin https://…) — PiashAgent does not invent remotes."
            }
            if (!remoteUrl.startsWith("https://")) {
                return@use "Push refused: only HTTPS remotes are supported by PiashAgent (origin is '$remoteUrl'). SSH remotes are not supported."
            }
            if (token.isBlank()) {
                return@use "Push not configured: no Git HTTPS token saved. Add your personal access token in Settings > AI Providers > Git Integration first."
            }
            val branch = repo.branch
                ?: throw IllegalStateException("Cannot push from a detached HEAD. Check out a branch first.")
            check(repo.resolve("HEAD") != null) { "Nothing to push — branch '$branch' has no commits yet." }

            val results = try {
                git.push()
                    .setRemote("origin")
                    .setRefSpecs(listOf(RefSpec("refs/heads/$branch:refs/heads/$branch")))
                    .setCredentialsProvider(UsernamePasswordCredentialsProvider(token, ""))
                    .setTimeout(NETWORK_TIMEOUT_SECONDS)
                    .call()
            } catch (e: TransportException) {
                throw IllegalStateException("Push failed (network/auth): ${sanitize(e.message ?: "transport error", token)}")
            }

            val updates = results.flatMap { it.remoteUpdates }
            val failures = updates.filter {
                it.status != RemoteRefUpdate.Status.OK && it.status != RemoteRefUpdate.Status.UP_TO_DATE
            }
            if (failures.isEmpty()) {
                val host = remoteUrl.removePrefix("https://").substringBefore("/")
                "Pushed branch '$branch' to origin ($host). ${updates.joinToString("; ") { "${it.remoteName} ${it.status}" }}"
            } else {
                throw IllegalStateException(
                    "Push rejected: " + failures.joinToString("; ") {
                        "${it.remoteName} ${it.status}${it.message?.let { m -> " — ${sanitize(m, token)}" } ?: ""}"
                    }
                )
            }
        }
    }

    fun gitPull(projectRoot: File, token: String): String {
        return open(projectRoot).use { git ->
            val repo = git.repository
            val remoteUrl = repo.config.getString("remote", "origin", "url")
            if (remoteUrl.isNullOrBlank()) {
                return@use "Pull not configured: this repository has no 'origin' remote. " +
                    "Add one on a desktop checkout (git remote add origin https://…) — PiashAgent does not invent remotes."
            }
            if (!remoteUrl.startsWith("https://")) {
                return@use "Pull refused: only HTTPS remotes are supported by PiashAgent (origin is '$remoteUrl'). SSH remotes are not supported."
            }
            if (token.isBlank()) {
                return@use "Pull not configured: no Git HTTPS token saved. Add your personal access token in Settings > AI Providers > Git Integration first."
            }
            val branch = repo.branch
                ?: throw IllegalStateException("Cannot pull into a detached HEAD. Check out a branch first.")

            ensureLocalIdentity(repo, GitIdentity.DEFAULT)

            val result = try {
                git.pull()
                    .setRemote("origin")
                    .setRemoteBranchName(branch)
                    .setCredentialsProvider(UsernamePasswordCredentialsProvider(token, ""))
                    .setTimeout(NETWORK_TIMEOUT_SECONDS)
                    .call()
            } catch (e: TransportException) {
                throw IllegalStateException("Pull failed (network/auth): ${sanitize(e.message ?: "transport error", token)}")
            }

            val mergeStatus = result.mergeResult?.mergeStatus
            when {
                result.isSuccessful && mergeStatus == MergeResult.MergeStatus.ALREADY_UP_TO_DATE ->
                    "Already up to date — branch '$branch' matches origin/$branch."
                result.isSuccessful ->
                    "Pulled origin/$branch into '$branch': ${mergeStatus?.toString() ?: "success"}."
                mergeStatus == MergeResult.MergeStatus.CONFLICTING -> {
                    val conflicts = runCatching { git.status().call().conflicting.sorted() }
                        .getOrDefault(emptyList())
                    throw IllegalStateException(
                        "Pull produced merge conflicts in: ${conflicts.joinToString(", ").ifBlank { "(unknown files)" }}. " +
                            "Resolve the conflict markers in those files, then commit."
                    )
                }
                else ->
                    throw IllegalStateException("Pull did not complete (merge status: ${mergeStatus?.toString() ?: "unknown"}). No fake success is reported — check the remote and your token.")
            }
        }
    }

    /**
     * Merge commits (e.g. from pull) take their committer identity from the
     * repository config. Seed user.name/user.email from the configured
     * identity when the repo has none, so merges never fall back to a
     * meaningless system identity.
     */
    private fun ensureLocalIdentity(repo: Repository, identity: GitIdentity) {
        val config = repo.config
        var dirty = false
        if (config.getString("user", null, "name").isNullOrBlank()) {
            config.setString("user", null, "name", identity.name)
            dirty = true
        }
        if (config.getString("user", null, "email").isNullOrBlank()) {
            config.setString("user", null, "email", identity.email)
            dirty = true
        }
        if (dirty) config.save()
    }

    private fun sanitize(text: String, token: String): String =
        if (token.isBlank()) text else text.replace(token, "***")

    companion object {
        const val NOT_A_REPO: String =
            "Not a Git repository — this project folder has no .git directory. " +
                "Use git_init to initialize real Git here. " +
                "(Any legacy .piash_git snapshot data is left untouched on disk and is no longer used.)"

        private const val MAX_DIFF_CHARS = 12_000
        private const val NETWORK_TIMEOUT_SECONDS = 90
    }
}
