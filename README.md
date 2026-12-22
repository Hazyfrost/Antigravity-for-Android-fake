> 声明：由于开发时间只有两天，其中许多功能还未完善。

# Antigravity Remote App（Android 无头 WebView 远程控制壳）

**简体中文** | [English](README.en.md)

一个面向 `https://antigravity.google.com`（Antigravity Remote Control）的 Android 原生外壳 + Windows 宿主机桥接工具集。它不是修改官方前端，也不是调用未公开接口，而是把**官方页面作为无头 WebView 引擎**运行，同时用原生外壳、Cloudflare Tunnel、自建 FCM 推送、PC Bridge 和远程终端把手机连接到本地模型代理与 Windows 宿主环境。

> 本项目为非官方实验性工具，与 Google / Antigravity 官方无关联。请仅在自有账号和自有设备上使用，并遵守相关服务条款。

---

## 1. 功能概览

- **在会话中选择模型**：会话顶部提供模型选择入口，可切换当前会话使用的模型。
- **远程终端**：通过生物识别验证后，可在手机端直接操作电脑上的 PowerShell / CMD 终端。
- **在电脑上开启新会话**：通过 New chat 入口在电脑上新建会话，并在手机端继续操作。

### 1.1 Android 端

- **无头 WebView 引擎**
  - 主 WebView 继承为 `HeadlessWebView`：禁用所有绘制路径（`draw` / `onDraw` / `dispatchDraw` / `willNotDraw`），`alpha = 0`，屏蔽触摸、焦点、键盘、键盘导航、无障碍与 Autofill；同时保持 `VISIBLE` 与正常 `MATCH_PARENT` 尺寸，避免 Blink 节流 JavaScript、WebSocket、SSE 与 `fetch`。
  - 主 WebView 放在最底层 `headlessEngineHost`，上层由不透明原生界面覆盖，像素不会进入屏幕或最近任务缩略图。
  - **图片、视频、音频、字体全部阻断**：`loadsImagesAutomatically = false`、`blockNetworkImage = true`、`mediaPlaybackRequiresUserGesture = true`；`shouldInterceptRequest` 在 URL/请求头层拦截图片、媒体、字体资源；`WebChromeClient.onShowCustomView` 拒绝全屏媒体；document-start 注入 `headless_guard.js` 禁用 `HTMLMediaElement`、`Audio`、`MediaSource`、`FontFace` 等加载入口。
  - 保留 OAuth 子 WebView（`openOAuthPopup`）作为可见弹窗，仅用于完成 Google 登录，避免破坏登录链路。
- **官方页面保活与登录态保持**
  - 单例 WebView 常驻，不调用 `destroy()` / `onPause()` / `pauseTimers()`；仅在渲染进程被系统回收时重建并恢复最近官方会话 URL。
  - 保留 Cookie / 第三方 Cookie，`CookieManager.flush()` 持久化；多窗口支持；UA 移除 WebView 默认 `; wv` 标识。
  - `keepalive_inject.js` 在常驻模式下伪装页面可见性、抵抗后台休眠，并提供超时重连与原生重载兜底。
  - `KeepAliveService` 前台常驻服务、`BootReceiver` 开机自启、`NetworkMonitor` 网络恢复 3 秒防抖重载、Android 15+ `specialUse` 前台服务兼容。
- **原生界面外壳**
  - 原生 Conversations / Profile / Settings / Notifications / Connection 等界面与底部导航；会话卡片侧滑返回。
  - 可拖动、可折叠的半透明悬浮胶囊菜单：刷新页面、清缓存重连、回到底部、扫码连接、远程终端、PC 桥接与推送设置、连接诊断、PC 状态总览、通知静音时段、切换轻量保活、冷启旧消息预览、清除快照缓存、切换桌面/移动 UA、保活权限设置。
  - 通知静音时段（支持跨午夜）、单会话静音 15 分钟、通知折叠/冷却、官方域名深链校验与快捷操作。
