package com.nexusterm.android.ui

/**
 * 终端里跑着的 AI 编程 CLI（Claude Code / Codex / Gemini CLI……）是在干活、等输入，还是等你确认，
 * 以及 Shift+Enter 式「换行」该发什么。全是纯函数，JVM 单测直接跑。
 *
 * 页面（index.html `reportScreen`）在输出 / 输入停一下之后推一份屏幕快照 [ScreenSnap] 过来；
 * 这里只看快照，不碰 WebView。
 */
internal data class ScreenSnap(
    /** DECTCEM 关了光标：Ink 写的 TUI（Claude Code、Codex、Gemini CLI）都会关，shell 不会。 */
    val cursorHidden: Boolean,
    /** 备用屏（vim / less / htop / tmux）。 */
    val altScreen: Boolean,
    /** 光标所在逻辑行（顺着自动折行往上接）在光标之前的文字。 */
    val before: String,
    /** 屏幕最下面若干行非空文字（从上到下，已去掉行尾空白）。 */
    val lines: List<String>,
)

internal enum class AiCliState { WORKING, APPROVAL, IDLE }

internal data class AiCliStatus(val name: String, val state: AiCliState)

// ---- shell 提示符（桌面版 src/lib/shiftEnter.ts 的移植） ----
//
// 比补全 / 命令记录用的 [looksLikePrompt] 严得多：那边认 `> ` 也无妨，这里 Ink 程序的输入框
// 前缀（`> `、`│ > `）必须不中，否则 Claude Code 会被当成 shell。

private val PS_PROMPT = Regex("""^PS(?:\s.*)?>$""")
private val CMD_PROMPT = Regex("""^[A-Za-z]:\\[^<>"|?*]*>$""")
private val SHELL_NAME_PROMPT = Regex("""^-?(?:bash|sh|zsh|ksh|dash|ash|fish|csh|tcsh)[-\d.]*$""")
private val BRACKET_PROMPT = Regex("""^\[.*]\s?$""")
private val PATH_PROMPT = Regex("""^[~/]\S*\s$""")
private val AT_SEPARATORS = Regex("""[:~/ \]]""")

/** 一段文字（已 trim）像不像 shell 提示符。与桌面版 `looksLikeShellPrompt`（后端 `shell_confidence` ≥0.7 档）一致。 */
internal fun looksLikeShellPrompt(raw: String): Boolean {
    val t = raw.trim()
    if (t.isEmpty() || t.codePointCount(0, t.length) > 200) return false
    if (PS_PROMPT.matches(t) && !t.contains("PS>>")) return true
    if (CMD_PROMPT.matches(t)) return true
    if (t.endsWith("❯") || t.endsWith("λ") || t.endsWith("»")) return true
    if (t.startsWith("➜")) return true
    if (t.endsWith(">") && t.contains('@') && !t.contains('<') && !t.contains(" >")) return true

    val last = t.last()
    if (last != '$' && last != '#' && last != '%') return false
    val body = t.dropLast(1)
    if (body.isBlank()) return true
    val prev = body.last()
    if (last == '%' && prev.isDigit()) return false
    if (last == '#' && (prev == '#' || prev == '=' || prev == '-')) return false
    if (last == '$' && prev == '$') return false

    val hasAt = body.contains('@')
    if (hasAt && AT_SEPARATORS.containsMatchIn(body)) return true
    if (BRACKET_PROMPT.matches(body)) return true
    if (SHELL_NAME_PROMPT.matches(body)) return true
    if (PATH_PROMPT.matches(body)) return true
    if (prev in "~/])─") return true
    if (hasAt && last == '$') return true
    return false
}

/** 光标前这段逻辑行里有没有一个提示符前缀（后面可能已经敲了命令）。 */
internal fun lineHasShellPrompt(before: String): Boolean {
    val s = before.trimEnd()
    if (s.isEmpty()) return false
    for (i in s.indices) {
        if (s[i] == ' ' && i > 0 && s[i - 1] != ' ' && looksLikeShellPrompt(s.substring(0, i))) return true
    }
    return looksLikeShellPrompt(s)
}

/** 终端此刻停在 shell 提示符上（光标被关掉的一定不是）。 */
internal fun atShellPrompt(snap: ScreenSnap): Boolean =
    !snap.cursorHidden && lineHasShellPrompt(snap.before)

/**
 * 「换行」键该发 `ESC \r`（Meta+Enter）还是普通回车。Claude Code / Codex 等 Ink 程序把 `ESC \r`
 * 当「插入换行」；但在 shell 提示符上 bash 会把它当成切 vi 模式，vim 里 ESC 会退出插入模式。
 *
 * - shell 提示符 → 回车；
 * - 光标被关掉（Ink 程序，tmux 里跑也一样）→ `ESC \r`；
 * - 备用屏 + 光标可见（vim / less / htop / tmux 里的 shell）→ 回车；
 * - 普通屏 + 光标可见 + 不像提示符 → `ESC \r`。
 */
internal fun wantsMetaEnter(snap: ScreenSnap): Boolean {
    if (atShellPrompt(snap)) return false
    return snap.cursorHidden || !snap.altScreen
}

internal const val META_ENTER = "\u001b\r"

// ---- AI CLI 识别 ----

internal object AiCli {
    /** 只看屏幕最下面这么多行：状态行、输入框、确认菜单都贴着底部。 */
    const val TAIL_LINES = 14

