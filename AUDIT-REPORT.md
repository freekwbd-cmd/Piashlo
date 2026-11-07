# PiashAgent (Piashlo) — Audit Report & Fix Record

Date: 2026-11-07 · Auditor: Muse (adopting the repo as the main PiashAgent line)
Base: `freekwbd-cmd/Piashlo` @ 8eb2d05 → fixes committed as 1bf6225
Verdict scale: **REAL** = working implementation · **PARTIAL** = works, with a named limitation · **UI-ONLY** = presentation without backing logic.

---

## 1. Per-area audit

### AI Provider Gateway — REAL (one path broken by design, now fenced)
`providers/AiProviderGateway.kt`
- Anthropic (`POST /v1/messages`, `x-api-key`), OpenAI / DeepSeek / OpenRouter / OpenAI-compatible (`POST /chat/completions`, Bearer), Ollama (`POST /api/chat`) are genuine OkHttp implementations with per-provider keys/endpoints from the Keystore vault, 30–60s timeouts, and human-readable "key not configured" errors.
- **Google Gemini via Firebase AI Logic was the broken default**: every role and the main model defaulted to it, and on any sideloaded/self-built install it dies with "Firebase App Check token is invalid" (App Check attestation cannot pass outside the Play/AI-Studio distribution, and this repo ships no `google-services.json`). Fixed — see §2.
- Note: non-Gemini "streaming" is progressive chunked emission of a unary response (except Gemini, which truly streams). Honest limitation, not fake — output is real provider text.

### Agent loop & multi-agent orchestrator — REAL / PARTIAL
`agent/AgentOrchestrator.kt`
- `executeAgentLoop`: REAL iterative loop — context collection (workspace walk, skills, memory, history) → streamed model call → `<tool_call>{json}</tool_call>` extraction → permission gate (`CompletableDeferred` + approval dialog, DENY/ASK/AUTO policies) → real tool execution → results fed back into the next iteration → token/cost accounting → persisted transcript.
- `runMultiAgentOrchestration`: PARTIAL — Research (real `project_inspect` tool) → Planner (one real LLM call whose single response is sectioned as Planner/Coding/Review output) → Coding (real tool execution with a real file-lock conflict guard) → "Review/Testing" run local diagnostics tools; the Review and Testing *roles* do not make independent LLM calls. The dashboard statuses for those two roles are choreography around real local checks. It works, but it is a pipeline with one synthesis call, not six independent agents.

### Tool registry (30 tools) — REAL, with three PARTIAL exceptions
`tools/ToolRegistry.kt` + `execution/NativeWorkspaceEngine.kt`. Every execution writes a Room audit record.
- **File tools (11)** — REAL: read/create/edit/delete/list/search/search_code/find_references/rename/move/create_folder, all behind `SecureKeyVault.resolveSafeProjectFile` canonical-path sandbox checks; create/edit/delete produce real unified diffs.
- **Code tools (5)** — PARTIAL: `generate_diff`/`apply_patch` real (positional line diff, not LCS); `syntax_diagnostics` is bracket-balance + JSON-parse heuristics, not a compiler; `code_analysis` is regex LOC/type/function counting; `code_review` = diagnostics + diff concatenation. Useful, shallow.
- **Project tools (4)** — REAL: inspect/init (writes real kotlin/python/react starter templates)/dependency_inspect (reads real manifests). `run_task` — PARTIAL by honest design: a fixed built-in command interpreter (`status/diff/log/commit/branch/ls/cat/verify/analyze/test/eval/env`) in the sandbox; it refuses shell/apt/su outright with an explanation. It is NOT arbitrary code execution, and the app says so.
- **Git tools (5)** — PARTIAL, and the naming oversells: this is a **home-grown snapshot VCS** in `.piash_git/` (JSON HEAD snapshot + commit log). Status/diff/log/commit genuinely work against snapshots — but it is **not Git**: no `.git` interop, no remote push/pull, and branch switching changes only a label (file contents are not per-branch). Do not rely on it for real Git workflows.
- **Web tools (3)** — PARTIAL: `fetch_webpage` REAL (HTTP fetch + tag stripping). `web_search` is a Wikipedia summary lookup with citation, not a general search engine. `docs_lookup` returns a canned static text block — the only genuinely canned tool.
- **Android tools (2)** — REAL (system clipboard; sandbox storage metrics).