- **离线扫码与配对**
  - 使用 `zxing-android-embedded` 离线扫描官方二维码或 PC 桥接配对二维码。
  - `QrPayloadParser` 仅接受官方 HTTPS 域名，拒绝 userinfo、非标准端口、控制字符与第三方域名。
- **冷启动与旧消息快照**
  - `snapshot_extract.js` 导出最近消息快照到应用私有目录；`SnapshotOverlayView` 在冷启动或无网络时提供只读预览；冷启动前设置主题背景避免白闪。
- **远程终端**
  - 进入前使用 `BiometricPrompt` / 设备锁屏凭证验证；`TerminalActivity` 支持 SSE 实时输出、轮询降级、ANSI 着色、快捷按键与多会话续接。
- **会话上下文占用**
  - `context_usage.js` 按会话 ID + 模型名绑定展示上下文占用胶囊，支持官方响应识别与 PC Bridge 估算回退，避免跨会话串值。

### 1.2 Windows / PC 端

- **PC Bridge 服务**（`pc/bridge_server.py`）
  - 纯 Python 标准库 HTTP 服务，提供 Token 认证、健康检查、上下文占用、最近会话、PC 状态、通知、FCM 设备注册、配对码、远程终端等接口。
  - 可选 `--no-terminal` 关闭终端端点。
- **Cloudflare Tunnel 自动集成**（`pc/bridge_autostart.py`）
  - 监听 Antigravity 进程，自动拉起 Bridge 与 `cloudflared`；退出时自动停止。
  - 支持临时 Quick Tunnel（`https://*.trycloudflare.com`）与命名永久隧道；自动解析并保存隧道 URL，并通过 FCM 推送给已配对手机。
- **一键自助 Firebase 配置**（`pc/setup_firebase.py` / `pc/setup_firebase.cmd`）
  - 为每位使用者在自己的 Google 账号下创建专属 Firebase 项目与 Android 应用，生成脱敏客户端配置和最小权限 FCM 发送服务账号。
  - 使用隔离的本地 `gcloud` 配置目录；缺少 `gcloud` 时 Windows 可选择下载官方便携版到本地应用数据目录，凭据不进入仓库。
- **自建 FCM 推送**（`pc/fcm_push.py`）
  - 使用 Firebase HTTP v1 API 与本地服务账号发送 data-only 高优先级消息；不使用共享 Topic，按设备 Token 单播。
  - `pc/presence.py` 判断电脑是否在使用中，动态选择响铃或静默通知渠道。
- **远程终端会话**
  - 在 PC 端以隐藏窗口子进程运行 PowerShell / CMD，支持输入、输出增量读取、SSE 流与空闲回收。
- **宿主机保活检查**（`pc/keep_remote_alive.ps1`）
  - 只读检查端口 50999、代理/受保护服务与 TUN 网卡；支持安全 `-Ensure` 拉起与心跳文件。

---

## 2. 系统架构与网络连接实现

### 2.1 总体拓扑

```text
┌───────────────────────────── Android 手机 ─────────────────────────────┐
│  MainActivity + 原生外壳 (Conversations / Profile / Settings / ...)      │
│    ├─ HeadlessWebView（无绘制引擎，仅运行官方页面 JS/WS/DOM 桥接）      │
│    ├─ AndroidBridge / WebViewCompat agShellPort 双向消息桥               │
│    ├─ PushService ← Firebase Cloud Messaging（可选，运行时配置）        │
│    ├─ TerminalActivity ← SSE / HTTP 轮询 → PC Bridge                    │
│    └─ BridgeClient（HTTPS 或私有内网 HTTP + X-Bridge-Token）           │
└───────────────┬───────────────────────────────┬─────────────────────────┘
                │ HTTPS（主链路：官方 Remote Control） │ HTTPS（桥接链路）或局域网
                ▼                               ▼
     antigravity.google.com            Cloudflare Tunnel（HTTPS）
     （Google 云端中继 / OAuth）         https://<random>.trycloudflare.com
                │                               │
                ▼                               ▼
     Windows 宿主机 Antigravity            127.0.0.1:8765 / 51002
     agy remote-control                    pc/bridge_server.py（Token 鉴权）
                │                               ├─ context / conversation
                ▼                               ├─ terminal（SSE）
     本地模型代理 127.0.0.1:50999              ├─ presence / status
     自定义模型 API                             ├─ pair / fcm/register
                                                 └─ notify / fcm_push.py
                                                         │
                                                         ▼
                                              Firebase FCM HTTP v1
                                                         │
                                                         ▼
                                                Android PushService
```

