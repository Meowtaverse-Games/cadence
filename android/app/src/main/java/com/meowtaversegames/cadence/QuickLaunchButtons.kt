package com.meowtaversegames.cadence

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun QuickLaunchButtons(kinds: List<QuickLaunchKind>, animatorScale: Float,
    onLaunch: (QuickLaunchKind) -> Unit, modifier: Modifier = Modifier) {
    // Compose's animation clock already applies the system duration scale. Read it only in
    // drawing/layer lambdas so the home and its lists do not recompose on every frame.
    val clock = if (animatorScale == 0f) remember { mutableFloatStateOf(0f) } else {
        val transition = rememberInfiniteTransition(label = "quick launch")
        transition.animateFloat(0f, 9600f, infiniteRepeatable(tween(9600, easing = LinearEasing)), label = "orb clock")
    }
    val motionScale = if (animatorScale == 0f) 0f else 1f
    Column(modifier.padding(vertical = (QuickLaunchStyle.haloExtentDp + QuickLaunchStyle.driftDp).dp),
        verticalArrangement = Arrangement.spacedBy(QuickLaunchStyle.gapDp.dp)) {
        kinds.forEach { kind ->
            QuickLaunchOrb(kind, { quickLaunchMotion(clock.value, kind, motionScale) }, animatorScale, onLaunch)
        }
    }
}

@Composable
private fun QuickLaunchOrb(kind: QuickLaunchKind, motion: () -> QuickLaunchMotion,
    animatorScale: Float, onLaunch: (QuickLaunchKind) -> Unit) {
    val colors = LocalHomeColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) QuickLaunchStyle.pressedScale else 1f,
        tween(if (animatorScale == 0f) 0 else 140), label = "orb press")
    Box(Modifier.size(QuickLaunchStyle.diameterDp.dp).graphicsLayer {
        translationY = motion().offsetDp.dp.toPx()
        scaleX = scale.value; scaleY = scale.value
    }.drawWithCache {
        val radius = size.minDimension / 2
        val outer = radius + QuickLaunchStyle.haloExtentDp.dp.toPx()
        val brush = Brush.radialGradient(0f to Color.Transparent,
            radius / outer * .85f to colors.accent, radius / outer to colors.accent,
            1f to Color.Transparent, center = Offset(size.width / 2, size.height / 2), radius = outer)
        onDrawBehind {
            drawCircle(brush, radius = outer,
                alpha = if (pressed) QuickLaunchStyle.haloMaxAlpha else motion().haloAlpha)
        }
    }.clip(CircleShape)
        .drawWithCache {
            val radius = size.minDimension / 2
            val highlight = Brush.radialGradient(
                listOf(colors.text.copy(alpha = QuickLaunchStyle.highlightAlpha), Color.Transparent),
                center = Offset(size.width * .27f, size.height * .22f), radius = size.width * .8f)
            val edge = Brush.verticalGradient(listOf(colors.text.copy(alpha = QuickLaunchStyle.borderTopAlpha),
                colors.text.copy(alpha = QuickLaunchStyle.borderBottomAlpha)))
            val stroke = QuickLaunchStyle.borderDp.dp.toPx()
            val plate = Color(0xFF000000.toInt() or QuickLaunchStyle.plateRgb(colors.darkText))
            onDrawBehind {
                drawCircle(plate.copy(alpha = QuickLaunchStyle.plateAlpha))
                drawCircle(highlight)
                drawCircle(edge, radius = radius - stroke / 2, style = Stroke(stroke))
            }
        }
        .semantics { contentDescription = kind.label }
        .clickable(interactionSource = interaction, indication = null, role = Role.Button) { onLaunch(kind) }) {
        Canvas(Modifier.fillMaxSize()) {
            val side = QuickLaunchStyle.symbolDp.dp.toPx()
            val line = QuickLaunchStyle.symbolStrokeDp.dp.toPx()
            val stroke = Stroke(line, cap = StrokeCap.Round, join = StrokeJoin.Round)
            translate((size.width - side) / 2, (size.height - side) / 2) {
                if (kind == QuickLaunchKind.BROWSER) {
                    drawCircle(colors.text, side * .46f, Offset(side / 2, side / 2), style = stroke)
                    drawOval(colors.text, Offset(side * .29f, side * .04f), Size(side * .42f, side * .92f), style = stroke)
                    drawLine(colors.text, Offset(side * .06f, side / 2), Offset(side * .94f, side / 2), line, StrokeCap.Round)
                    drawArc(colors.text, 0f, 180f, false, Offset(side * .12f, side * .15f), Size(side * .76f, side * .22f), style = stroke)
                } else {
                    val body = Path().apply {
                        moveTo(side * .08f, side * .29f); lineTo(side * .28f, side * .29f)
                        lineTo(side * .36f, side * .14f); lineTo(side * .64f, side * .14f)
                        lineTo(side * .72f, side * .29f); lineTo(side * .92f, side * .29f)
                        lineTo(side * .92f, side * .83f); lineTo(side * .08f, side * .83f); close()
                    }
                    drawPath(body, colors.text, style = stroke)
                    drawCircle(colors.text, side * .18f, Offset(side * .5f, side * .55f), style = stroke)
                    drawCircle(colors.text, line / 2, Offset(side * .8f, side * .4f))
                }
            }
        }
    }
}
