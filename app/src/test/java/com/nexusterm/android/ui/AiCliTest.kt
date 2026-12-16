package com.nexusterm.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiCliTest {
    private fun snap(vararg lines: String, hidden: Boolean = true, alt: Boolean = false, before: String = "") =
        ScreenSnap(hidden, alt, before, lines.toList())

    // ---- 提示符（与桌面版 shiftEnter.test.ts 的用例一致） ----

    @Test fun shellPrompts() {
        listOf(
            "chris@host:~$", "[root@web01 ~]#", "bash-5.1$", "/ #", "~/p %", "➜  repo git:(main)",
            "~/code ❯", "PS C:\\Users\\me>", "C:\\Windows>", "user@host ~>", "$", "#",
        ).forEach { assertTrue(it, looksLikeShellPrompt(it)) }
    }

    @Test fun inkInputBoxesAreNotPrompts() {
        listOf(">", "│ >", "> ", "50%", "####", "echo a #", "price: 5$$").forEach {
            assertFalse(it, looksLikeShellPrompt(it))
        }
    }

    @Test fun promptWithTypedCommand() {
        assertTrue(lineHasShellPrompt("chris@host:~$ git status"))
        assertFalse(lineHasShellPrompt("│ > fix the bug"))
    }

    // ---- 换行键 ----

    @Test fun metaEnterOnlyOutsideShellAndVim() {
        // Claude Code：普通屏、光标关着
        assertTrue(wantsMetaEnter(snap("│ > hello", before = "│ > hello")))
        // shell 提示符
        assertFalse(wantsMetaEnter(snap(hidden = false, before = "chris@host:~$ ls")))
        // vim 插入模式：备用屏、光标可见
        assertFalse(wantsMetaEnter(snap(hidden = false, alt = true, before = "some text")))
        // tmux 里的 Claude Code：备用屏但光标关着
        assertTrue(wantsMetaEnter(snap(alt = true, before = "> ")))
    }

    // ---- AI CLI 状态 ----

    @Test fun claudeCodeStates() {
        assertEquals(
            AiCliStatus("Claude Code", AiCliState.WORKING),
            AiCli.classify(snap("✻ Pondering… (12s · ↑ 1.2k tokens · esc to interrupt)", "> ", "? for shortcuts")),
        )
        assertEquals(
            AiCliStatus("Claude Code", AiCliState.IDLE),
            AiCli.classify(snap("╭────╮", "│ >  │", "╰────╯", "  ? for shortcuts")),
        )
        assertEquals(
            AiCliStatus("Claude Code", AiCliState.APPROVAL),
            AiCli.classify(snap("Do you want to proceed?", "❯ 1. Yes", "  2. No", "⏵⏵ accept edits on (shift+tab to cycle)")),
        )
    }

    @Test fun codexAndGemini() {
        assertEquals(
            AiCliStatus("Codex", AiCliState.WORKING),
            AiCli.classify(snap("• Working (5s • esc to interrupt)", "▌ ", "⏎ send   ⌃J newline")),
        )
        assertEquals(
            AiCliStatus("Gemini CLI", AiCliState.WORKING),
            AiCli.classify(snap("⠋ Thinking (esc to cancel, 4s)", "> Type your message or @path/to/file")),
        )
        assertEquals(
            AiCliStatus("Gemini CLI", AiCliState.IDLE),
            AiCli.classify(snap("> Type your message or @path/to/file", "gemini-2.5-pro (98% context left)")),
        )
    }

    @Test fun unknownCliStillReportsWorking() {
        assertEquals(AiCliStatus("AI CLI", AiCliState.WORKING), AiCli.classify(snap("Running… esc to interrupt")))
    }

    @Test fun ordinaryOutputIsNothing() {
        assertNull(AiCli.classify(snap("total 8", "drwxr-xr-x codex", hidden = false, before = "chris@host:~$ ")))
        // 一段日志里恰好有 `> 1. yes`，光标却开着：不算确认菜单
        assertNull(AiCli.classify(snap("> 1. yes", hidden = false, before = "")))
        assertNull(AiCli.classify(snap()))
    }

    @Test fun backAtPromptClearsStatus() {
        // 退出 Claude Code 之后，它最后一屏还留在上面，但光标已经回到提示符
        assertNull(AiCli.classify(snap("? for shortcuts", "chris@host:~$", hidden = false, before = "chris@host:~$ ")))
    }

    // ---- 资源 ----

    @Test fun statsParseAndFormat() {
        val s = HostStats.parse(
            mapOf(
                "CPU_PCT" to "12.5", "CPUS" to "4", "MEM_TOTAL" to "8000", "MEM_AVAIL" to "2000",
                "DISK_TOTAL" to "100", "DISK_USED" to "45",
            ),
        )
        assertEquals(12.5, s.cpuPct!!, 0.001)
        assertEquals(75, s.memPct)
        assertEquals(45, s.diskPct)
        assertTrue(HostStats.parse(emptyMap()).isEmpty)
        assertEquals("3.1G", shortBytes(3_328_599_654L))
        assertEquals("512M", shortBytes(512L * 1024 * 1024))
        assertEquals("12s", pulseAge(12_400))
        assertEquals("2m", pulseAge(150_000))
    }
}