两条主链路互相独立、又能协同：

1. **官方控制面链路**：手机 WebView ↔ `https://antigravity.google.com` ↔ Windows `agy remote-control` ↔ 本地模型代理 `127.0.0.1:50999`。用于登录、会话、流式消息与模型选择。
2. **自有数据面链路**：手机 `BridgeClient` ↔ Cloudflare Tunnel / 局域网 ↔ `pc/bridge_server.py`。用于上下文占用、最近消息、远程终端、PC 状态、配对与 FCM 注册。
3. **推送链路**：`pc/fcm_push.py` ↔ Firebase FCM HTTP v1 ↔ 手机 `PushService`。用于通知、隧道域名变更同步等。

### 2.2 Android 端网络连接实现

- **主 WebView 直连官方域名**
  - `WebViewHolder` 单例使用 `MutableContextWrapper`，`MainActivity` 附着时切换为 Activity Context，销毁时仅 `removeView` 并切回 Application Context。
  - `WebSettings` 开启 JS、DOM Storage、Database、多窗口与三方 Cookie；`cacheMode = LOAD_DEFAULT`；仅允许 HTTPS，不开启主文档明文。
  - `WebViewClient` 监听 `onPageStarted` / `onPageCommitVisible` / `onPageFinished`，更新官方 URL 快照、注入 CSS/JS、同步主题与 shell 状态；拦截主文档 404 并恢复到起始页。
  - `onCreateWindow` 打开 OAuth 子 WebView 模态层；完成 Google 登录回到 `antigravity.google.com` 后自动关闭并刷新主页面。
- **无头引擎但不冻结网络**
  - `HeadlessWebView` 保持 `VISIBLE` 与全屏尺寸，只阻断绘制与输入；同时 `setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, false)` 保证前后台切换期间渲染进程与 WebSocket 不被降频。
  - 轻量模式下退后台启动最多 10 分钟的 Warm Hold 前台窗口；超时后降级 `RENDERER_PRIORITY_BOUND` 并停止服务。
- **断网恢复与自愈**
  - `NetworkMonitor` 监听 `NET_CAPABILITY_INTERNET + NET_CAPABILITY_VALIDATED`，网络恢复后 3 秒防抖触发重载。
  - `keepalive_inject.js` 维持可见性事件、看门狗心跳，优先走页面自身重连按钮，失败后保留当前 URL 原生 reload。
- **资源封锁（防媒体/字体消耗与页面泄露）**
  - 设置层：`loadsImagesAutomatically = false`、`blockNetworkImage = true`、`mediaPlaybackRequiresUserGesture = true`。
  - 请求层：`shouldInterceptRequest` 对图片、视频、音频、字体扩展名（`png/jpg/webp/svg/avif/ico`、`mp4/webm/m3u8/mpd/mp3/ogg/wav`、`woff/woff2/ttf/otf/eot` 等）、`Sec-Fetch-Dest`、`Accept` 及 `fonts.googleapis.com` / `fonts.gstatic.com` / `videoplayback` 返回 204。
  - JS 层：document-start 注入 `headless_guard.js`，禁用媒体加载/播放与 `FontFace`/`MediaSource` 等接口。
- **PC Bridge 客户端**
  - `BridgeClient` 统一处理 URL 规范化、Token 注入（`X-Bridge-Token`）、超时、响应大小限制、缓存与 SSE 流读取。
  - `SecretStore` 使用 Android Keystore 加密存储桥接 Token；旧明文自动迁移并清理。
  - 仅允许 HTTPS，或私有网段/回环/CGNAT/Tailscale 的 HTTP；公网 IP 明文会被拒绝。
