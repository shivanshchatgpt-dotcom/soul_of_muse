# Soul of Muse (`dev.hydra.soulofmuse`)

**HYDRA Android v2 — an end-to-end encrypted Android body for any cloud AI agent.**

Install one APK on your own Android 11+ phone, complete 3 guided screens, share a one-time QR/code with your agent (Muse, ChatGPT, Gemini, Antigravity, or any MCP-speaking client), tap **Approve** — done.

- **No Tailscale.**
- **No server you run.** No laptop, USB cable, PC, ADB, root, or Telegram bot.
- **Zero `CAMERA` permission.** The phone displays its own QR + copyable pairing code.
- **Off by default.** Control stays OFF until you turn a session ON, with a persistent notification and one-tap **KILL** switch.
- **No local LLM.** Thinking happens in the cloud agent; your phone reads, acts, and enforces all safety rules locally.

---

## 3-Step Setup (Plain Hinglish-Friendly Flow)

1. **Accessibility ON karein:** *"Isse app aapki screen dekh sakega aur tap/type kar sakega jab aap session ON karenge — band rakhne par kuch nahi karega."*
   - **Android 13+ sideloaded APK tip:** If the Accessibility toggle is greyed out, tap **App Info** inside Step 1 → **⋮** (top-right menu) → **Allow restricted settings**, then return and enable Accessibility.
2. **Notifications allow karein:** *"Isse hamesha dikhega ki agent connected hai, aur ek tap me KILL button aur Approve popup milega."*
3. **Agent pair karein:** Tap **Generate Pairing QR & Code**, share the QR or copyable code once with your agent (valid 10 minutes, single-use), verify the 6-digit SAS code on **"Agent connected"**, and tap **Approve (View-only)** or **Reject**.

Optional: enable **Soul of Muse Notifications** in Android Settings only if you want `notifications_read`. Banking/payment notifications are still dropped inside the listener.

---

## Current Status & Relay Note

- **Phase 0 (Plan & threat model):** Complete ([`docs/PLAN.md`](docs/PLAN.md)).
- **Phase 1 (Offline skeleton APK):** Complete.
- **Phase 2 (Actions + Safety Engine + `BiometricPrompt` unblock + Audit Log):** Complete.
- **Phase 3 (Outbound E2EE `wss://` + pairing + `relay/` blind relay):** Complete.
- **Phase 4 (14 MCP-style tools + RAM-only `takeScreenshot()` + notification filter):** Complete.
- **Phase 5 (Prompt-injection hardening, docs, lint, APK permission audit):** Complete.

> **Important honesty note:** Default builds ship with `SOUL_OF_MUSE_RELAY_URL=""` (unconfigured). With no relay configured, the app displays **`AGENT_UNREACHABLE`** and **fails closed** — it never drops encryption or opens a listening socket. A minimal stateless zero-knowledge blind relay lives in [`relay/relay.py`](relay/relay.py) for maintainer hosting (never on the owner's phone or laptop).

---

## Build & Test

Requirements: JDK 17/21 and Android SDK (`platforms;android-35`, `build-tools;35.0.0`).

```bash
# Run all JVM unit tests + build debug APK
./gradlew --no-daemon testDebugUnitTest assembleDebug

# Build with a maintainer-hosted blind wss:// relay baked in
./gradlew --no-daemon assembleDebug -PSOUL_OF_MUSE_RELAY_URL=wss://relay.your-domain.example

# Run Python stdlib blind relay unit tests (zero pip deps)
python3 -m unittest discover -s relay -p "test_*.py" -v

# Run Android lint
./gradlew --no-daemon lintDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

---

## Documentation

- [Plan & Threat Model](docs/PLAN.md)
- [Security Architecture & Hard Rules](docs/SECURITY.md)
- [Wire Format, Relay & 14-Tool MCP Protocol](docs/PROTOCOL.md)
- [Third-Party Licences & Notices](NOTICE.md)
