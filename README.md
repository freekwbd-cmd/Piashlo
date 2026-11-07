# Piashlo

An open-source AI coding agent that runs **entirely on an Android phone** — no PC, no cloud IDE.

## What it is

Desktop AI coding tools assume you own a computer. In countries like Bangladesh, many developers' only computer is their phone. Piashlo brings a real agentic coding workflow to that phone: describe what you want to build, and the agent reads, writes and edits real project files, works with Git, and searches the web — all on-device.

You bring your own API key from any OpenAI-compatible provider (including free tiers such as Google AI Studio). Your keys stay on your phone and are never exported.

2. **Modular AI Provider Gateway (`providers/AiProviderGateway.kt`)**:
   - **Google Gemini (`gemini-2.5-flash`, `gemini-2.5-flash-lite`, `gemini-2.0-flash`)**: With the user's own AI Studio API key via Google's OpenAI-compatible endpoint. A Firebase AI Logic path (`gemini-2.5-pro`) is also present for builds that ship a real Firebase configuration.
   - **Anthropic Claude**, **OpenAI**, **DeepSeek**, **OpenRouter**, **Ollama (LAN)**, and **OpenAI-Compatible Endpoints**: User-configurable via AES-256-GCM **Android Keystore** credential encryption (`SecureKeyVault.kt`).
   - Per-agent role model selection, live connection testing, token estimation, and USD session cost tracking.

- **Real project work** — create, read and edit files in real projects through a chat-based agent
- **Real Git via JGit** — clone, branch, commit and push without leaving the app
- **Multi-agent roles** — five specialised roles (planner, coder, reviewer, tester and more) that divide the work
- **Built-in web search** — the agent can look things up while it works
- **Any OpenAI-compatible provider** — custom base URL, API key and model; fetch the model list, enter a model ID manually, and test the connection from Settings
- **Backup & Restore** — export your setup and restore it later; API keys are never included in exports
- **Built for free tiers** — designed from the start for developers who cannot afford a PC or paid AI plans

## Status

Active development by a sole maintainer. v2, v3 and v4 were shipped in November 2026, each built and tested on a real device (REDMAGIC 7S Pro, Android 13).

## Getting started

1. Clone this repository and open it in Android Studio, or build from the command line with the Gradle wrapper (`./gradlew assembleDebug`)
2. Install the app on an Android device
3. Open **Settings** and add your provider: base URL, API key and model
4. Start building

## License

MIT — see [LICENSE](LICENSE).