    private val WORKING = listOf(
        Regex("""esc to interrupt""", RegexOption.IGNORE_CASE),            // Claude Code / Codex
        Regex("""esc to cancel, \d+s""", RegexOption.IGNORE_CASE),         // Gemini CLI
    )

    private val APPROVAL = listOf(
        Regex("""do you want to (proceed|make this edit|create|run|allow)""", RegexOption.IGNORE_CASE),
        Regex("""would you like to (run|make|apply)""", RegexOption.IGNORE_CASE),
        Regex("""allow (this )?(command|execution)\??""", RegexOption.IGNORE_CASE),
        Regex("""apply this change\?""", RegexOption.IGNORE_CASE),
        // 选项菜单：`❯ 1. Yes` / `› 1. Yes, proceed` / `● 1. Yes, allow once`
        Regex("""[❯›●>]\s*1\.\s*yes""", RegexOption.IGNORE_CASE),
    )

    /** 名字 → 认得出它的字样（底部状态行 / 输入框提示，这些不会出现在普通命令输出里）。 */
    private val NAMES = listOf(
        "Claude Code" to listOf(
            "claude code", "? for shortcuts", "shift+tab to cycle", "accept edits on",
            "bypass permissions on", "plan mode on", "ctrl+r to expand",
        ),
        // Gemini 在 Codex 前面：两者的状态行都有「xx% context left」，Gemini 的模型名更独特。
        "Gemini CLI" to listOf("gemini cli", "type your message or @", "gemini-"),
        "Codex" to listOf("codex", "⏎ send", "ctrl+j newline", "⌃j newline"),
    )

    fun classify(snap: ScreenSnap): AiCliStatus? {
        if (atShellPrompt(snap)) return null
        val tail = snap.lines.takeLast(TAIL_LINES)
        if (tail.isEmpty()) return null
        val text = tail.joinToString("\n")
        val lower = text.lowercase()
        val name = NAMES.firstOrNull { (_, marks) -> marks.any { lower.contains(it) } }?.first

        val state = when {
            APPROVAL.any { it.containsMatchIn(text) } -> AiCliState.APPROVAL
            WORKING.any { it.containsMatchIn(text) } -> AiCliState.WORKING
            else -> AiCliState.IDLE
        }
        return when {
            name != null -> AiCliStatus(name, state)
            // 叫不出名字：「esc to interrupt」这类字样本身就够独特，照样报「在干活」；
            // 等输入 / 等确认的判断太容易被普通输出撞上，没有名字就不报。
            state == AiCliState.WORKING -> AiCliStatus("AI CLI", state)
            // 确认菜单只在 Ink 程序（光标关着）里才算数：`> 1. yes` 也可能就是一段日志。
            state == AiCliState.APPROVAL && snap.cursorHidden -> AiCliStatus("AI CLI", state)
            else -> null
        }
    }

    fun label(s: AiCliStatus): String = when (s.state) {
        AiCliState.WORKING -> "${s.name} 工作中"
        AiCliState.APPROVAL -> "${s.name} 等你确认"
        AiCliState.IDLE -> "${s.name} 等待输入"
    }
}

// ---- 状态栏的资源快照（桌面版 StatusBar.tsx 的 parseStats / 显示） ----

internal data class HostStats(
    val cpuPct: Double? = null,
    val cpus: Int? = null,
    val load: String? = null,
    val memTotal: Long? = null,
    val memAvail: Long? = null,
    val diskTotal: Long? = null,
    val diskUsed: Long? = null,
) {
    val memPct: Int? get() = if (memTotal != null && memAvail != null && memTotal > 0)
        (((memTotal - memAvail).toDouble() / memTotal) * 100).toInt().coerceIn(0, 100) else null
    val diskPct: Int? get() = if (diskTotal != null && diskUsed != null && diskTotal > 0)
        ((diskUsed.toDouble() / diskTotal) * 100).toInt().coerceIn(0, 100) else null

    /** 全缺（非 Linux、脚本没输出）：状态栏不显示这一段。 */
    val isEmpty: Boolean get() = cpuPct == null && memPct == null && diskPct == null

    companion object {
        fun parse(raw: Map<String, String>): HostStats = HostStats(
            cpuPct = raw["CPU_PCT"]?.toDoubleOrNull()?.takeIf { it.isFinite() },
            cpus = raw["CPUS"]?.toIntOrNull(),
            load = raw["LOAD"],
            memTotal = raw["MEM_TOTAL"]?.toLongOrNull(),
            memAvail = raw["MEM_AVAIL"]?.toLongOrNull(),
            diskTotal = raw["DISK_TOTAL"]?.toLongOrNull(),
            diskUsed = raw["DISK_USED"]?.toLongOrNull(),
        )
    }
}

/** 字节数的短写：`3.1G` / `512M`，状态栏寸土寸金。 */
internal fun shortBytes(n: Long): String {
    val units = listOf("B", "K", "M", "G", "T", "P")
    var v = n.toDouble()
    var i = 0
    while (v >= 1024 && i < units.size - 1) {
        v /= 1024
        i++
    }
    return if (v >= 10 || i == 0) "${v.toLong()}${units[i]}" else String.format(java.util.Locale.ROOT, "%.1f%s", v, units[i])
}

/** 心跳的「多久以前」：`3s` / `2m` / `1h`。 */
internal fun pulseAge(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m"
        else -> "${s / 3600}h"
    }
}