### Skills system — REAL
`skills/SkillsManager.kt` — exactly the 20 specified built-in skills, each materialized as a real `filesDir/skills/<id>/SKILL.md` file + Room entity; enabled skills' instructions are injected into the agent system prompt; SKILL.md import parses frontmatter, writes the file, and regex-sanitizes known instruction-override patterns; toggle/delete act on real files (toggle re-materializes a missing file before claiming enabled).

### MCP client — REAL (HTTP transport)
`mcp/McpClientManager.kt` — genuine JSON-RPC 2.0 over HTTP: `initialize`, `tools/list`, `resources/list`, `prompts/list`, `tools/call`, with trust gating (untrusted servers cannot invoke tools). The built-in "loopback server" is a local in-app responder with 3 real local tools (workspace summary, device telemetry, JSON validation) — functional, but it is an in-process simulation, not a separate server process. No stdio/SSE transports (expected on Android).

### Code editor — REAL (basic)
`ui/screens/ProjectAndEditorScreens.kt` — multi-tab `BasicTextField` editor bound to `viewModel.updateActiveEditorContent`, with file open/save via the ViewModel, find & replace fields, and diff preview components (`ui/components/MarkdownAndDiffComponents.kt`). Plain-text editing only: no syntax highlighting engine. REAL as a text editor; PARTIAL against the spec's highlighting ambition.

### Memory (3 levels) — REAL
`data/local/Entities.kt`, `PiashDao.kt`, `PiashDatabase.kt` — Room tables for projects, conversations, messages, memories (level + scope), skills, MCP servers, and audit logs. Conversation memory auto-written per turn; project/user levels editable in Settings; memory screen + clear controls wired to real DAO deletes. The ViewModel actively refuses to store secrets in memory ("Never store API keys… Use the Android Keystore Vault").

### Permissions & audit — REAL
Per-tool policy overrides (AUTO_ALLOW / ASK_APPROVAL / DENY) persisted in DataStore (`policy_<tool>` keys), enforced in the orchestrator before execution, with an approval dialog showing a pre-execution diff for file mutations; every tool run (allowed/denied/failed) lands in the Room audit log shown in Settings.

### Credential storage — REAL, one caveat
`security/SecureKeyVault.kt` — AES-256-GCM via Android Keystore (`PiashAgentMasterKeyAlias_v1`), ciphertext in private SharedPreferences, masked display. Caveat: if the Keystore throws (only seen under Robolectric/JVM tests), it falls back to Base64 storage prefixed `FALLBACK:` — on a real device the Keystore path is used, but the fallback means "Keystore-encrypted" is not unconditional.

### Misleading items found (honest list)
1. **Fake Gemini model names**: `gemini-3.8-flash`, `gemini-3.5-flash-lite`, `gemini-4-argon` in `ModelCatalog` (and used in `/model` help text) do not exist as Google models. They only ever "worked" because the AI Studio backend mapped them. Left in the catalog (the Firebase provider is preserved), but no default points at them anymore.
2. **"Git" naming** — see above: snapshot VCS, not Git.
3. `SecureKeyVault.hasApiKey(GOOGLE_GEMINI)` hardcodes `true` ("provisioned"), so Settings always showed Gemini as ready even while every call failed. The gateway now fails with guidance, so the Test Connection button tells the truth even though the badge logic is unchanged.
4. The reCAPTCHA **site key** in `res/values/firebase_applet_config.xml` (`6Lc1…UaTPD6Sj`) is a public-by-design App Check site key, not a secret.

### Security scan — clean
Pattern scan of the full tree (excluding `.git`) for `sk-…`, `AIza…`, `ghp_…`, PEM blocks, and inline key assignments: **no committed API keys or tokens**. `.env.example` contains comments only; `.env` and `debug.keystore` are gitignored and absent. Nothing had to be removed.

---

## 2. The Firebase fix (commit 1bf6225)

Problem: fresh installs defaulted to Firebase Gemini for the main model and **all six** agent roles; on this phone every call failed with a raw App Check error and the in-chat error hint even advised "switch to Google Gemini 3.8 Flash".

