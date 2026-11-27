# Piashlo

An open-source AI coding agent that runs **entirely on an Android phone** — no PC, no cloud IDE.

## Why Piashlo exists

Desktop AI coding tools assume you own a computer. In countries like Bangladesh, many developers' only computer is their phone. Piashlo fills that gap: a full agentic coding workflow that lives on the phone itself — real project files, real Git, real web search, and a multi-agent pipeline — inspired by Claude Desktop, Claude Code, and modern multi-agent IDE tools.

You bring your own API key from any OpenAI-compatible provider, including free tiers such as Google AI Studio. Keys are stored on-device with Android Keystore encryption and are never exported. Piashlo is built from the start for developers who cannot afford a PC or paid AI plans.

It operates 100% natively within the Android application sandbox — **zero Termux, zero Proot, zero Chroot, and zero Root dependencies**. (Formerly developed under the name PiashAgent.)

## Status

Active development by a sole maintainer. Current release: **v1.3.1** (versionCode 5). v2, v3 and v4 milestones were shipped in November 2026, each built and tested on a real device (REDMAGIC 7S Pro, Android 13). See `AUDIT-REPORT.md` for per-area verification notes.

---

## Core Architecture & Capabilities

1. **Pure AMOLED Black Workspace (`#000000`)**:
   - Claude Desktop-inspired interface built with Jetpack Compose and Material 3.
   - Bundled local Google Fonts (`Space Grotesk`, `Inter`, `JetBrains Mono`).
   - Optional Light Mode and 5 customizable accent themes (`Cyber Cyan`, `Neural Violet`, `Matrix Emerald`, `Claude Amber`, `Crimson Pulse`).
   - Adaptive responsive layout (`NavigationBar` on handhelds, `NavigationRail` on tablets/foldables).

2. **Modular AI Provider Gateway (`providers/AiProviderGateway.kt`)**:
   - **Google Gemini (`gemini-2.5-flash`, `gemini-2.5-flash-lite`, `gemini-2.0-flash`)**: With the user's own AI Studio API key via Google's OpenAI-compatible endpoint. A Firebase AI Logic path (`gemini-2.5-pro`) is also present for builds that ship a real Firebase configuration.
   - **Anthropic Claude**, **OpenAI**, **DeepSeek**, **OpenRouter**, **Ollama (LAN)**, and **OpenAI-Compatible Endpoints**: User-configurable via AES-256-GCM **Android Keystore** credential encryption (`SecureKeyVault.kt`).
   - Live model fetch from the provider, free-form model ID entry, per-agent role model selection, live connection testing, token estimation, and USD session cost tracking.

3. **Genuine Iterative Agent Engine & Multi-Agent Orchestrator (`agent/AgentOrchestrator.kt`)**:
   - Full Agent Loop: `User Request → Context Collection → Planning → Tool Selection → Permission Check → Tool Execution → Result Observation → Next Action → Verification → Final Streaming Response`.
   - **Multi-Agent System**: Coordinates **Main**, **Planner**, **Research**, **Coding**, **Review**, and **Testing** agents with a concurrent file-lock conflict manager (`ConcurrentHashMap<String, AgentRole>`).

4. **26 Native Android Workspace Tools (`tools/ToolRegistry.kt`)**:
   - **File Tools**: `read_file`, `create_file`, `edit_file`, `delete_file`, `list_directory`, `search_files`, `search_code`, `find_references`, `rename_file`, `move_file`, `create_folder`.
   - **Code Tools**: `code_analysis`, `syntax_diagnostics`, `generate_diff`, `apply_patch`, `code_review`.
   - **Project Tools**: `project_inspect`, `project_init`, `dependency_inspect`, `run_task`.
   - **Git VCS Tools**: `git_status`, `git_diff`, `git_log`, `git_branch`, `git_commit` backed by `NativeWorkspaceEngine` (real Git via JGit).
   - **Web & Docs Tools**: `web_search`, `fetch_webpage`, `docs_lookup`.
   - **Android Tools**: `clipboard_copy`, `saf_workspace_info`, plus Storage Access Framework (`OpenDocument`) file import and native Speech-to-Text voice input.

5. **Skills System (`skills/SkillsManager.kt`)**:
   - 20 Built-In Skills materialized and verified as real `SKILL.md` files on disk (`filesDir/skills/<id>/SKILL.md`), plus custom `SKILL.md` import, sanitization, export, and toggle controls.

6. **Model Context Protocol (MCP) Client (`mcp/McpClientManager.kt`)**:
   - JSON-RPC 2.0 MCP client supporting `initialize`, `tools/list`, `resources/list`, `prompts/list` and `tools/call`, plus a built-in Android Workspace Loopback MCP Server (`mcp://android-local/workspace`) and explicit trust/permission gating.

7. **Claude Code-Style Slash Commands (`agent/SlashCommandProcessor.kt`)**:
   - `/help`, `/model`, `/provider`, `/skills`, `/agents`, `/plan`, `/compact`, `/cost`, `/session`, `/project`, `/permissions`, `/mcp`, `/memory`, `/review`, `/test`, `/export`, `/clear`.

8. **Backup & Restore**:
   - Storage Access Framework zip backup/restore of your setup. API keys are never included in exports.

---

## Build & Verification Instructions

- **Compile & Assemble Debug APK**:
  ```bash
  gradle assembleDebug
  ```
- **On-device build** (Kali NetHunter chroot, no PC):
  ```bash
  bash build.sh
  ```
- **Run Unit & Robolectric Tests**:
  ```bash
  gradle :app:testDebugUnitTest
  ```

## Getting started

1. Build and install the app on an Android device
2. Open **Settings** and add your provider: base URL, API key and model (or use **Fetch models** and pick from the list)
3. Run the built-in connection **Test**
4. Start building

## License

MIT — see [LICENSE](LICENSE).