- **FCM 接收与隧道切换**
  - 应用按 `assets/fcm-config.json` → 应用私有缓存 → 已配对 PC Bridge 的认证接口 `GET /fcm/client-config` 顺序初始化 Firebase（无 Gradle 插件、无硬编码密钥）。
  - Bridge 返回的配置仅包含公开客户端字段，经格式校验后缓存到应用私有存储；服务账号私钥永不下发到手机。
  - `FcmConfig` 获取设备 Token 并通过 `POST /fcm/register` 上报；`PushService` 接收 data-only 消息。
  - 收到 `event_type=bridge_url_update` 时校验新 URL 并自动更新本机桥接地址，实现 Cloudflare 临时隧道域名变化后的免手动切换。

### 2.3 PC Bridge 与 Cloudflare Tunnel 实现

#### 启动顺序（`pc/bridge_autostart.py`）

1. 每 6 秒检测 Antigravity 进程是否运行。
2. 生成或读取随机桥接 Token（`pc/bridge-token.txt`，权限受保护且不提交）。
3. 启动 `bridge_server.py --host 0.0.0.0 --port 8765 --token <token> --lan-auto-pair`。
4. 查找并启动 `cloudflared`：
   - **Quick Tunnel（默认）**：`cloudflared tunnel --protocol http2 --url http://127.0.0.1:8765 --no-autoupdate`，从 stderr 解析 `https://<random>.trycloudflare.com` 写入 `pc/bridge-tunnel-url.txt`。
   - **Named Tunnel（永久域名）**：存在 `CLOUDFLARE_TUNNEL_TOKEN` / `pc/cloudflared-token.txt` 时使用 `cloudflared tunnel --protocol http2 run --token ...`，并读取 `pc/bridge-public-url.txt` 固定公网地址。
5. 隧道 URL 变化时调用 `pc/fcm_push.py`，向所有已配对设备的 FCM Token 推送 `bridge_url_update`（不依赖共享 Topic）。
6. Antigravity 退出后自动停止 Bridge 与 `cloudflared` 并清理 URL 文件。

辅助命令：

```powershell
python pc\bridge_autostart.py                  # 前台启动守护循环
python pc\bridge_autostart.py --install-startup # 注册 Windows 登录无窗口启动项
python pc\bridge_autostart.py --status          # 查看 tunnel 模式和当前 URL
python pc\bridge_autostart.py --no-tunnel       # 只开局域网 Bridge，不开隧道
```

#### 认证与安全

- 所有 HTTP 接口（含 `/health`）均校验 `X-Bridge-Token`；仅 `POST /pair/exchange` 为一次性配对码免认证入口。
- Token 为长随机值，手机端 AES/Keystore 加密保存；不写入日志，不随仓库发布。
- 配对码默认 60 秒有效、一次性使用、错误 3 次立即销毁、全局按来源限流；支持 `/pair/rotate` 轮换二维码。
- 局域网自动配对通过 UDP 45876 广播发现 + 一次性配对码交换；也可扫描 `ag_bridge_pair` JSON 二维码。
- 发布版 Android `network_security_config` 禁止全局明文，仅允许本机回环；调试版允许私有局域网 HTTP 便于本地联调。
- 审计日志 `pc/bridge-audit.log` 仅记录动作与元数据，不记录 Token、密钥或终端输入内容。

#### 主要接口

