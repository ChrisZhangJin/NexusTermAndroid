# NexusTerm Android

Android 上的 SSH / SFTP 终端客户端。Rust 核心（russh）+ Kotlin / Jetpack Compose 界面，
终端由 WebView 里的 xterm.js 渲染。

从桌面版 [NexusTerm](../NexusTerm)（Tauri）移植：`nexus-core` 是桌面版 `src-tauri` 的
fork，SSH 握手、认证、通道管理、SFTP 子系统这些真正难的部分原样保留，Android 这一侧只
重做了界面与平台适配。

> **独立性声明**：本项目所有代码均为独立实现，依据 SSH 公开标准（RFC 4251–4254）与开源
> 组件（russh / russh-sftp / xterm.js / SQLite）编写。开发过程中**未反编译任何第三方
> 商业软件**，也未参考其实现细节。多会话、SFTP、密钥认证属于 SSH 客户端的通用标准能力。

---

## 功能

### 连接与会话

| 能力 | 说明 |
|---|---|
| SSH 连接 | russh 纯 Rust 实现；密码与私钥两种认证 |
| 会话管理 | SQLite 持久化（nexus-core 的 `store`），增删改查 |
| 二次验证 | keyboard-interactive 的验证码 / 多轮问答弹框输入（已保存的密码自动预填）；私钥口令同一个框。几个标签同时重连时排队，一次弹一个 |
| TOTP 自动填码 | 连接配置里可选填 TOTP 种子（base32 或 `otpauth://` 链接），编辑页实时显示当前验证码供核对。问到验证码时本地算码（RFC 6238）**直接提交、不弹框**，掉线自动重连也无需人工；剩余窗口不足 3 秒等下一轮，同一时间步的码不重复用；自动提交的码被拒一次，本次连接退回「预填 + 弹框」，免得连错锁号。实现与桌面版共用（`nexus-core/src/totp.rs`） |
| 主机指纹校验 | Trust-on-First-Use，指纹**落盘**（会话库 `known_hosts` 表，按 host:port），重启后仍有效；终端与 SFTP 独立拨号共用同一张表。指纹变化即拒绝连接，并弹框并列旧 / 新指纹，用户核对后可「信任新指纹并连接」（重连中的标签就地接着重连）。信任的是弹框里展示的那个指纹，而不是清空后下次连上谁信谁 |
| 凭据存储 | 密码 / 私钥口令 / TOTP 种子写进 Android `EncryptedSharedPreferences`，由 Keystore 托管；Rust 只在拨号时随参数拿到、用完即弃，**从不**落到 SQLite |
| 多连接 | 同一台主机可以开多条独立会话，各自拥有终端与滚动历史 |
| 断线自动重连 | 最多 10 次，2s 起逐次翻倍、上限 30s；网络恢复时立刻重试而不是等退避 |
| 重连后还原现场 | 连接期间每 30s 经旁路通道探测一次远端目录 / tmux 会话；重连成功后自动 `cd` 回去并 `tmux attach`（命令不进 history，回显会被抹掉，终端里留一行「已还原」说明） |

重连还原的边界：

- 还原的是**掉线前最后一次探测**到的目录（最多滞后 30s，刚连上 3s 内掉线则没有数据可还原）。
- tmux 会话在服务端已不存在时，`tmux attach` 会报错，这是预期行为；还原失败（等不到提示符）时只提示手动命令。
- docker 只提示「原会话在容器 xxx 中」，**不会**自动重新进入。
- 探测靠额外开一条 exec 通道；堡垒机若只允许一条通道会拒绝它，此时该配置会被永久标记为「不支持并行通道」，此后不再探测、也不再开旁路通道（也就没有重连还原）。标记存在 `nexusterm_sidecar` SharedPreferences。

### 终端

