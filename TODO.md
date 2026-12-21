# TODO — Round 2

Status: `[ ]` pending · `[x]` done

## 1. Menu trigger
- [x] Two-finger hold 2s (no movement, no pinch) opens the menu, with haptic
- [x] Remove two-finger tap trigger and three-finger hold selection path

## 2. Scrolling
- [x] Single-finger vertical scroll 1.6× + fling inertia (JS, only when mouse tracking is off)
- [x] Menu item "滑至底部"

## 3. Key bar
- [x] Auto-hide after 2s of idleness (no touch / input; not while CTRL/ALT armed), terminal resizes
- [x] Summon by overscroll: at buffer bottom, single finger keeps pushing up ~60px
- [x] Extra pages: symbols page, F1–F12 + INS + DEL page
- [x] Two-finger horizontal swipe on the bar switches pages, page dots
- [x] Terminal gestures ignore pointers that start on the bar

## 4. Selection
- [x] Single-finger long press 2s → select word under finger, haptic, handle pop-in, ripple
- [x] Three-finger slide moves selection end (relative, trackpad-like)
- [x] Single tap ends selection → copy to clipboard (tap consumed)

## 5. Icon & colours
- [x] Adaptive launcher icon from NexusTerm/icon-design/icon.svg
- [x] Green MaterialTheme, themes.xml, key bar / JS accent colours

## 6. Help
- [x] "?" mini FAB above "+" on the session list → 操作说明 dialog

## 7. Notification
- [x] Foreground service with ongoing "N 个会话已连接" notification listing tabs
- [x] POST_NOTIFICATIONS request on API 33+, stop when no sessions

## 8. Wrap-up
- [x] Build, install, launch, check logcat
- [x] Update README gesture docs

---

# TODO — Round 3: 「浏览」(file viewer, ported from desktop NexusTerm)

Reference: `/root/workspace/NexusTerm` — `src-tauri/src/viewer.rs`, `src/lib/viewable.ts`,
`src/viewer/*.tsx`, `src/components/TerminalView.tsx` (`viewablePath`/`wordAtPoint`/`doView`).
Status: `[ ]` pending · `[~]` in progress · `[x]` done