| 方法 | 路径 | 说明 |
| :--- | :--- | :--- |
| `GET` | `/health` | 服务健康、版本、协议能力、FCM 配置与在线终端数 |
| `POST` | `/pair/create` | 认证后生成一次性配对码（或 CLI `--pair`） |
| `POST` | `/pair/exchange` | 免认证交换配对码，返回一次性 Token |
| `POST` | `/pair/rotate` | 轮换配对码 / 二维码 |
| `POST` | `/fcm/register` | 注册/更新设备 FCM Token（最多 8 台） |
| `GET` | `/fcm/client-config` | 认证后返回脱敏公开 Firebase 客户端配置（不含服务账号私钥） |
| `GET` | `/context?conversationId=&modelName=` | 按会话估算上下文占用与模型上限 |
| `GET` | `/conversation/recent?conversationId=&limit=30` | 读取最近会话摘要（冷启快照回退） |
| `GET` | `/presence` | 电脑是否在使用中及判定原因 |
| `GET` | `/status` | Bridge、presence、keepalive 心跳汇总 |
| `POST` | `/notify` | 发送通知（标题、正文、深链、事件类型） |
| `GET` | `/terminal/list` | 列出 PC 终端会话 |
| `POST` | `/terminal/new` | 新建 PowerShell/CMD 会话 |
| `POST` | `/terminal/input` | 向会话发送输入 |
| `GET` | `/terminal/output?session_id=&since=` | 增量读取输出 |
| `GET` | `/terminal/stream?session_id=&since=` | SSE 实时输出流（最多 4 路并发） |
| `POST` | `/terminal/close` | 关闭终端会话 |

### 2.4 FCM 推送实现

推荐使用一键脚本为每位使用者创建独立的 Firebase 项目（互不复用，仓库不包含任何真实凭据）：

1. 在 Windows 双击 `pc\setup_firebase.cmd`，或运行 `python pc\setup_firebase.py`。脚本会用隔离的本地 `gcloud` 配置登录 Google、创建专属项目（也可用 `--project-id` 复用已有项目）、启用 Firebase/FCM API、注册 Android 应用 `com.antigravity.remoteapp`；缺少 `gcloud` 时 Windows 可选择下载官方便携版到本地应用数据目录。
2. 脚本将脱敏客户端配置写入本地 `app/src/main/assets/fcm-config.json` 和运行配置目录的 `fcm-client-config.json`；创建仅具 `roles/firebasecloudmessaging.admin` 权限的服务账号，并把私钥保存到 `pc/fcm-service-account.json`（仅本地保存，不提交、不随 APK 分发）。
3. 重启 PC Bridge（`python pc\bridge_autostart.py`）。配对仍使用原有二维码/配对码流程。
4. 手机与 Bridge 配对后，应用通过已认证的 `GET /fcm/client-config` 自动拉取公开客户端配置、初始化 Firebase，并通过 `POST /fcm/register` 上报 Token；PC 端保存在配置目录的 `fcm_devices.json` 中。无需为每台手机重新构建 APK。
5. 服务账号仅由 PC 端 `pc/fcm_push.py` 使用（需 `python -m pip install google-auth`）；可用 `FCM_SERVICE_ACCOUNT` 或 `FCM_CLIENT_CONFIG` 覆盖默认路径。`--dry-run` 只打印计划，不联网、不改文件。
6. 如需手动配置，仍可在 Firebase 控制台创建 Android 应用并下载 `google-services.json`，运行 `python pc/make_fcm_config.py <google-services.json 路径>` 生成本地 `app/src/main/assets/fcm-config.json`，并把服务账号 JSON 放到 `pc/fcm-service-account.json`。
7. 发送推送示例：

```powershell
python pc\setup_firebase.py --dry-run
python pc\setup_firebase.py
python pc\fcm_push.py --title "构建完成" --body "任务已结束" --deep-link "https://antigravity.google.com/c/<uuid>"
python pc\fcm_push.py --title "状态" --body "电脑正在使用" --using-pc auto
```

- `using_pc=true` 时走静默通知渠道 `alert_silent_channel`；`using_pc=false` 时走响铃/震动渠道 `alert_loud_channel`。
- `presence.py` 基于 Windows 最后输入时间、锁屏/会话状态、全屏进程与会议进程判断电脑使用状态。
- 深链只接受官方 HTTPS 域名，非官方 URL 会被忽略并记录日志。

### 2.5 上下文占用与远程终端