| 能力 | 说明 |
|---|---|
| 终端渲染 | xterm.js（WebView），5000 行滚动历史 |
| 多会话切换 | 双指下滑把终端缩成卡片，左右滑动选择，点按切入，上滑断开 |
| 会话保活 | 切走不销毁终端：WebView 由会话持有而非界面持有，后台会话的输出不会丢 |
| 扩展按键行 | Termux 风格两行，三页可切；粘滞 Ctrl / Alt 对软键盘输入同样生效 |
| 虚拟大窗口 | 默认开启：远端 pty 宽度固定为 160 列（菜单或 Ctrl+Shift+E 可按标签关闭），单指左右滑动平移视窗 |
| 尺寸同步 | 键盘弹出、按键行出现都会把真实 cols / rows 同步给远端 |
| 前台服务 | 常驻通知显示「N 个会话已连接」并列出各标签页，点击回到应用；最后一个会话断开后自行停止 |

### 手势

终端上几乎没有可见控件，操作全在手势里。会话列表右下角「?」打开的「操作说明」是同一份清单
（`ui/HelpDialog.kt`），改手势时两边要一起改。

**终端**

- 双指捏合 —— 缩放字体（8–28 号，松手才落盘）。**分档**而非连续跟手：双指间距每变化约 22dp（两指实际分开约 43dp）跳一号，每跳一次把参考间距重置到当前值，这点迟滞挡住了档位边界上的来回抖动
- 双指按住不动 **0.8 秒后抬起** —— 打开菜单。第一层只放常用和跟落点有关的：粘贴 / 插入「词」/ 浏览「文件」/ 编辑框输入… / 查找… / 命令历史 / 更多 › / 断开；「更多」在同一个菜单里换成第二页（顶上「‹ 返回」）：阅读模式 / 标记… / 清屏 / 滑至底部 / 字体还原（字号不是默认值时才出现）/ 虚拟大窗口 / SFTP 文件管理 / 操作说明。0.8 秒到点只震动一下，意思是「现在抬手就是菜单」；菜单在按住的位置弹出。震动后手指再动起来就当没按过——按之前先停顿一下瞄准，接下来的捏合或上下拖动照常生效
- 双指上下拖动 —— 会话切换卡片：左右滑选择，点击进入，向上甩出断开该会话，向上拖回取消。屏幕顶部 12% 不响应，那是系统的快捷设置手势
- 单指上下滑动 —— 滚动历史，1.6 倍增益，松手带惯性滑动；远端开启鼠标跟踪或处于备用屏幕（vim、less、tmux）时整条手势交还给程序
- 单指左右滑动 —— 仅在虚拟大窗口下有效，横向平移
- 插入（菜单项「插入「词」」）—— 把菜单落点下的词（文件名、容器 ID、分支名……；有单行选区时取选区）粘贴到命令行光标处，不执行；已敲了半句且末尾不是空格时先补一个空格。取词规则同下面的「浏览」，但不要求是文件。手势设置里有同名动作「插入点按处的词」，出厂不绑
- 阅读模式（菜单项）—— 整个缓冲区（含滚动历史）的纯文字放进内置查看器：软折行拼回整行后按手机宽度自动换行、双指缩放、「复制全部」，打开时停在末尾。虚拟大窗口（160 列）下看长输出不用再左右拖。全屏程序里读的是它当前那一屏
- 命令补全建议条 —— 在提示符后敲两个字以上，输入行**正上方**（贴顶时放下方）浮出一排以此开头的历史命令，点一下把没敲的部分补进去（走粘贴、不执行），✕ 关掉本行的提示。候选 = 本 App 记下的这台主机的命令（排前）+ 远端 shell 自己的历史文件（按 `$SHELL` 取 bash / zsh / fish 之一的尾部 2000 行，连接后第一次探测成功时经旁路通道读一次，只在内存）。当前输入从屏幕上读（提示符位置同「命令历史」的识别），所以 Tab 补全、↑ 召回后的内容也认；认不出提示符、全屏程序、翻在历史里、光标不在行尾时不显示
- 浏览（菜单项「浏览「文件名」」）—— 在内置查看器里打开终端里的远端文件：Markdown / HTML / 图片 / 音视频 / 文本配置（json、yaml、conf、log、无扩展名文件等），只读，不往终端里写任何东西。目标取法：**长按选中**的单行文字优先（明确意图，无扩展名的 README 也行）；没有选区就依次看菜单的落点：两指中点、每根手指各自的位置（落在空白上时左右各容差 2 格），最后是终端光标处的词（刚敲的 `vim notes.md`），第一个可浏览的胜出，此时**必须带扩展名**，免得把 `user@host:~/path$` 之类当文件。软折行的长路径按一整个词取。相对路径按 shell 当前目录解析（经旁路通道探测）；`/…`、`~/…` 直接读。文件经终端自己这条连接的旁路 exec 通道 `cat` 读取，不依赖 SFTP；堡垒机等只放行一条通道的服务器（兼容模式）上无法自动取目录、也无法读取，提示后可改用 SFTP 面板选中文件后的「浏览」按钮。大小上限：图片 / 音频 50MB，其余 20MB