Changes (surgical — 5 files, +64/−14):
1. `data/local/UserPreferencesStore.kt` — fresh-install default model `gemini-3.8-flash` → **`deepseek-chat`** (both the state default and the DataStore fallback).
2. `domain/model/AgentModels.kt` — all six `AgentRole.defaultModelId` → `deepseek-chat` (real model, one key covers every role; change per-role in Settings anytime).
3. `providers/AiProviderGateway.kt` —
   - Key-based providers (OpenAI, DeepSeek, OpenRouter, Anthropic, OpenAI-compatible, Ollama) **never touch any Firebase code** — this was already true structurally and remains so.
   - `requireFirebaseReady()` fail-fast before any Gemini call when no Firebase app is configured.
   - `mapGeminiError()` in the stream, unary, and connection-test paths: App Check / attestation / not-initialized failures become one clear message — *"Google Gemini via Firebase is unavailable in this build… PiashAgent works fully with your own provider key instead — open Settings > AI Providers, save a key…, then select that provider's model"* — never a raw "App Check token is invalid" dead-end.
   - The Firebase Gemini provider itself is **kept** for anyone with a properly configured Firebase build.
4. `ui/PiashAgentViewModel.kt` — agent-error hint no longer recommends switching to Gemini.
5. `app/build.gradle.kts` — versionCode 1 → **2**, versionName 1.0 → **1.1**.

Resulting first-run behavior: the app opens fully with every screen browsable; the default model is DeepSeek; sending a chat before adding a key returns the gateway's existing clear "DeepSeek API key is not configured. Open Settings > AI Providers…" message (banner + in-chat), not a crash or an App Check string.

**google-services.json**: none is committed and none was added. The project already handles its absence cleanly — `googleServices { missingGoogleServicesStrategy = WARN }` in `app/build.gradle.kts` plus `googleServices.missing.passthrough=true` in `gradle.properties` — so Gradle builds pass and Firebase is simply unconfigured at runtime, which the gateway now handles gracefully. (Chosen over shipping a fake placeholder json: a placeholder would make `FirebaseApp.initializeApp` succeed against a nonexistent project and produce *more* confusing network errors.)

**Install note**: our chroot build signs with the auto-generated standard debug key; Gemini's AI Studio build used a different key. Android therefore refuses an in-place update — **uninstall the Gemini-built PiashAgent once, then install this build.** DataStore/Room data does not carry over (expected: provider keys must be re-entered once, in Settings).

---

## 3. Build package

`build.sh` at the repo/zip root adapts the proven PiashAgent on-device script to this project's toolchain:
- Temurin JDK 17 (aarch64) → Gradle **9.3.1** (matches the wrapper; the repo ships no `gradle-wrapper.jar`, so the standalone distribution is used) → Android SDK via sdkmanager: **platforms;android-36.1** (compileSdk 36 minorApiLevel 1) + **build-tools;36.0.0**, licenses pre-accepted, android-36 fallback attempt.
- **ARM64 aapt2 step copied faithfully** from the proven template: Commit451 ARM64 build-tools tarball → `-Pandroid.aapt2FromMavenOverride=<arm64 aapt2>` (mandatory — AGP's bundled aapt2 is x86_64 and dies on this phone).
- Generates the gitignored `debug.keystore` (standard Android debug key) that the project's debug signing config requires.
- Runs `assembleDebug`, copies the APK to `/sdcard/Download/PiashAgent.apk`, prints SUCCESS/FAILURE with the log tail.

Run in the NetHunter chroot: `unzip` the package, then `bash build.sh`. First run downloads ~1–1.5 GB of toolchain/SDK/dependencies; later runs reuse `~/.piashagent-build-tools` and the Gradle cache.

## 5. Phase 1 — foundation cleanup (2026-11-07, this round)

Three items from the post-adoption roadmap. This section supersedes misleading-items
#1 and #3 in §1: both are now fixed, not just fenced.

### Item 4 — Fabricated model names removed; provider readiness is honest

- `domain/model/AgentModels.kt` —
  - The three invented Firebase model IDs (`gemini-3.8-flash`, `gemini-3.5-flash-lite`,
    `gemini-4-argon`) are **gone**. In their place:
    - New provider type **`GOOGLE_GEMINI_API`** ("Google Gemini (API Key)"):
      key-based, routed through Google's OpenAI-compatible endpoint
      (`https://generativelanguage.googleapis.com/v1beta/openai`) with the user's
      own AI Studio key — the Gemini path that actually works on self-built installs.
      Models: **`gemini-2.5-flash`**, **`gemini-2.5-flash-lite`**, **`gemini-2.0-flash`** (all real).
    - One Firebase-path entry remains so the preserved Firebase provider stays
      selectable/testable: **`gemini-2.5-pro`** (real) under `GOOGLE_GEMINI`.
  - Anthropic updated to current real IDs: **`claude-sonnet-4-5`**, **`claude-haiku-4-5`**
    (replacing `claude-sonnet-4-20250514`, `claude-3-5-haiku-latest`).
  - OpenAI updated to the well-known flagships: **`gpt-4o`**, **`gpt-4o-mini`**
    (replacing `gpt-4.1`, `o3-mini`). DeepSeek (`deepseek-chat` / `deepseek-reasoner`)
    was already real. OpenRouter's free-form entry left untouched, per plan.
  - `ModelCatalog.findById` fallback: unknown/legacy ids now resolve to
    `deepseek-chat` (the working key-based default) instead of `models.first()`,
    so stale model ids stored by older builds can no longer land on a Firebase model.
- `security/SecureKeyVault.kt` — `hasApiKey(GOOGLE_GEMINI)` no longer hardcodes
  `true`. It now returns `isFirebaseConfigured()`: whether a Firebase app actually
  initialized in this build (`FirebaseApp.getApps(...)` non-empty). In this
  google-services-less build that is `false`, so Settings tells the truth.
  Settings' Gemini status line now reads "Configured in this build (Firebase AI
  Logic)" or "Not configured in this build — use “Google Gemini (API Key)”…"
  instead of the blanket "Provisioned via Firebase AI Logic & App Check".
