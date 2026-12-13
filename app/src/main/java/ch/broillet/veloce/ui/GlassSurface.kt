package ch.broillet.veloce.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val LocalGlassOpacity = staticCompositionLocalOf { .76f }
internal val CarPanelShape = RoundedCornerShape(28.dp)
internal val CarItemShape = RoundedCornerShape(20.dp)
internal val CarAppIconShape = RoundedCornerShape(26)

internal class GlassBackdrop(val source: GraphicsLayer, val blurred: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

private val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

@Composable
internal fun CarGlassScene(content: @Composable (GlassBackdrop) -> Unit) {
    val source = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    val radius = with(LocalDensity.current) { 20.dp.toPx() }
    SideEffect { blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp) }
    val backdrop = remember(source, blurred) { GlassBackdrop(source, blurred) }
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) { content(backdrop) }
}

internal fun Modifier.glassSource(backdrop: GlassBackdrop): Modifier =
    onGloballyPositioned { backdrop.origin = it.positionInRoot() }.drawWithContent {
        backdrop.source.record { this@drawWithContent.drawContent() }
        backdrop.blurred.record { drawLayer(backdrop.source) }
        drawLayer(backdrop.source)
    }

@Composable
internal fun Modifier.carEntrance(destination: Any?): Modifier {
    val progress = remember(destination) { Animatable(.75f) }
    LaunchedEffect(progress) {
        progress.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
    }
    return graphicsLayer {
        alpha = progress.value
    }
}

@Composable
internal fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CarPanelShape,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    opacity: Float = LocalGlassOpacity.current,
    interactionSource: MutableInteractionSource? = null,
    containerColor: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactions = interactionSource ?: remember { MutableInteractionSource() }
    val pressed = if (onClick != null || interactionSource != null) interactions.collectIsPressedAsState().value else false
    val scale by animateFloatAsState(if (pressed) .98f else 1f, spring(dampingRatio = 1f, stiffness = 650f), label = "Surface press")
    val colors = MaterialTheme.colorScheme
    val backdrop = LocalGlassBackdrop.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val fill by androidx.compose.animation.animateColorAsState(when {
        containerColor != Color.Unspecified -> containerColor
        selected -> colors.secondaryContainer
        else -> colors.surfaceContainerHigh
    }.copy(alpha = if (selected) .88f else opacity), tween(180), label = "Surface tone")
    val decorated = modifier.graphicsLayer { scaleX = scale; scaleY = scale }.onFocusChanged { focused = it.hasFocus }
        .then(if (focused) Modifier.border(2.dp, colors.primary, shape) else Modifier)
    val body: @Composable () -> Unit = {
        Box(Modifier.onGloballyPositioned { origin = it.positionInRoot() }, propagateMinConstraints = true) {
            Box(Modifier.matchParentSize().drawWithCache {
                val sheen = Brush.linearGradient(listOf(Color.White.copy(alpha = .07f), Color.Transparent, colors.primary.copy(alpha = .025f)))
                onDrawBehind {
                    if (backdrop != null && opacity > 0f && fill.alpha < 1f) {
                        val offset = backdrop.origin - origin
                        translate(offset.x, offset.y) { drawLayer(backdrop.blurred) }
                    }
                    drawRect(fill)
                    if (opacity > 0f) drawRect(sheen)
                }
            })
            CompositionLocalProvider(LocalGlassBackdrop provides null) {
                Box(Modifier.graphicsLayer { alpha = if (enabled) 1f else .38f }, content = content)
            }
        }
    }
    val contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface
    val edge = if (opacity > 0f) BorderStroke(.75.dp, Brush.linearGradient(listOf(
        Color.White.copy(alpha = if (selected) .3f else .18f), colors.onSurface.copy(alpha = .035f), colors.primary.copy(alpha = .1f)))) else null
    if (onClick == null) Surface(decorated, shape, Color.Transparent, contentColor = contentColor, border = edge, content = body)
    else Surface(onClick = onClick, modifier = decorated, enabled = enabled, shape = shape,
        interactionSource = interactions, color = Color.Transparent, contentColor = contentColor, border = edge, content = body)
}

@Composable
internal fun GlassIconButton(
    symbol: CarSymbol,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 68.dp,
    iconSize: Dp = 30.dp,
    opacity: Float = LocalGlassOpacity.current,
    prominent: Boolean = false,
    rotating: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) size * .32f else size / 2,
        spring(1f, 650f), label = "Icon button shape")
    val rotation = if (rotating) rememberInfiniteTransition(label = "Refresh").animateFloat(0f, 360f,
        infiniteRepeatable(tween(900, easing = LinearEasing)), label = "Refresh rotation") else rememberUpdatedState(0f)
    val shape = RoundedCornerShape(corner)
    val fill = when {
        prominent -> lerp(colors.surfaceContainerHigh, colors.primary, .2f)
        selected -> colors.secondaryContainer
        else -> colors.surfaceContainerHigh
    }
    val ink = when {
        prominent -> colors.onSurface
        selected -> colors.onSecondaryContainer
        else -> colors.onSurfaceVariant
    }
    GlassSurface(modifier.size(size).semantics {
        contentDescription = label
        role = Role.Button
        this.selected = selected
    }, onClick = onClick, enabled = enabled, shape = shape, selected = selected, interactionSource = interactions,
        opacity = if (prominent) .58f else opacity, containerColor = fill) {
        CarGlyph(symbol, Modifier.size(iconSize).align(Alignment.Center).graphicsLayer { rotationZ = rotation.value }, ink)
    }
}

@Composable
internal fun Modifier.cabinBackground(): Modifier {
    val colors = MaterialTheme.colorScheme
    return drawWithCache {
        val light = Brush.radialGradient(listOf(colors.primary.copy(alpha = .12f), Color.Transparent),
            Offset(size.width * .8f, 0f), maxOf(size.width, size.height) * .85f)
        val glow = Brush.radialGradient(listOf(colors.tertiary.copy(alpha = .07f), Color.Transparent),
            Offset(0f, size.height), maxOf(size.width, size.height) * .7f)
        val base = Brush.verticalGradient(listOf(colors.surfaceContainerLowest, colors.background))
        onDrawBehind {
            drawRect(base)
            drawRect(light)
            drawRect(glow)
        }
    }
}