**文本选择**

- 单指长按 **0.8 秒** —— 选中手指下的词，震动 + 落点涟漪 + 选择手柄弹入；按住继续拖动可扩展，拖到屏幕上下边缘会逐行滚动
- 选中状态下单指拖动 —— 选区终点跟到手指所在位置（绝对定位，手指就是手柄），拖到上下边缘自动滚动
- 单指轻点 —— 结束选择并复制到剪贴板；该次点击被吞掉，不会同时落到终端上
- **代价**：选中期间单指不能滚动终端，先轻点结束（同时就完成了复制）再滚。选中状态下多指手势一律忽略，不会误触发捏合或卡片切换

> 这里原本是三指滑动移动选区终点。MIUI 的「三指下滑截屏」在第三根手指落下的瞬间就把触摸流抢走，这条手势在多数小米机上根本走不通，于是换成了上面的单指绝对拖动。

**常用键栏**

- 闲置 **6 秒**（终端无触摸无输入、键栏无触摸、无修饰键待用、软键盘未弹出）自动滑走，终端随之收回那几行
- **软键盘弹出时键栏常驻**：键盘是「我正要打字」最明确的信号，所以它不是会过期的「活动」而是一条常设请求——闲置计时在键盘期间整个挂起，键盘收起后才从零重新计时
- 在缓冲区底部继续单指上推约 60px（过度滚动）把它召回；滚进历史时也会自动隐藏
- 三页：常用键（`ESC / — HOME ↑ END ENTER ⇧⏎` / `✎ _ CTRL ALT ← ↓ → TAB`）、符号（``| ~ ` \ $ & * { } [ ] < > ;`` + PGUP / PGDN）、功能键（F1–F12、INS、DEL、HIST 命令历史、^R）。**在键栏上单指左右滑动**切页，底部圆点指示当前页。点按仍然是打字：横向滑开约 14dp 才判定为翻页，判定后该次按键被取消（键帽熄灭、不发送）
- ✎ 编辑框：底部抽屉里一个普通的原生输入框，编辑整条命令再一次性放进终端——中文 / 语音输入、联想、长按移动光标都能用（直接对着终端打字时输入法是对着 xterm 的隐藏输入框工作的，这些都不顺手）。打开时带上命令行上已敲的半句；「放到命令行」替换当前行不执行，「执行」再补回车，输入法的发送键同「执行」；下面一排是以当前内容开头的历史命令。认不出 shell 提示符时（vim 插入模式、REPL）不清行，只在光标处插入。终端菜单「编辑框输入…」同一个
- ⇧⏎ 换行：手机上没有 Shift+Enter。在 Claude Code / Codex / Gemini CLI 这类 TUI 里发 `ESC ⏎`（插入换行而不提交）；停在 shell 提示符、或在 vim / less 等全屏程序里时退回普通回车（`ESC ⏎` 在 bash 里会切进 vi 模式、在 vim 里会退出插入模式）。判断移植自桌面版 `shiftEnter.ts`：看光标是否被程序关掉、光标前是否像 shell 提示符、是否在备用屏
- 底部状态行：和键栏**共用底部**——键栏收起后露出一条 18dp 的状态行（终端只让出这一条，不会同时让出两份），点它呼出键栏。内容分三段：链路状态点（绿 已连接 / 黄 重连中 / 红 已断开）和心跳 `♥12s`（多久前收到服务端 keepalive 或一次成功的资源采集，超过 90 秒变暗）、前台 AI CLI 的状态、当前标签所在主机的 CPU / 内存 / 磁盘占用（经旁路通道每 5 秒采一次 /proc 与 `df`，只采当前标签、App 在前台时才采，≥75% 变黄、≥90% 变红；兼容模式 / 堡垒机不支持并行通道时不显示）。屏幕够宽一行摆完；摆不下时**左右滑动**切换，按段吸附，两头的 ‹ › 表示那边还有
- AI CLI 状态：前台是 Claude Code / Codex / Gemini CLI 时，状态行显示「✻ Claude Code 工作中」（闪烁）/「? 等你确认」（红，权限确认菜单）/「› 等待输入」。根据屏幕底部的字样（`esc to interrupt`、`? for shortcuts`、`Do you want to proceed?` 等）和光标是否被关掉判断，回到 shell 提示符即消失。此时 ✎ 编辑框改为写提示词：可多行、开启输入法纠错、不给命令历史建议，「发送」= 整段粘贴进它的输入框再回车
- CTRL / ALT 点一下待用（键帽反色），作用于下一个按键 —— 包括软键盘打出的字符 —— 再点一下取消
- 起点落在键栏上的触摸不会被终端手势抢走

### 外接键盘快捷键

接了物理键盘时，大部分手势都有对应的快捷键（`ui/Shortcuts.kt`）。下表是**出厂键位**；
「操作说明」里这一节是按当前绑定现场生成的，改绑后会跟着变。

| 分组 | 键位 | 动作 |
|---|---|---|
| 标签 | `Ctrl+Tab` | 下一个标签 |
| | `Ctrl+Shift+Tab` | 上一个标签 |
| | `Ctrl+Alt+1`…`9` | 直达第 N 个标签 |
| | `Ctrl+Shift+A` | 会话切换器 |
| | `Ctrl+Shift+T` | 新建标签（复制当前连接） |
| | `Ctrl+Shift+W` | 关闭标签（断开连接） |
| | `Ctrl+Shift+R` | 重命名标签 |
| 终端 | `Ctrl+Shift+C` | 复制 |
| | `Ctrl+Shift+V` | 粘贴 |
| | `Ctrl+Shift+L` | 清屏 |
| | `Ctrl+Shift+End` | 滑至底部 |
| 字体 | `Ctrl+=`（也认 `Ctrl+Shift+=`、小键盘 `Ctrl+Num+`） | 字号增大 |
| | `Ctrl+-`、`Ctrl+Num-` | 字号减小 |
| | `Ctrl+0`、`Ctrl+Num0` | 字号还原 |
| 其它 | `Ctrl+Shift+M` | 终端菜单 |
| | `Ctrl+Shift+K` | 显示 / 隐藏按键栏 |
| | `Ctrl+Shift+E` | 开关虚拟大窗口 |
| | `Ctrl+Shift+S` | SFTP 文件管理 |

会话切换器打开时：`←` / `→` 选卡，`Enter` 进入，`Esc` 取消，`Delete` 断开该会话。

- **可以改键**：首页 → 设置 → 手势设置 → 键盘快捷键。
- **Ctrl+C、Ctrl+Z 等照常发给远端**：`Ctrl+字母`、`Alt+字母` 整族原样交给远端程序（readline、vim、tmux 全靠它们），所以应用级快捷键基本都落在 `Ctrl+Shift+字母` 上——xterm.js 对这一族不产生任何数据，不会和远端抢键。改键时这些保留组合会被拒绝。
- **Meta+/**：在系统层按 `Meta+/`（Win / Cmd 键 + `/`）会打开 Android 的键盘快捷键面板，里面同样列出这些快捷键。Meta 组合键由系统先行处理，应用本身不绑定。

### 界面

- 绿色主题，取自图标配色（`ui/theme/Theme.kt` 的 `NexusGreen` / `NexusMint` / `NexusDeep`），
  深浅两套，键栏与页面内的强调色同源
- 自适应启动图标（background / foreground / monochrome 三层）
- 会话列表右下角「?」→「操作说明」，列出上面全部手势与外接键盘快捷键

### 文件

| 能力 | 说明 |
|---|---|
| SFTP | 列目录、上传、下载、新建目录、重命名、删除、读取；传输带进度与取消 |
| 连接复用 | 同一会话已有终端连接时，SFTP 直接在那条连接上开子系统，省掉一次握手与一次验证码 |
| 浏览 | SFTP 远端面板选中文件后点「浏览」，经 SFTP 读取后在内置查看器（`ViewerActivity`）里打开；终端里的入口见上面「终端」一节 |
| 本地浏览 | 走 Storage Access Framework（`OpenDocumentTree` + `DocumentFile`），不需要存储权限；授权过的目录会被记住 |

---

## 尚未实现

和桌面版的差距，按影响排序。都是真实缺口，不是「快好了」：

| 缺口 | 现状 |
|---|---|
| 远端资源监控 | `stats()` 在 Rust 里存在但未导出 |
| ZMODEM（rz / sz） | 未移植 |
| 端口转发、密钥管理界面、AI 助手 | 未移植 |

`eof` 关闭的连接不会自动重连（只有 `lost` 会）。这是刻意取舍：把 `eof` 也当成可重连，
会让那些不返回 exit status 的服务器上再也输不了 `exit`。

---

## 构建

### 前置

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | **21** | Gradle 8.7 最高支持 Java 21，不要用 22+ |
| Android SDK | API 34 | `compileSdk` / `targetSdk` 34，`minSdk` 26 |
| Android NDK | 26.x | 交叉编译 nexus-core |
| Rust | ≥ 1.77.2 | 另需 `cargo install cargo-ndk` |
| Python | 3 | rust-android-gradle 的链接器包装脚本要用（见下） |

环境变量：`ANDROID_HOME`、`ANDROID_NDK_HOME`、`JAVA_HOME`。

### 命令

```bash
gradle :app:assembleDebug      # 产物 app/build/outputs/apk/debug/app-debug.apk
gradle :app:installDebug
```

默认交叉编译 `arm64-v8a` 与 `x86_64`（`gradle.properties` 的 `nexusterm.rustTargets`）。
构建链路是 `cargoBuild` → `generateUniffiBindings` → `compileDebugKotlin`：Rust 先产出
`.so`，再由 nexus-core 自带的 `uniffi-bindgen` 从宿主架构的 `.so` 里读元数据生成 Kotlin
绑定。

### 可选：跨容器 / 跨机器保持签名一致

调试签名默认由 AGP 生成在 `~/.android/`。如果开发环境是会被重建的容器，重建后签名就变了，
`adb install -r` 会以 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` 失败，只能卸载重装——连同用户
保存的会话与凭据一起没掉。把 keystore 放在环境之外并指向它即可避免：