- `providers/AiProviderGateway.kt` — `GOOGLE_GEMINI_API` added to the
  OpenAI-compatible branch of `streamCompletion` (the unary path already fell
  through to it); `getGeminiModel` fallback renamed to `gemini-2.5-flash`; the
  "…or switch to Google Gemini" hints in the key-missing errors replaced with
  honest "select a model from a provider you have configured" guidance.
- Stale fake-id references swept everywhere else: entity defaults
  (`ConversationEntity.modelId`, `MessageEntity.modelUsed` → `deepseek-chat`,
  provider default → `DEEPSEEK`), `/model` help text and the three slash-command
  fallbacks, the first-run welcome message (it advertised "Google Gemini 3.8
  Flash via Firebase AI Logic" as the engine; it now names the DeepSeek default
  and the configurable providers), README §2, and the unit tests
  (`/model gemini-2.5-flash`, `findById("gemini-2.5-flash")`).

### Item 5 — Package rename `com.example` → `com.piash.agent`

- `app/build.gradle.kts`: `namespace` and `applicationId` are now
  **`com.piash.agent`** (applicationId was `com.aistudio.piashagent.kxmpzq`).
- Source trees moved with `git mv`: `app/src/{main,test,androidTest}/java/com/example/`
  → `com/piash/agent/`; every `package`/`import`/fully-qualified reference
  (including `com.example.R`, `com.example.BuildConfig`, inline qualified names
  in the orchestrator and workspace engine, and both test classes) rewritten.
  Post-rename grep for `com.example` / `com.aistudio` across the whole tree:
  **zero hits** (this report's history sections are the only place the old name
  is still mentioned, as history). Manifest activity is relative (`.MainActivity`)
  and the visible app name "PiashAgent" is unchanged.
- Consequence, expected and accepted: the app now installs as a **new app**.
  The user already had to uninstall the AI Studio build once (different signing
  key, §2), so no additional data is lost — provider keys still need one
  re-entry in Settings, exactly as before. Room DB name, DataStore name, and
  vault prefs name were deliberately left unchanged.

### Item 7 — Backup / Restore (SAF .zip)

- New `data/BackupManager.kt` + ViewModel actions `exportBackupToUri` /
  `importBackupFromUri`, wired in Settings → "Theme & Costs" → Usage card via
  `ActivityResultContracts.CreateDocument("application/zip")` /
  `OpenDocument`. The old clipboard-only "Export Workspace Backup JSON"
  (projects + memories, no restore) was removed in favor of this.
- **Export** writes `piashagent-backup.zip` containing: `backup.json` manifest,
  `data/conversations.json` + `data/messages.json` (full Room export),
  `data/projects.json` (project metadata), `data/memories.json`,
  `data/skills.json` (skill entities), the on-disk `skills/<id>/SKILL.md`
  files, and `data/settings.json` (theme/accent, selected + per-role models,
  agent limits, per-tool permission policies, and custom provider endpoint
  URLs). **API keys are never exported** — keys exist only in the Keystore
  vault, which the backup code never reads; the UI caption states this, and
  the restore summary reminds the user to re-enter keys.