- **上下文占用**：PC 读取 `~/.gemini/antigravity/brain/<conversationId>/.system_generated/logs/transcript.jsonl`，按 JS 字符长度统计 `content/thinking/tool_calls`，遇 `CHECKPOINT/SYSTEM` 重置并标记压缩；token 估算为 `ceil(chars / 4)`；模型上下文窗口来自 `custom_models.json`。手机端 `context_usage.js` 严格按会话 ID 与模型名绑定，避免切换会话串值。
- **远程终端**：手机端生物识别验证通过后生成 60 秒一次性 `TerminalGate`，进入 `TerminalActivity`；PC 端使用持久子进程管道运行 PowerShell/CMD，支持 4 路并发、30 分钟空闲回收；若 SSE 不可用自动降级为 `/terminal/output?since=` 轮询；`AnsiSpanParser` 渲染 ANSI 颜色与样式。

---

## 3. 目录结构

```text
.
├── app/
│   ├── build.gradle.kts
│   ├── proguard-rules.pro
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/
│       │   ├── keepalive_inject.js     # 防休眠、可见性伪装、重连看门狗
│       │   ├── context_usage.js        # 按会话上下文占用胶囊
│       │   ├── snapshot_extract.js     # 冷启旧消息快照采集
│       │   ├── shell_ui.js             # 双 frame SPA 原生壳桥接
│       │   ├── headless_guard.js       # 无头资源/媒体/字体早期封锁
│       │   ├── mobile_patch.css        # 可热改样式注入
│       │   └── fonts/gemini_sans.ttf
│       ├── res/
│       └── java/com/antigravity/remoteapp/
│           ├── MainActivity.kt         # 原生外壳、布局、OAuth、悬浮层、诊断
│           ├── HeadlessWebView.kt      # 无绘制/无交互 WebView
│           ├── WebViewHolder.kt        # 单例 WebView、WebSettings、DocumentStart 注入
│           ├── KeepAliveService.kt / BootReceiver.kt / NetworkMonitor.kt
│           ├── AndroidBridge.kt        # JS ↔ 原生桥
│           ├── BridgeClient.kt / BridgeAutoDiscovery.kt / BridgePairParser.kt
│           ├── FcmConfig.kt / PushService.kt / AlertNotificationManager.kt
│           ├── SecretStore.kt / AppPrefs.kt / OutboxStore.kt
│           ├── TerminalActivity.kt / AnsiSpanParser.kt
│           ├── ConversationsView.kt / ProfileView.kt / Settings*.kt
│           ├── SnapshotOverlayView.kt / ChatSnapshotStore.kt / ShellCache.kt
│           └── QrPayloadParser.kt / QrScannerActivity.kt
├── pc/
│   ├── bridge_server.py                # PC Bridge HTTP/SSE 服务
│   ├── bridge_autostart.py             # Antigravity + Bridge + Cloudflare Tunnel 守护
│   ├── fcm_push.py                     # FCM HTTP v1 推送脚本
│   ├── presence.py                     # 电脑使用状态检测
│   ├── make_fcm_config.py              # google-services.json -> fcm-config.json
│   ├── setup_firebase.py               # 一键创建专属 Firebase 项目与本地配置
│   ├── setup_firebase.cmd              # Windows 双击启动脚本
│   └── keep_remote_alive.ps1           # 宿主机保活检查/恢复脚本
├── templates/
│   ├── fcm-config.template.json        # 脱敏客户端配置模板（占位符）
│   └── fcm-service-account.template.json # 服务账号 JSON 结构模板（占位符）
├── gradle/wrapper/ / gradlew / gradlew.bat / settings.gradle.kts / build.gradle.kts
├── .gitattributes
├── release-whitelist.txt               # 发布文件白名单（不含密钥/临时/个人数据）
├── README.md
└── README.en.md
```

---

## 4. 环境要求与构建

- JDK 17
- Android SDK Platform 35 / Build-Tools
- Gradle Wrapper 8.9（随工程提供）
- Python 3.10+（运行 PC Bridge / FCM 脚本；发送 FCM 推送需安装 `google-auth`）
- Windows 宿主机（用于 Antigravity Remote Control 与可选的本地模型代理）
- Google Cloud CLI（可选，一键 Firebase 配置脚本使用；Windows 缺少时可自动下载便携版到本地应用数据目录）
- `cloudflared`（可选，启用公网隧道时需要）

### 4.1 构建 Android APK

