package io.redpotify.app.ui.theme

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.text.BidiFormatter
import java.util.Locale

/**
 * BiDi utilities ported from RedTube for clean mixed RTL Persian + LTR English rendering
 * of song titles, artist names, timestamps, and counts.
 */
object BidiUtils {
    private const val FSI = "\u2068"
    private const val PDI = "\u2069"
    private const val LRI = "\u2066"

    fun isRtlText(text: String): Boolean {
        if (text.isBlank()) return false
        var rtlCount = 0
        var ltrCount = 0
        var firstStrongRtl: Boolean? = null

        for (ch in text) {
            when (Character.getDirectionality(ch)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> {
                    rtlCount++
                    if (firstStrongRtl == null) firstStrongRtl = true
                }
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> {
                    ltrCount++
                    if (firstStrongRtl == null) firstStrongRtl = false
                }
            }
        }
        if (rtlCount == 0) return false
        if (firstStrongRtl == true) return true
        return rtlCount >= ltrCount
    }

    fun isolate(text: String): String = if (text.isEmpty()) text else "$FSI$text$PDI"

    fun ltr(text: String): String = if (text.isEmpty()) text else "$LRI$text$PDI"

    fun formatDurationMs(durationMs: Long): String {
        if (durationMs <= 0L) return ltr("0:00")
        val totalSeconds = durationMs / 1000L
        val h = totalSeconds / 3600L
        val m = (totalSeconds % 3600L) / 60L
        val s = totalSeconds % 60L
        val raw = if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
        return ltr(raw)
    }

    fun formatBidi(text: String, isRtl: Boolean): String =
        BidiFormatter.getInstance(isRtl).unicodeWrap(text)
}

@Composable
fun BidiText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    fillWidth: Boolean = false
) {
    val isRtl = remember(text) { BidiUtils.isRtlText(text) }
    val resolvedStyle = remember(style, isRtl) {
        style.copy(textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr)
    }
    Text(
        text = text,
        style = resolvedStyle,
        color = color,
        textAlign = if (fillWidth) {
            if (isRtl) TextAlign.Right else TextAlign.Left
        } else {
            TextAlign.Unspecified
        },
        maxLines = maxLines,
        overflow = overflow,
        modifier = if (fillWidth) modifier.fillMaxWidth() else modifier
    )
}