- **Import validates before it mutates**: the whole archive is read and every
  JSON section parsed first (manifest `app`/`formatVersion` check, structural
  parse of all sections, skill paths restricted to `skills/<id>/SKILL.md`
  with a traversal-safe id, per-entry/total size caps). Any failure aborts
  with nothing applied and an honest error banner. On success it upserts
  projects/conversations/messages/memories, rewrites skill files under the
  current `filesDir` (entity `filePath` recomputed — absolute paths from
  another install are never trusted), and reapplies settings + endpoints
  through the existing `UserPreferencesStore` / vault setters. Success and
  failure are both reported via the existing banner system with real counts.
- Settings' About card no longer hardcodes a stale "v1.0.0"; it shows
  `BuildConfig.VERSION_NAME`.

### Version & packaging

- versionCode **2 → 3**, versionName **1.1 → "1.2"**.
- `build.sh` is unchanged (the proven script: JDK 17 → Gradle 9.3.1 → SDK 36.1,
  ARM64 aapt2 override, APK → `/sdcard/Download/PiashAgent.apk`).
- New package: `piashlo-v2-build.zip` (project + `build.sh` at root).

### Verification status for Phase 1

Verified statically here: full-tree greps (`com.example`, `com.aistudio`,
removed fake ids incl. tests/README), package-vs-directory consistency for
every Kotlin file, import resolution for all new/changed code by inspection,
exhaustive-`when` sweep over `ProviderType` (the new enum entry is routed in
both gateway paths), null-safety review of the backup parser (parse-then-apply
ordering), `bash -n build.sh`, and zip integrity (`unzip -t`).
**Not verified here**: compilation and runtime behavior — Gradle still cannot
run in this sandbox (loopback block), so the chroot build remains the compile
test, and the first device run should exercise: Settings provider badges
(Gemini Firebase = "Not configured", Gemini API Key accepts a key and its
Test Connection), a chat on `gemini-2.5-flash` with an AI Studio key, backup
export → uninstall/reinstall → import round-trip.

---

## 4. Verification — what was and was not checked

Verified here (static):
- Full source read of the provider gateway, orchestrator, tool registry, workspace engine, skills, MCP, vault, preferences, ViewModel error paths, MainActivity wiring.
- All edits re-read after application; imports (`FirebaseApp`), null-safety, and Compose/Flow usage checked; no TODO/placeholder introduced; `bash -n build.sh` passes; zip integrity (`unzip -t`) passes.
- Secrets pattern scan: clean.

NOT verified here (only the device build can confirm):
- **Compilation.** Gradle cannot run in this sandbox (its daemon needs loopback sockets the sandbox blocks), so the chroot build is the real compile test. Changes were kept minimal and idiomatic to protect this.
- Runtime behavior of the new defaults and error mapping on the phone (first chat with a DeepSeek/OpenAI key, Gemini test-connection message).
- sdkmanager availability of the exact `platforms;android-36.1` package in the chroot, and AGP 9.1.1's acceptance of the ARM64 aapt2 override — both follow the previously proven pattern, but if the build log shows otherwise, send the log back and the script gets adjusted.

## 6. Phase 2 — the engine phase: real Git, real multi-agent, real web (2026-11-07)

versionCode 3 → 4, versionName "1.2" → "1.3". Items 1–3 of the roadmap.

### Item 1 — REAL Git via JGit (replaces the `.piash_git` snapshot VCS)

- **New `execution/GitService.kt`** — all Git operations run through JGit
  (`org.eclipse.jgit:org.eclipse.jgit:6.10.0.202406032230-r`, added to
  `gradle/libs.versions.toml`) against the project's real `.git` directory:
  `gitInit` (initial branch `main`), `gitStatus` (branch + staged / unstaged /
  untracked / conflict sections), `gitDiff` (staged = HEAD→index and unstaged =
  index→worktree as separate labeled sections, optional path filter, 12k-char
  cap), `gitLog` (hash, author `Name <email>`, date in the author's timezone,
  full message), branch list/create/checkout (CheckoutConflictException →
  human message), `gitCommit` (stages everything incl. deletions, honest
  "Nothing to commit" no-op instead of an empty commit), `gitPush` / `gitPull`.