```powershell
# 设置本机 JDK 与 Android SDK（路径按你的机器修改）
$env:JAVA_HOME = "C:\path\to\jdk-17"
$env:ANDROID_HOME = "C:\path\to\android-sdk"

# Debug APK
.\gradlew.bat --no-daemon assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

# Release APK（需先配置签名，见下）
.\gradlew.bat --no-daemon assembleRelease
```

### 4.2 可选 Release 签名

复制 `keystore.properties.example` 为 `keystore.properties`（仅保存在本地，不提交到仓库），或通过环境变量提供 `RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`。升级安装必须保持同一签名，否则系统拒绝覆盖并会丢失 WebView 登录态。

### 4.3 安装到手机

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb shell am start -W -n com.antigravity.remoteapp/.MainActivity
```

### 4.4 启动 PC Bridge 与隧道

```powershell
# 开发/局域网直连（需显式提供 Token，或使用 --pair 生成配对码）
python pc\bridge_server.py --host 0.0.0.0 --port 8765 --token "<long-random-token>" --lan-auto-pair

# 自动守护（Antigravity 运行即启动 Bridge + cloudflared）
python pc\bridge_autostart.py

# 注册 Windows 登录自启并查看状态
python pc\bridge_autostart.py --install-startup
python pc\bridge_autostart.py --status
```

首次配置 FCM 时，先按第 2.4 节运行 `pc\setup_firebase.cmd`（或 `python pc\setup_firebase.py`），再启动 Bridge。

手机端打开悬浮胶囊 →「PC 桥接与推送设置」→ 填入 `https://<trycloudflare-url>` 与对应 Token，或使用「扫码配对 PC 桥接」扫描一次性配对二维码。若使用永久命名隧道，可将固定域名写入 `pc/bridge-public-url.txt` 并配置 `CLOUDFLARE_TUNNEL_TOKEN` 或 `pc/cloudflared-token.txt`。

### 4.5 本地代理与模型链路

宿主机需保证本地模型代理 `http://127.0.0.1:50999` 与 `agy remote-control` 在开机后先于延迟服务就绪；将 `CLOUD_CODE_URL` 指向本地代理，并在手机端选择本机 Remote Control 实例与自定义模型。远程终端与桥接均通过同一 Token 认证。

---

## 5. 安全与隐私约定

使用与分发时请注意：

- 不要把桥接服务直接暴露在公网明文 HTTP；公网访问请使用 Cloudflare Tunnel HTTPS 或带 TLS 的反向代理。
- 桥接 Token 应使用长随机值；泄露后立即轮换并重新配对。
- FCM 不使用共享 Topic，避免任意人订阅接收推送；设备必须通过一次性配对二维码加入。
- 每位使用者运行一键脚本创建自己的 Firebase 项目；APK 与仓库不包含任何真实 Firebase 凭据。PC Bridge 仅向已认证设备返回脱敏公开客户端配置，服务账号私钥不离开 PC 本地，也不会写入日志。
- 主 WebView 不渲染任何页面像素，并阻断图片/音视频/字体资源；唯一可见 WebView 是用于 Google 登录的 OAuth 弹窗。
- 远程终端具备生物识别门禁与 60 秒一次性令牌；PC 端可加 `--no-terminal` 关闭终端能力。

---

## 6. 已知边界

- 主 WebView 已改为无头引擎，不再输出像素；原依赖 WebView 渲染的会话卡片界面需由原生聊天界面逐步承接，目前原生壳层主要承载 Conversations / Profile / Settings / Notifications / 终端 / 诊断 / 悬浮菜单等页面。
- OAuth 子 WebView 为完成 Google 登录必须保持可见，这是唯一保留渲染的 WebView。
- PC 终端通过子进程管道实现，`Ctrl+C` 通过终止并重建当前 shell 会话来模拟，无法完全等价于真实 ConPTY 中断。
- 仓库不包含任何真实 Firebase 凭据；每位使用者需按第 2.4 节用一键脚本创建自己的 Firebase 项目、客户端配置与服务账号。
- 真机长期后台保活、不同厂商电池策略、真实扫码配对与长时间终端切网仍需按设备环境自行验证。