```bash
export NEXUSTERM_DEBUG_KEYSTORE=/path/to/debug.keystore
# 或者让它跟着工具链走：
export NEXUSTERM_ANDROID_TOOLCHAIN=/path/to/toolchain   # 取 $TOOLCHAIN/debug.keystore
```

两个变量都没设时此配置不生效，普通开发机不受影响。

### 构建上的坑

| 现象 | 原因 |
|---|---|
| `linker-wrapper.sh: python: command not found` | 插件默认调 `python`，Debian 12+ 只有 `python3`。已在 `app/build.gradle.kts` 里用 `pythonCommand = "python3"` 固定。**只在 nexus-core 真的重新链接时才会触发**，缓存的 `.so` 会把它藏起来 |
| 运行期 `UniFFI API checksum mismatch` 或 `java.nio.BufferUnderflowException` | APK 里的 `.so` 比 UniFFI 绑定旧。`mergeXJniLibFolders` 会在 cargo 重建前就快照 jniLibs，插件没声明这个依赖。已加 `dependsOn("cargoBuild")` |

---

## 目录

```
app/src/main/
├── java/com/nexusterm/android/
│   ├── MainActivity.kt          导航图 · 会话生命周期 · 自动重连调度
│   ├── SessionService.kt       前台服务 · 「N 个会话已连接」常驻通知
│   ├── ssh/
│   │   ├── SshClient.kt         connect / write / resize / probe / disconnect 的协程封装
│   │   ├── RemoteContext.kt     探测结果解析 · 重连还原命令（纯 Kotlin，可单测）
│   │   ├── SidecarPrefs.kt      记录哪些配置的服务器不支持并行通道
│   │   ├── SftpClient.kt        SFTP 调用封装
│   │   ├── SessionStore.kt      会话 CRUD（转调 nexus-core）
│   │   └── SecretsStore.kt      EncryptedSharedPreferences，密码与口令只存这里
│   └── ui/
│       ├── SessionListScreen.kt 会话列表
│       ├── ConnectScreen.kt     新建 / 编辑会话
│       ├── TerminalScreen.kt    WebView 宿主 + TerminalHandle（终端不归 Compose 所有）
│       ├── TerminalTabsPager.kt 卡片切换器 + 终端手势识别器 + 终端菜单
│       ├── TerminalKeyBar.kt    扩展按键行（三页）+ 粘滞修饰键 + 自动隐藏
│       ├── RemoteViewPath.kt    终端「浏览」的纯函数：选区 / 落点词取舍、cwd 拼接（可单测）
│       ├── HelpDialog.kt        操作说明（手势清单，与本文同步；键盘快捷键一节由绑定表生成）
│       ├── Shortcuts.kt         外接键盘快捷键：动作 · 键位 · 默认绑定 · 保留键位规则
│       └── SftpScreen.kt        本地（SAF）/ 远端双标签文件浏览
├── assets/terminal/index.html   xterm.js 宿主页 + Kotlin 双向桥
└── assets/terminal/viewtarget.js  「浏览」取词（落点词，折行 / 宽字符感知，可用 node 测）

nexus-core/src/
├── lib.rs                       UniFFI 导出层
├── ssh/                         russh Handler · 会话池 · 旁路 exec 通道
├── sftp/                        SFTP 子系统（含终端连接复用）
├── store/                       SQLite 会话仓库
├── keys/                        OpenSSH / PuTTY ppk 私钥解析
└── errors.rs                    错误 → 中文可读提示
```