- **Push/pull are HTTPS-only** and use `UsernamePasswordCredentialsProvider`
  with the token the user saves in Settings (see below). Missing remote,
  non-HTTPS remote, or missing token returns a clear "not configured" tool
  result — never a fake success; transport/auth failures throw with the token
  scrubbed from the message. Pull reports merge conflicts with the conflicted
  file list instead of pretending success.
- **Snapshot engine retired, data preserved.** `NativeWorkspaceEngine`'s whole
  `.piash_git` block (`vcsDir`, `initVcsIfNeeded`, JSON snapshots, `sha1Hex`,
  `loadHeadSnapshot`) is deleted; the engine now delegates to `GitService`.
  No code path reads or writes `.piash_git` anymore (remaining references are
  walk-exclusion filters + comments). Existing `.piash_git` folders on disk
  are NOT deleted. `ViewModel.refreshProjectWorkspace` no longer auto-creates
  a VCS store — the Git tab reports "Not a Git repository…" until the user
  inits one. Directory walks everywhere (engine, ToolRegistry, ViewModel,
  orchestrator, MCP) now also exclude `.git`.
- **Tools (30 → 33):** git_status/git_diff/git_log stay AUTO_ALLOW with real
  descriptions; git_branch is now ASK_APPROVAL (create/checkout mutates);
  git_commit stays ASK_APPROVAL; NEW git_init / git_push / git_pull are
  ASK_APPROVAL with explicit schema entries in the policy system. The task
  console gained `init` / `push` / `pull` (and `git` alone = status); its help
  text no longer says "snapshot". The Project > Git tab gained Init Repo /
  Push / Pull buttons, and `commitProjectChanges` / `switchOrCreateGitBranch`
  now surface failures on the error banner instead of crashing the coroutine.
  `scaffoldProjectTemplate` now does a real `git init` + initial commit and
  reports Git failure honestly.
- **Identity & token plumbing:** Settings gains `gitAuthorName` /
  `gitAuthorEmail` (DataStore, defaults `PiashAgent` / `agent@piash.local`)
  and a Git HTTPS token field. The token lives ONLY in `SecureKeyVault`
  (new `saveGitToken`/`getGitToken`, AES-GCM like provider keys), is never
  logged, and — like all keys — is excluded from Backup exports (BackupManager
  never reads the vault). The ViewModel wires
  `workspaceEngine.gitIdentityProvider` / `gitTokenProvider` so the engine
  stays Android-free. A repo with no configured user.name/email gets the
  Settings identity written into its local config (needed so pull can create
  merge commits).

**JGit/Android caveats (explicit choices):**
- Version pinned to **6.10.0** (not 7.x): 6.10 targets Java 8/11 bytecode;
  7.x requires Java 17 bytecode features riskier for this AGP/desugar setup.
  Its POM pulls JavaEWAH + slf4j-api transitively. **slf4j-api ships with NO
  binding on purpose** — JGit logging falls back to a NOP logger; nothing
  crashes at class-load. No additional Android-specific JGit modules are
  needed (JGit core is pure Java; it does not shell out to a `git` binary).
- JGit touches some `java.nio.file` paths internally; the app's minSdk is 24
  while `java.nio.file` exists from API 26. On the user's Android 13 device
  this is a non-issue; on an API 24/25 device a Git call could hit
  NoClassDefFoundError. Recorded here knowingly; not guarded.
- **VERIFIED on JVM:** `GitService.kt` was compiled here against the real
  JGit 6.10.0 jar (kotlinc + JDK 17) and exercised end-to-end — init, status
  sections, commit with identity, staged + unstaged diff, path-filtered diff,
  log with author/date, branch create/switch, clean-tree no-op, and the
  honest push/pull "not configured" results all pass. Three real API bugs
  were caught and fixed by this test (DirCacheIterator package/ctor,
  CheckoutConflictException.conflictingPaths, and DiffCommand.setOutputStream
  being required for worktree diffs). **Push/pull against a real remote
  remain UNVERIFIED** — the first real test is the user's own GitHub repo
  with their PAT: JGit's smart-HTTP + token-as-username form is standard,
  but if GitHub answers 401, the fallback is token-as-password
  (`UsernamePasswordCredentialsProvider("", token)`); send the error back
  and it gets flipped.

### Item 2 — REAL multi-agent orchestration

