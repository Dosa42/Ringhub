Build a native Android application in **Kotlin + Jetpack Compose (Material 3)** targeting the **Samsung Galaxy S23 Ultra (`minSdk 29`, `targetSdk 35`)** named **RingHub** (`com.dosa.ringhub`).

This app is a private, unrestricted, single-owner personal control center uniting three nodes into one persistent connectivity ring:
1. **Local Node — S23 Ultra (`SM_S918B`)**: this Android device (`100.75.185.36` Tailscale, LAN Wi-Fi, USB, ADB over TCP `:5555` + TLS mDNS).
2. **PC Node — `omarchy` (Arch Linux x86_64)**:
   - Routes (ordered with automatic live failover + manual override):
     1. Tailscale: `100.106.181.1`
     2. LAN Ethernet/Wi-Fi: `192.168.1.14`
     3. USB RNDIS/CDC-ECM: `192.168.77.1`
     4. Public `ngrok` Gateway: `https://qualifier-sly-dingo.ngrok-free.dev`
   - Exposed PC Endpoints (all unauthenticated, CORS enabled):
     - **Tunnel-Hub MCP (`0.0.0.0:8766` / `ngrok: /mcp`)**: HTTP `POST /mcp` (Streamable-HTTP JSON-RPC 2.0, `Accept: application/json, text/event-stream`), `GET /health` (`ngrok: /health`).
     - **Omarchy Desktop MCP (`0.0.0.0:8765` / `ngrok: /omarchy/mcp`)**: HTTP `POST /mcp` (SSE or JSON), `GET /health` (`ngrok: /omarchy/health`).
     - **Web PTY Root Terminal (`0.0.0.0:7681` / `ngrok: /pty/`)**:
       - `GET /` (xterm.js full root terminal UI)
       - `GET /healthz` (`200 ok`)
       - `GET /api/hosts` (JSON list of SSH & Tailscale hosts)
       - `WS /ws/pty?mode=local&cols=120&rows=36` (live interactive root `/bin/bash -l` PTY)
       - `WS /ws/pty?mode=ssh&target=<host>&port=<port>&cols=120&rows=36`
     - **On-Demand PC Bridge (`0.0.0.0:8799` / `ngrok: /bridge/`)**: optional HTTP probe/link.
3. **Edge Phone Node — Galaxy A8 (`jackpotlte`, Alpine Linux `3.25.1` aarch64)**:
   - Routes (ordered with automatic live failover + manual override + indirect pivot):
     1. Tailscale: `100.119.161.87`
     2. LAN Wi-Fi: `192.168.1.47`
     3. USB CDC-ECM: `192.168.77.2`
     4. Public `ngrok` Gateway: `https://hexagon-caddie-scarf.ngrok-free.dev` (endpoint `/mcp`)
     5. **Indirect Pivot Backup**: if direct S23 → A8 fails while PC is reachable, execute A8 actions via PC's `tunnel-hub` MCP tool `tunnel_a8` (`action="sh"`, `command=...`), OR execute PC actions via A8's `a8-mcp` `pc` tool if direct S23 → PC is blocked while A8 is reachable.

---

### Core Design Rules (Strict)
1. **Zero Restrictions, Zero Auth Gates, Zero Artificial Timeouts**:
   - No command allowlists, path sandboxing, confirmation ceremony modals, or hard-coded output truncation caps on user actions.
   - Configure `OkHttpClient` with `readTimeout(0, TimeUnit.MILLISECONDS)`, `writeTimeout(0, TimeUnit.MILLISECONDS)`, and `callTimeout(0, TimeUnit.MILLISECONDS)` so long-running shell commands and large multi-hundred-MB file transfers never time out prematurely.
   - Use short parallel TCP socket / `/health` connect probes (`connectTimeout = 1500ms`) ONLY to discover which backup route (`Tailscale`, `LAN`, `USB`, `ngrok`, or `Pivot`) is currently reachable.
   - Automatically inject header `ngrok-skip-browser-warning: 1` on every HTTP request targeting any `*.ngrok*` URL so ngrok never returns an HTML interstitial.
   - Enable `android:usesCleartextTraffic="true"` in `AndroidManifest.xml` for direct LAN/Tailscale/USB HTTP & WebSocket endpoints (`192.168.*`, `100.*`).
