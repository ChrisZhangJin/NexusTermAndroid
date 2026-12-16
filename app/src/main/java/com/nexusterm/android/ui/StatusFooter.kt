package com.nexusterm.android.ui

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/*
 * 终端底部的状态行（桌面版 StatusBar.tsx 的手机缩写），和快捷键栏共用底部那块地方：
 * 键栏在时显示键栏，键栏收起后这里露出来（[TerminalKeyBarState.reservedHeight]）。
 *
 * 内容分几段：链路状态 + 心跳、前台 AI CLI 的状态、远端 CPU / 内存 / 磁盘。屏幕够宽就一行
 * 摆完；摆不下时左右滑动切换，按段吸附，两头有 ‹ › 提示还有内容。点一下（不滑动）呼出键栏。
 */

/** 状态行的高度：键栏收起后终端底部留给它的空间。 */
val StatusFooterHeight: Dp = 18.dp

private val FooterBackground = Color(0xFF17171A)

private val Dim = Color(0xFF8A8A92)
private val Ok = Color(0xFF5DCAA5)
private val Warn = Color(0xFFE5B454)
private val Bad = Color(0xFFE5675C)
private val FooterSize = 10.sp

/** 心跳超过这么久没来就把它画暗：不让「上次的余辉」看起来像链路还活着（与桌面版一致）。 */
private const val PULSE_STALE_MS = 90_000L

@Composable
private fun FooterText(text: String, color: Color = Dim, modifier: Modifier = Modifier) {
    Text(
        text,
        color = color,
        fontSize = FooterSize,
        lineHeight = FooterSize,
        fontFamily = FontFamily.Monospace,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** 每秒走一次的「现在」，给心跳的「多久以前」用。 */
@Composable
private fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = SystemClock.elapsedRealtime()
        }
    }
    return now
}

@Composable
private fun LinkSegment(handle: TerminalHandle, link: LiveTabStatus) {
    val (dot, word) = when (link) {
        LiveTabStatus.CONNECTED -> Ok to "已连接"
        LiveTabStatus.RECONNECTING -> Warn to "重连中"
        LiveTabStatus.CLOSED -> Bad to "已断开"
    }
    Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
    Spacer(Modifier.width(4.dp))
    FooterText(word, if (link == LiveTabStatus.CONNECTED) Dim else dot)

    val pulse = handle.lastPulseAt
    if (pulse != null && link == LiveTabStatus.CONNECTED) {
        val age = rememberNow() - pulse
        Spacer(Modifier.width(4.dp))
        FooterText("♥${pulseAge(age)}", if (age > PULSE_STALE_MS) Dim.copy(alpha = 0.5f) else Ok)
    }

}

@Composable
private fun AiSegment(ai: AiCliStatus) {
    val color = when (ai.state) {
        AiCliState.WORKING -> Warn
        AiCliState.APPROVAL -> Bad
        AiCliState.IDLE -> Ok
    }
    // 干活时呼吸闪烁，一眼分得出「还在跑」和「停下来了」。
    val alpha = if (ai.state == AiCliState.WORKING) {
        val t = rememberInfiniteTransition(label = "aiWorking")
        t.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
            label = "aiWorkingAlpha",
        ).value
    } else {
        1f
    }
    val icon = when (ai.state) {
        AiCliState.WORKING -> "✻ "
        AiCliState.APPROVAL -> "? "
        AiCliState.IDLE -> "› "
    }
    FooterText(icon + AiCli.label(ai), color, Modifier.alpha(alpha))
}

@Composable
private fun StatsSegment(s: HostStats) {
    fun level(p: Int?) = when {
        p == null -> Dim
        p >= 90 -> Bad
        p >= 75 -> Warn
        else -> Dim
    }
    s.cpuPct?.let { FooterText("CPU ${it.toInt()}%", level(it.toInt())) }
    s.memPct?.let {
        Spacer(Modifier.width(6.dp))
        FooterText("内存 $it%", level(it))
    }
    s.diskPct?.let {
        Spacer(Modifier.width(6.dp))
        FooterText("盘 $it%", level(it))
    }
}

@Composable
internal fun StatusFooter(
    handle: TerminalHandle,
    link: LiveTabStatus,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ai = handle.aiCli?.takeIf { link == LiveTabStatus.CONNECTED }
    val stats = handle.stats?.takeIf { !it.isEmpty && link == LiveTabStatus.CONNECTED }
    val list = rememberLazyListState()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(StatusFooterHeight)
            .background(FooterBackground)
            .pointerInput(onTap) { detectTapGestures { onTap() } },
    ) {
        LazyRow(
            state = list,
            flingBehavior = rememberSnapFlingBehavior(list),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(horizontal = 10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item("link") { SegmentRow { LinkSegment(handle, link) } }
            if (ai != null) item("ai") { SegmentRow { AiSegment(ai) } }
            if (stats != null) item("stats") { SegmentRow { StatsSegment(stats) } }
        }
        // 一行摆不下时两头的提示：那边还有，滑过去看。
        if (list.canScrollBackward) EdgeHint("‹", Modifier.align(Alignment.CenterStart))
        if (list.canScrollForward) EdgeHint("›", Modifier.align(Alignment.CenterEnd))
    }
}

@Composable
private fun SegmentRow(content: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
private fun EdgeHint(glyph: String, modifier: Modifier) {
    Box(modifier.height(StatusFooterHeight).background(FooterBackground).padding(horizontal = 3.dp)) {
        FooterText(glyph, Ok, Modifier.align(Alignment.Center))
    }
}