`AgentOrchestrator.runMultiAgentOrchestration` was rewritten (the old version
made ONE synthesis call and faked Review/Testing with local checks). Now, in
pipeline order **Planner → Research → Coding → Review → Testing**, each role
makes its **own** `AiProviderGateway.streamCompletion` call with that role's
Settings-configured model and a role-specific system prompt:

- **Planner** — plan only, no tools; output feeds Research and Coding.
- **Research** — bounded loop (≤2 model calls, ≤4 tools per call) restricted
  to a READ-ONLY tool allowlist (file reads/search, code analysis,
  git status/diff/log, web_search, fetch_webpage, docs_lookup, …) executed
  through the existing permission gate; non-read-only requests are ignored
  and logged. Produces a findings brief for Coding.
- **Coding** — bounded tool loop over the full engine with existing
  permission gates + file-lock conflict manager; its context is
  goal + plan + research brief; reserves budget for Review/Testing once it
  has made changes.
- **Review** — own call over goal + plan + coding summary + the actual
  unified diffs (capped), returns a severity-listed critique.
- **Testing** — runs the real local `syntax_diagnostics` first, then its own
  call interprets the output and must end with `VERDICT: PASS / PASS WITH
  WARNINGS / FAIL`. Local results are shown raw whenever interpretation is
  skipped.

Guardrails: the Settings **max-iterations value is the TOTAL model-call
budget** across all roles (new `maxIterations` parameter; the ViewModel now
passes it); `ensureActive()` checkpoints between roles so Stop halts the
pipeline; a role whose provider is not configured (new
`AiProviderGateway.isModelConfigured`) is marked **SKIPPED** with the reason
on the dashboard and the pipeline continues where safe — except **Coding,
which is mandatory**: unconfigured Coding stops the pipeline with a clear
message, preserving Planner/Research output. Dashboard states are real:
QUEUED → RUNNING → COMPLETED / ERROR / SKIPPED (Agents screen badge colors
extended; subtitle corrected to the real order), and COMPLETED summaries
carry `model • tokens • $cost` per role from gateway token/cost estimates.
Single-agent mode (`executeAgentLoop`) is untouched except its workspace
walk also excludes `.git`.

### Item 3 — Real web search + docs (canned content deleted)

- **`web_search`** — Wikipedia-summary hack replaced. Priority: **Tavily**
  key → **Brave Search** key → **keyless DuckDuckGo** HTML endpoint
  (`html.duckduckgo.com/html/`, browser User-Agent, redirect-wrapper `uddg=`
  URLs decoded). Optional Tavily/Brave keys are new Settings fields stored in
  `SecureKeyVault` (`saveSearchApiKey`/`getSearchApiKey`). Every result is
  returned as title + **source URL** + snippet with the provider labeled.
  DuckDuckGo bot-check/rate-limit (HTTP error or zero parseable results)
  throws an honest failure advising a free Tavily/Brave key — never disguised
  as results.
- **`fetch_webpage`** — verified real (OkHttp GET + script/style strip +
  tag strip); upgraded with `<title>` extraction, HTML-entity decoding, and
  a 3,500-char cap.
- **`docs_lookup`** — the canned static text is **deleted**. It now searches
  restricted to official docs domains (`developer.android.com`,
  `kotlinlang.org`, `docs.oracle.com`, `developer.mozilla.org` — via API
  `include_domains` / `site:` clauses + client-side host filtering), fetches
  the top pages, and returns real excerpts **with source URLs** (bounded
  ~4,500 chars total). Any failure returns the failure text — there is no
  bundled documentation content left to fall back to.

### Verification status for Phase 2

- **GitService: compiled and behavior-tested on JVM** against the real
  JGit 6.10.0 artifacts (see Item 1) — the highest-risk new code is proven.
- Everything else: static audit only (imports, exhaustive `when`s, brace
  balance, cancellation checkpoints, JGit handle discipline — every
  Git/Repository/ObjectReader is closed via `use`/finally; file locks are
  released in `finally`). **Gradle still cannot run in this sandbox**, so
  the full app compile happens in the user's NetHunter chroot build, as
  before. Robolectric unit test for the Git flow was rewritten to the real
  API (`gitInit`-first) but likewise runs only in the chroot build.
- **UNVERIFIED until device + real usage:** push/pull against a real GitHub
  HTTPS remote with the user's PAT; DuckDuckGo keyless behavior from the
  phone's IP (datacenter/residential IPs get bot-checked more often — the
  failure path is honest either way); Tavily/Brave with real keys; a full
  five-role pipeline run with mixed configured/unconfigured providers.