2. **Event-Driven Updates (No Background Timer Polling Loops)**:
   - Do NOT spawn background polling `while(true) { delay(...) }` loops.
   - Refresh automatically on:
     - App launch / foreground resume (`LifecycleEventObserver`)
     - Android `ConnectivityManager.NetworkCallback` (Wi-Fi/Cellular/VPN/Tailscale network changes or link property transitions)
     - User pull-to-refresh or manual Re-probe action
     - Active streaming channels (WebSocket `/ws/pty` frames, Streamable-HTTP SSE responses, in-progress file transfer chunks).
3. **Full Customizability & Backup Failover Engine**:
   - Store all node profiles, endpoints, custom fallback order, custom SSH aliases (`omarchy`, `jackpotlte`, `s23`), and user-defined Quick Command macros in **DataStore / Room** with an Export/Import JSON backup screen.
   - Implement a `TransportRouter` class that tests all configured endpoints for `PC` and `A8` concurrently, selects the highest-priority healthy route (or user-pinned route), and seamlessly retries on the next backup route (including cross-node `A8.pc` / `PC.tunnel_a8` pivot) if a call hits an IO failure.

---

### Exact MCP JSON-RPC 2.0 & Web PTY Protocols

Implement a native Kotlin **Streamable-HTTP MCP Client** (`McpClient`) capable of talking to all 3 MCP servers (`tunnel-hub`, `omarchy`, `a8-mcp`):
- Headers:
  - `Content-Type: application/json`
  - `Accept: application/json, text/event-stream`
  - `Mcp-Session-Id: <sid>` (persist returned `Mcp-Session-Id` response header per server session if provided)
  - `ngrok-skip-browser-warning: 1`
- Handshake sequence if no active session:
  1. `POST`: `{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"ringhub-s23","version":"1.0"}}}`
  2. `POST`: `{"jsonrpc":"2.0","method":"notifications/initialized"}`
- Response parser must handle **both** plain JSON (`Content-Type: application/json`) **and** Server-Sent Events (`Content-Type: text/event-stream` where lines start with `data: {...}` — extract the last JSON payload).
- Exact known tools to expose cleanly in UI repositories:
  - **On `a8-mcp` (`:7682/mcp` or ngrok):**
    - `sh` -> `{"command": "<shell cmd>"}` (runs `/bin/sh -c` as `root` on Galaxy A8)
    - `pc` -> `{"command": "<shell cmd>"}` (runs `bash -c` as `root` on PC via A8 bridge)
    - `put` -> `{"path": "<remote path>", "data_b64": "<base64>", "append": false}` (first chunk `append=false`, subsequent chunks `append=true`)
    - `get` -> `{"path": "<remote path>", "offset": 0, "length": 524288}` (chunked base64 read; repeat incrementing `offset` until returned bytes `< length` or EOF)
  - **On `tunnel-hub` (`:8766/mcp` or `/mcp`):**
    - `tunnel_snapshot` `{}` -> returns live JSON of `services`, `ngrok`, `tailscale`, `ssh_tunnels`, `ssh_sessions`, `ssh_hosts`, `listening_ports`, `network`, `adb`, `a8`, `mcp`
    - `tunnel_service_control` `{"service": "...", "action": "start|stop|restart|status"}`
    - `tunnel_ngrok_start` `{"proto": "http|tcp", "addr": "...", "replace": false}`
    - `tunnel_ngrok_stop` `{"target": "__agent__|<name>"}`
    - `tunnel_tailscale_serve` `{"mode": "serve|funnel|off", "port": 7681}`
    - `tunnel_adb` `{"action": "status|connect|pair|tcpip|disconnect", "target": "100.75.185.36:5555", "code": "", "port": "5555"}`
    - `tunnel_a8` `{"action": "status|sh|reconcile", "command": "..."}`
    - `omarchy_mcp_status` `{}`
    - `omarchy_mcp_list_tools` `{"url": ""}`
    - `omarchy_mcp_call_tool` `{"tool": "...", "arguments": {}, "url": ""}`
  - **On `omarchy` (`:8765/mcp` or `/omarchy/mcp`):**
    - `omarchy_run` (unrestricted command runner on PC)
    - `omarchy_system_status`, `omarchy_desktop_state`, `omarchy_screenshot`, `omarchy_screen_text`, `omarchy_clipboard_read`, `omarchy_clipboard_write`, `omarchy_notify`, `omarchy_osd`, `omarchy_audio`, `omarchy_brightness`, `omarchy_media`, `omarchy_launch`, `omarchy_theme`, `omarchy_toggle`