Design decisions
- Viewer = new `ViewerActivity` hosting a WebView on a bundled page `assets/viewer/viewer.html`
  (reuses marked + DOMPurify + highlight.js from desktop's node_modules; no network needed to load).
- Document bytes never go through `addJavascriptInterface` (it is exposed to *every* frame, including
  the sandboxed HTML iframe). The page fetches them from `https://nxviewer.local/doc`, answered by
  `WebViewClient.shouldInterceptRequest` streaming a cache-dir temp file (deleted in `onDestroy`).
- HTML files: sandboxed iframe, **no `allow-same-origin`**, scripts off by default, "允许脚本" toggle,
  CSP like desktop's `csp()`. Markdown: marked → DOMPurify, external links open in system browser.
- Types/limits identical to desktop `kind_of`: md/html 20MB, image 50MB, audio 50MB, video 20MB,
  code (json/yaml/toml/ini/conf/xml/sql/txt/log/.env/Dockerfile/…, no-extension = plain text) 20MB.
- Read path: SFTP panel → existing `sftpRead`; terminal → new `ssh_read_file` (exec `cat`, needs
  `sidecar=true` connection; same limits as desktop `SessionManager::read_file`).
- Read-only. Never type into remote terminals; never touch the user's live tmux `accid`.

Wave 1 (parallel, no overlap)
- [x] 1a. Web page: vendor marked/DOMPurify/highlight.js (subset) into `assets/viewer/`; write
      `viewer.html` + `viewer.js` (+css) implementing all six kinds, source toggle, zoom, JSON
      check/format, wrap, copy, image pan/zoom, audio/video, HTML sandbox + JS toggle; UTF-8→GBK decode.
      Testable on host with node (jsdom or similar) — no device needed.
- [x] 1b. nexus-core: export `ssh_read_file(session_id, path, max)` (port of desktop `read_file` +
      `cat_command`, 30s timeout, SIDECAR_OFF/DENIED semantics as `probe`); unit test; Kotlin wrapper
      `SshClient.readFile`.

Wave 2
- [x] 2. `ViewerActivity` + manifest + intent extras (source label, kind, temp file) + request
      interception + external-link handling; kind detection in Kotlin (port of `viewable.ts`);
      "浏览" action in SftpScreen remote pane (reads via `SftpClient.read`, size-limit/err messages).
      Build with `gradle :app:assembleDebug --offline -q`.

Wave 3
- [x] 3. Terminal entry: extra-menu / long-press menu item "浏览" in the terminal (selection or
      word under finger → `viewablePath` rules incl. `requireExt` for auto-picked words; relative path
      resolved via `probe` cwd; clear toasts for 兼容模式/no cwd); Help dialog + README section.

Wave 4
- [x] 4. Device test (MI 8 SE, Android 10 / WebView 87, 3 rounds; not covered: selection-based browse, two-finger gestures, mp4, real hardware keyboard) on the plugged-in phone against the test server (md/html/png/json/log/mp3/mp4,
      oversize file, binary-ish file, missing file, GBK file, HTML script toggle, rotate, back stack).
- [ ] 5. Fix findings (done: marked polyfill for old WebView, iframe links via <base target=_blank>, error wording, directory message, switcher IME focus release), bump version, commit (only when asked).

0.5.1 bugfix
- [ ] B1. 横屏+外接键盘时终端底部仍显示 NexusTerm 触屏快捷键两行，且白色键盘/输入法工具栏覆盖其上方。期望：终端内连接硬件键盘时隐藏 App 触屏快捷键栏，保留终端显示与物理按键输入，不弹出手机软键盘，释放空间；断开键盘后恢复普通触屏输入界面。需检查外接键盘连接/断开、竖屏/横屏。区分 App 自绘快捷键栏与系统/输入法浮动工具栏（后者的控制方式需验证，不承诺屏蔽系统 UI，不移除远程终端状态显示）。
  - [~] 已实施（待真机验证）：接着物理键盘时触屏按键栏收起并交还占位、补全条收起，IME 浮条不再把按键栏叫回（Ctrl+Shift+K / 手势 / 点状态行仍可手动叫出）；xterm textarea 设 inputmode=none 避免自动弹软键盘，插上时清掉粘滞 CTRL/ALT；拔掉后恢复按键栏与普通弹键盘流程。鉴权 / 编辑框等原生输入不受影响。输入法自绘浮动工具栏属第三方 UI，不受控制。待测：蓝牙/USB 插拔、竖屏/横屏、切标签、切换器、阅读模式、手势。
- [ ] B2. 标签自动改名：参考桌面 NexusTerm（`src/lib/context.ts` 的 `autoTitleOf`：Pod > 容器 > tmux 会话，无则回退默认；`src/components/TabBar.tsx`：customTitle || autoTitle || title）。进入 tmux 会话、Docker 容器或 kubectl Pod 时自动改名，离开时恢复；手动命名优先；只用已观察到的上下文，不发送或回放命令。
  - [~] 已实施（待真机验证）：RemoteContext 新增 kubectl exec 解析与 autoTitleOf（Pod > 容器 > tmux）；标签名 = 手动名 > 观察到的自动名 > 配置名；探测失败不改名，掉线期间保留旧观察。待测：进入/离开 tmux、docker、kubectl 时标签改名与恢复。
- [ ] B3. 互换触屏快捷键盘上 ↑ 和 END 的位置（按键功能不变）；按下触屏快捷键时轻震一次并高亮该键背景，松开或取消按压后恢复原色。
  - [~] 已实施（待真机验证）：第一行改为 HOME END ↑；高亮改按 PressInteraction 处理（快速点按也亮，松开留 90ms，滑动翻页取消立即复原，已激活 CTRL/ALT 回到激活色），沿用原有单次震动。待测：快速点按、翻页滑动取消、CTRL/ALT。
- [~] B4. 首页连接动效优化（SessionListScreen 会话行「连接」）：按下「连接」按钮时即时轻微缩放反馈；连接中状态保持稳定的行与按钮几何，条纹流动在系统动画关闭（动画时长为 0）时静止；不加人为延迟、不做假进度；连接成功/失败后不残留动效；滑动操作、重复点击保护、已连接跳转、鉴权、错误和 SSH/导航行为保持不变。
- [~] B5. 进入终端时隐藏顶部状态栏（导航条保留，顶边下滑临时呼出，离开终端恢复）。
- [~] B6. 触屏快捷键栏第 2 页增加「复制会话」键，等同 Ctrl+Shift+T（复制当前连接开新标签）。
- [~] B7. 任务切换器底部拱桥弧度降低（半径 1.15→1.8 倍屏宽，卡片间距 27°→19°）并美化切换器界面。
