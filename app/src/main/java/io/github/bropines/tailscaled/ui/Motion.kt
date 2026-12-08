package io.github.bropines.tailscaled.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit

/*
 * The app's small motions, in one place so they move alike: figures that roll to their new value
 * (an odometer), and a swap that pops one thing out and the next in on a spring (copy → tick).
 * Every one runs on Compose's animation clock, which follows the system's animator duration
 * scale: with animations turned off in Android's settings they jump straight to the end.
 */

/** A soft spring for things that move a short way: settles fast, overshoots a touch. */
internal fun <T> softSpring() = spring<T>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)

/** A springier one for something that appears: a tick, a new bar. */
internal fun <T> popSpring() = spring<T>(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium)

/**
 * [text] where each digit rolls to its new value — up when the number grew, down when it fell —
 * and every other character changes in place. Meant for figures that change while looked at: a
 * latency, a count, an amount of traffic. The width follows the text, each character its own.
 */
@Composable
internal fun RollingText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    fontSize: TextUnit = TextUnit.Unspecified,
) {
    var previous by remember { mutableStateOf(text) }
    val up = remember(text) {
        val before = previous.filter { it.isDigit() }.toBigIntegerOrNull()
        val now = text.filter { it.isDigit() }.toBigIntegerOrNull()
        val grew = before == null || now == null || now >= before
        previous = text
        grew
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        // Keyed from the right, so "9 ms" → "10 ms" adds a digit at the left and the unit stays put.
        val chars = text.toList()
        chars.forEachIndexed { index, c ->
            val fromRight = chars.size - index
            androidx.compose.runtime.key(fromRight) {
                AnimatedContent(
                    targetState = c,
                    transitionSpec = { rollSpec(up, initialState.isDigit() || targetState.isDigit()) },
                    label = "rollingChar",
                ) { ch ->
                    Text(
                        ch.toString(),
                        style = style,
                        color = color,
                        fontWeight = fontWeight,
                        fontFamily = fontFamily,
                        fontSize = fontSize,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private fun AnimatedContentTransitionScope<Char>.rollSpec(up: Boolean, digit: Boolean): ContentTransform {
    if (!digit) return fadeIn(softSpring()) togetherWith fadeOut(softSpring())
    val dir = if (up) 1 else -1
    return (slideInVertically(softSpring<IntOffset>()) { h -> dir * h } + fadeIn(softSpring())) togetherWith
        (slideOutVertically(softSpring<IntOffset>()) { h -> -dir * h } + fadeOut(softSpring())) using
        SizeTransform(clip = true)
}

/**
 * [content] for [state], the old one shrinking away as the new one pops in on a spring: the
 * copy icon becoming a tick and back, an icon that changes with a state.
 */
@Composable
internal fun <T> PopSwap(
    state: T,
    modifier: Modifier = Modifier,
    label: String = "popSwap",
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = state,
        modifier = modifier,
        contentAlignment = Alignment.Center,
        transitionSpec = {
            (scaleIn(popSpring(), initialScale = 0.4f) + fadeIn(softSpring())) togetherWith
                (scaleOut(softSpring(), targetScale = 0.4f) + fadeOut(softSpring())) using
                SizeTransform(clip = false)
        },
        label = label,
    ) { content(it) }
}