---

### Required App Screens & Features (5 Bottom-Nav Tabs + Share Intent)

#### 1. **Ring Monitor & Health Dashboard**
- Visual **3-Node Triangle Status Card (`S23 ↔ PC ↔ A8`)**:
  - Shows active link transport badge per edge (`Tailscale` / `LAN` / `USB` / `ngrok` / `Pivot` / `Offline`), round-trip latency in ms, and one-tap route switcher dialog to force a specific transport or revert to Auto Failover.
- Live Health Breakdown Cards:
  - **S23 Ultra**: active Android network interfaces, local Tailscale/Wi-Fi IPs, wireless ADB status from PC (`tunnel_adb status`) and from A8 (`/run/a8-ring.json` `adb_devices`), one-tap "Reconnect S23 ADB from PC" (`tunnel_adb connect`) and "Reconcile A8 Ring" (`tunnel_a8 reconcile`).
  - **PC (`omarchy`)**: `web-pty-terminal`, `sshd`, `tailscaled`, `ngrok-agent` public URL (`qualifier-sly-dingo.ngrok-free.dev`) + active tunnels, `omarchy-mcp` (`19` tools), `tunnel-hub-mcp` (`14` tools), CPU/Mem/Disk summary.
  - **Galaxy A8 (`jackpotlte`)**: Tailscale IP `100.119.161.87`, WLAN `192.168.1.47`, USB `192.168.77.2`, dynamic `a8-mcp` ngrok URL (read live from `/run/a8-ring.json` & `http://127.0.0.1:4040/api/tunnels` on A8), `pc_addr`, A8 → S23 ADB state, `a8-tailscale` / `a8-ring` daemon status, disk/uptime/temp/battery from A8 sysfs.
- Service quick controls (Start / Restart / Stop PC systemd services, Ngrok gateway, Tailscale Serve/Funnel, A8 daemons).

#### 2. **File Hub & Cross-Node Transfers**
- Unified dual-tab or dual-pane **File Browser** covering all three filesystems:
  - **S23 Local Storage**: browse `/sdcard/`, `/sdcard/Download/`, plus Android SAF picker (request `MANAGE_EXTERNAL_STORAGE` / Storage Access cleanly with fallback to SAF document tree if user skips all-files access).
  - **PC (`omarchy`)**: browse `/home/dosa`, `/root`, `/tmp`, `/` via `omarchy_run` (or WebSocket PTY / A8 `pc` fallback).
  - **Galaxy A8 (`jackpotlte`)**: browse `/root`, `/sdcard`/app paths, `/etc/a8-ring`, `/var/log`, `/tmp` via `a8-mcp` `sh`.
- Features on every file/folder:
  - Inspect metadata (size, permissions, modified time, MD5/SHA256 verification button).
  - View text/logs/scripts inline with syntax/monospace viewer & quick editor (save directly back to PC or A8!).
  - **Any-to-Any Transfer (`S23 ↔ PC`, `S23 ↔ A8`, `PC ↔ A8`)**:
    - `S23 ↔ A8`: streamed chunked `put`/`get` (`512 KiB` base64 chunks, `append=true` after chunk 0) directly via `a8-mcp` with live progress bar, speed (MB/s), and cancel button.
    - `S23 ↔ PC`: streamed chunked `base64` read/write via `omarchy_run` or WebSocket/HTTP transfer helper; if `pcbridge` (`:8799` / `/bridge/`) is active, optionally use direct binary HTTP PUT/GET!
    - `PC ↔ A8`: direct SCP/base64 pipe triggered directly from PC or A8 without routing large bytes through S23 battery/bandwidth when PC ↔ A8 are both online!
  - **Android Share Target & Outgoing Share Sheet**:
    - Declare `intent-filter` for `ACTION_SEND` and `ACTION_SEND_MULTIPLE` (`mimeType="*/*"`) in `AndroidManifest.xml` so sharing any file/APK/`.tar.md5`/URL/text from any Android app opens a quick "Send into Ring" sheet -> pick destination (`PC /home/dosa/Downloads`, `A8 /root/`, custom path, or clipboard).
    - Also allow pulling any file from PC or A8 to S23 and immediately invoking Android's `FileProvider` Share Sheet or APK installer prompt.