## 7. Phase 2.1 hotfix — real model selection for OpenAI-compatible endpoints (2026-11-08)

versionCode 4 → 5, versionName "1.3" → "1.3.1".

**Bug (user-reported, with screenshot):** with the OpenAI-Compatible Endpoint
provider configured for `https://api.apinex.bond/v1`, Test Connection failed
with HTTP 404 *"Model 'meta-llama/Llama-3.3-70B-Instruct-Turbo' not found"*.
Root cause: `testProviderConnection` ignored the user's selection and always
probed with the FIRST catalog model of the provider — a Together preset the
user's aggregator endpoint does not serve. And the user had no way out:
model lists came only from the static catalog (nothing was ever fetched
from the endpoint) and no UI anywhere let him type a model id.

**Fix — the endpoint is now the source of truth for its own model ids:**

- **`providers/AiProviderGateway.kt`**
  - New `fetchProviderModels(provider)`: `GET {baseUrl}/models` with the
    saved key (Bearer; `x-api-key` + `anthropic-version` for Anthropic;
    Ollama uses `GET {baseUrl}/tags` with no key). Parses the OpenAI-style
    `{"data":[{"id": ...}]}` shape tolerantly (top-level `models` array,
    string entries, `name`-instead-of-`id` entries; malformed JSON and
    missing fields never crash the parser). Failures are honest: HTTP
    errors surface the endpoint's raw body (a 401 body names the key
    problem), and an empty catalog is reported as empty. Firebase Gemini
    has no HTTP catalog (`supportsModelFetch` = false) and says so.
  - `testProviderConnection(provider, selectedModelId)`: with a chosen
    model it probes with a minimal chat completion using that EXACT id —
    a wrong id comes back verbatim from the endpoint. With no model chosen
    yet, OpenAI-style providers (and Ollama) are probed with the
    lightweight `/models` call instead of a chat call against a preset;
    Anthropic / Firebase Gemini keep the catalog-default unary probe.
- **`domain/model/AgentModels.kt`** — `ModelCatalog` gains a runtime
  registry: `registerCustomModel(provider, id)` creates a spec bound to
  that provider; `lookup` / `providerOf` / `allModels` resolve catalog +
  registered models. `findById` now checks the registry before its
  unknown-id fallback, so fetched/typed ids behave exactly like catalog
  models in chat, the orchestrator's per-role resolution, `/model`, and
  `isModelConfigured`.
- **`data/local/UserPreferencesStore.kt`** — per-provider custom model id
  lists persist in DataStore (`providerCustomModels` in
  `AgentSettingsState`, `custom_models_<PROVIDER>` keys); the ViewModel
  re-registers them into `ModelCatalog` on every settings emission.
- **`ui/PiashAgentViewModel.kt`** — new `fetchProviderModels` (merges
  fetched ids into the persisted list + registry, reports the count) and
  `useCustomModel` (registers + persists + selects a typed id).
  `testProviderConnection` now passes the model the user actually chose
  for that provider (main selection first, then role assignments).
  Saving OpenAI-Compatible credentials auto-triggers one model fetch.
- **`ui/screens/SettingsAndSecurityScreen.kt`** — every non-Firebase
  provider card gains a Models section: the chosen-for-this-provider line,
  selectable chips (catalog + fetched + typed ids), a free-text Model ID
  field with **"Use typed model"**, a **"Fetch models"** button, and a
  caption stating the typed id is what Chat, roles and Test Connection use.
- **`ui/screens/ChatWorkspaceScreen.kt` / `AgentsSkillsMcpScreens.kt` /
  `agent/SlashCommandProcessor.kt`** — the Chat model menu, the per-role
  model menus and `/model` now list `ModelCatalog.allModels()` (catalog +
  custom), so fetched/typed ids are selectable for chat and every role.

**Must be confirmed on device (not verifiable here):** the chroot build
compiles; against the user's own apinex endpoint **with his key** (which
was not requested or used for this fix): "Fetch models" returns that
endpoint's real ids, saving credentials auto-populates the list, Test
Connection succeeds with a fetched/typed model selected, and a normal chat
round-trip with that model answers. If apinex's `/models` shape differs
from the OpenAI standard, the fetch error banner shows the raw response —
send it back and the parser gets adjusted.
