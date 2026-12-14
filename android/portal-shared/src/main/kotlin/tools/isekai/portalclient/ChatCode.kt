package tools.isekai.portalclient

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A piece of a chat reply: ordinary text, or a fenced code block. */
internal sealed interface ReplyPart {
    data class Prose(val text: String) : ReplyPart

    /** [lang] is the word after the opening fence ("diff", "kotlin"), or "". */
    data class Code(val lang: String, val code: String) : ReplyPart
}

/**
 * Splits a reply on Markdown code fences: a line starting with ``` opens a
 * block (the rest of the line names the language) and a line of only
 * backticks closes it. A block still open at the end counts as code, so a
 * reply that is still streaming doesn't jump from the body font to the code
 * font when the closing fence arrives.
 */
internal fun splitReply(text: String): List<ReplyPart> {
    val parts = mutableListOf<ReplyPart>()
    val prose = StringBuilder()
    var code: StringBuilder? = null
    var lang = ""

    fun flushProse() {
        val p = prose.toString().trim('\n')
        if (p.isNotBlank()) parts += ReplyPart.Prose(p)
        prose.clear()
    }

    for (line in text.split('\n')) {
        val t = line.trim()
        val open = code
        when {
            open == null && t.startsWith("```") -> {
                flushProse()
                lang = t.trimStart('`').trim()
                code = StringBuilder()
            }
            open != null && t.startsWith("```") && t.all { it == '`' } -> {
                parts += ReplyPart.Code(lang, open.toString().removeSuffix("\n"))
                code = null
            }
            open != null -> open.append(line).append('\n')
            else -> prose.append(line).append('\n')
        }
    }
    val open = code
    if (open != null) parts += ReplyPart.Code(lang, open.toString().removeSuffix("\n")) else flushProse()
    return parts
}

private val CodeStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp)
private val DiffAdded = Color(0x296FD08C)
private val DiffRemoved = Color(0x29FF8A80)

/** Puts [text] on the clipboard. Android 13 and later confirm it on screen. */
internal fun copyText(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * Press and hold [content] for a menu with Copy, which puts [text] on the
 * clipboard as it came (for a reply: Markdown and code fences included, so
 * it pastes into a note or another chat as written). The way the Claude app
 * does it, rather than a button under every message. A tap on a button
 * inside (a code block's own Copy) stays that button's; a sideways scroll
 * in a code block still scrolls.
 *
 * [enabled] false (a reply still streaming) leaves [content] as it is.
 */
@Composable
internal fun LongPressCopy(text: String, enabled: Boolean, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    // Where the press was, inside this message; null while the menu is shut.
    var pressedAt by remember { mutableStateOf<Offset?>(null) }
    var height by remember { mutableIntStateOf(0) }
    Box(
        Modifier
            .onSizeChanged { height = it.height }
            .pointerInput(text) {
                detectTapGestures(onLongPress = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    pressedAt = it
                })
            },
    ) {
        content()
        // A menu opens below its anchor, here the whole message: move it up
        // to where the finger is, so a long reply's menu is not off screen.
        val at = pressedAt
        DropdownMenu(
            expanded = at != null,
            onDismissRequest = { pressedAt = null },
            offset = with(density) {
                if (at == null) DpOffset.Zero else DpOffset(at.x.toDp(), (at.y - height).toDp())
            },
        ) {
            DropdownMenuItem(
                text = { Text("Copy") },
                onClick = {
                    copyText(context, "Message", text)
                    pressedAt = null
                },
            )
        }
    }
}

/**
 * A code block in a reply: a header with the language and a Copy button,
 * then the code in a monospace font smaller than the body text. Long lines
 * scroll sideways instead of wrapping, and in a diff added and removed lines
 * are tinted green and red.
 */
@Composable
internal fun CodeBlock(lang: String, code: String) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(10.dp)
    val isDiff = lang.equals("diff", ignoreCase = true) || lang.equals("patch", ignoreCase = true)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .background(IsekaiColors.NavyDeep, shape),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(lang.ifEmpty { "code" }, style = CodeStyle, color = IsekaiColors.TextMuted)
            TextButton(onClick = { copyText(context, "Code", code) }) {
                Text("Copy", style = MaterialTheme.typography.labelMedium)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val boxWidth = maxWidth
            Column(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                // Every line as wide as the longest (or the box), so a diff
                // line's tint runs the full width of the block.
                Column(Modifier.width(IntrinsicSize.Max).widthIn(min = boxWidth)) {
                    for (line in code.split('\n')) {
                        val (bg, fg) = when {
                            !isDiff -> Color.Transparent to MaterialTheme.colorScheme.onSurface
                            line.startsWith("+++") || line.startsWith("---") -> Color.Transparent to IsekaiColors.TextMuted
                            line.startsWith("@@") -> Color.Transparent to IsekaiColors.Mint
                            line.startsWith("+") -> DiffAdded to Color(0xFFC4F2D2)
                            line.startsWith("-") -> DiffRemoved to Color(0xFFFFC9C3)
                            else -> Color.Transparent to MaterialTheme.colorScheme.onSurface
                        }
                        Text(
                            line.ifEmpty { " " },
                            style = CodeStyle,
                            color = fg,
                            softWrap = false,
                            modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 12.dp),
                        )
                    }
                }
            }
        }
    }
}