#### 3. **Quick Commands & Macro Deck**
- Grid of color-coded, customizable one-tap action tiles with live stdout/stderr drawer:
  - **PC Presets**: `System Status`, `Screenshot + View Image`, `Read/Write PC Clipboard`, `Send Hyprland Notification`, `Restart Web PTY`, `Restart Ngrok Agent`, `ADB Connect S23 :5555`, `Restart Tunnel-Hub MCP`.
  - **A8 Presets**: `a8-ring status`, `a8-ring reconcile`, `a8-tailscale status`, `Show ngrok URL`, `ADB Reconnect S23`, `Check /a8-ring Vault`, `Reboot A8` (only with tap-confirm toggle option), `Restart a8-tunnel / a8-mcp`.
  - **PC ↔ A8 Sync Macros**: `Test Full 3-Node Triangle` (pings & verifies S23->PC, S23->A8, A8->PC, PC->A8, A8->S23, PC->S23 in one report!).
- **+ New Macro** builder: save custom title, target node (`PC`, `A8`, `PC via A8`, `A8 via PC`), transport preference, and shell command locally in Room/DataStore.

#### 4. **Terminal & Raw MCP Console**
- Mode switcher:
  - **Web PTY (Embedded WebView + Native WS Client)**: connects directly to the currently active PC Web PTY URL (`http://100.106.181.1:7681/` -> `192.168.1.14:7681` -> `192.168.77.1:7681` -> `https://qualifier-sly-dingo.ngrok-free.dev/pty/`) with full keyboard bar (`Ctrl`, `Tab`, `Esc`, arrows, `/`, `-`, `|`, paste). Also includes shortcut chips to jump straight into `ssh jackpotlte` or `adb -s 100.75.185.36:5555 shell`.
  - **Raw Shell Runner**: split/tabbed unrestricted shell prompt against `PC (omarchy_run)` or `Galaxy A8 (a8-mcp sh)` or `PC via A8 (a8-mcp pc)` with command history and copy/save-output buttons.
  - **Interactive MCP Inspector**: pick `Tunnel-Hub (:8766)`, `Omarchy (:8765)`, `Galaxy A8 (:7682)`, or `Custom URL`, fetch live `tools/list`, auto-generate form fields from each tool's `inputSchema` (plus raw JSON editor), call tool, and view formatted JSON/text/base64 image (`omarchy_screenshot`) results.

#### 5. **Routes & Settings (Full Customization)**
- Edit every host/IP/port/URL for `PC`, `A8`, and `S23`, toggle/reorder backup priority, add custom HTTP/MCP/Web PTY endpoints, customize default download folders, toggle dark/OLED AMOLED theme, and **Export / Import full configuration JSON** so the entire ring profile can be shared cleanly back to PC or A8.

---

### UI & Architecture Expectations
- Clean **Jetpack Compose Material 3 AMOLED Dark theme** by default (high-contrast status colors: emerald online, amber degraded/pivot, crimson offline, monospace font for IPs/paths/logs/terminal).
- Clean MVVM + Kotlin Coroutines architecture (`ui/`, `data/network/`, `data/mcp/`, `data/transfer/`, `data/store/`, `RingHubApp.kt`, `MainActivity.kt`, `ShareReceiverActivity.kt`, `file_paths.xml`, `AndroidManifest.xml`), complete `build.gradle.kts` / `libs.versions.toml` with zero missing dependencies so `./gradlew assembleDebug` compiles cleanly out of the box.