## 架构

```
┌── UI · Kotlin / Jetpack Compose ─────────────────────────────────┐
│  MainActivity      导航 · LiveSession 生命周期 · 重连退避         │
│  TerminalTabsPager 卡片切换器（双指手势、始终按全屏测量）          │
│  TerminalKeyBar    扩展按键（经页面注入，与软键盘同一条输入路径）  │
│  WebView + xterm.js  终端渲染，由 LiveSession 持有而非 Compose    │
└──────────────────────────────┬───────────────────────────────────┘
                     UniFFI · JNI · callback interface
┌── Core · Rust / tokio ───────┴───────────────────────────────────┐
│  ssh/    russh 握手 / 认证 / pty / 读写循环 · 已认证连接登记表     │
│  sftp/   russh-sftp · 复用终端连接 · 分片传输（进度 + 取消）       │
│  store/  rusqlite（bundled）                                      │
└──────────────────────────────────────────────────────────────────┘
```

三个值得知道的取舍：

**终端不归 Compose 所有。** WebView 由 `LiveSession` 持有，`createTerminal()` 在 composition
之外构造。否则离开标签页就会销毁 WebView，而 `evaluateJavascript` 对已销毁的 WebView 是
静默空操作——后台会话的输出会无声丢失，回来时只剩一个空终端。

**卡片切换器只缩放不重新测量。** `index.html` 把任何 resize 都转成发往远端的 window-change，
所以缩小卡片若靠改变测量尺寸实现，用户真正的 shell 会被 reflow 成卡片大小。卡片始终按全屏
测量，只用 `graphicsLayer` 做绘制期缩放。扩展按键行是唯一允许改变测量的东西——它确实占掉了
真实行数，但每次出现只改两次布局，滑动过程中不改。

**按键行的输入走页面，不直连 `SshClient`。** 否则「Ctrl 是否已按下」会同时存在于 Kotlin 和
JS 两处，必须跨异步桥保持一致，而那个不一致的窗口正好就是 Ctrl+C 被吞掉或发两次的地方。

## 许可

待定。代码中不含任何第三方专有实现。
