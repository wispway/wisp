package com.wisp.app.ui.glass

import android.app.ActivityManager
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.wisp.app.ui.LocalWispColors
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Material quality tiers for the shared liquid-glass surface (PRD §3.6 D).
 * SOLID is an explicit, fully legible fallback for API 26-30, software canvases and low-RAM devices.
 */
enum class GlassTier { REFRACT, BLUR, SOLID }

fun glassTierFor(sdkInt: Int, hardwareAccelerated: Boolean, lowRamDevice: Boolean): GlassTier = when {
    !hardwareAccelerated || lowRamDevice || sdkInt < 31 -> GlassTier.SOLID
    sdkInt >= 33 -> GlassTier.REFRACT
    else -> GlassTier.BLUR
}

internal fun isLowRamDevice(ctx: android.content.Context): Boolean {
    val am = ctx.getSystemService(ActivityManager::class.java)
    return am?.isLowRamDevice == true
}

/** Pure function mirrored by the AGSL lens profile; unit-tested for bounded, non-inverting offsets. */
fun lensEdgeOffset(edgeDistancePx: Float, strengthPx: Float): Float {
    if (strengthPx <= 0f || edgeDistancePx < 0f) return 0f
    val bevel = (strengthPx * 1.35f).coerceAtLeast(1f)
    return (-strengthPx * exp(-edgeDistancePx / bevel)).toFloat()
}

@Immutable
data class LiquidGlassStyle(
    val tint: Color,
    val fallback: Color,
    val highlightTop: Color,
    val highlightBottom: Color,
    val shadowTint: Color,
)

@Composable
fun rememberLiquidGlassStyle(): LiquidGlassStyle {
    val c = LocalWispColors.current
    return remember(c) {
        if (c.dark) {
            LiquidGlassStyle(
                tint = Color(0xAD1A1C23),
                fallback = c.glass,
                highlightTop = Color(0x6BFFFFFF),
                highlightBottom = Color(0x14FFFFFF),
                shadowTint = Color(0x33000000),
            )
        } else {
            LiquidGlassStyle(
                tint = Color(0x93FFFFFF),
                fallback = Color(0xFFFFFFFF),
                highlightTop = Color(0xD9FFFFFF),
                highlightBottom = Color(0x2EFFFFFF),
                shadowTint = Color(0x1410263D),
            )
        }
    }
}

/** Holds one captured background layer and its screen placement. */
class WispGlassArea {
    var positionOnScreen: Offset = Offset.Unspecified
    var size: Size = Size.Unspecified
    var contentLayer: GraphicsLayer? = null
    var contentDrawing: Boolean = false
    val bounds: Rect?
        get() = if (positionOnScreen.isSpecified && size.isSpecified && size.width > 0f && size.height > 0f) {
            Rect(positionOnScreen, size)
        } else null
}

/** Owns background capture areas; glass nodes register lightweight draw-only invalidations. */
class WispGlassState {
    internal val areas = ArrayList<WispGlassArea>()
    internal val effectInvalidations = LinkedHashSet<() -> Unit>()

    internal fun addArea(area: WispGlassArea) {
        if (area !in areas) areas.add(area)
    }

    internal fun removeArea(area: WispGlassArea) {
        areas.remove(area)
    }

    internal fun notifyContentDrawn() {
        if (effectInvalidations.isEmpty()) return
        val snapshot = effectInvalidations.toList()
        for (cb in snapshot) cb()
    }
}

@Composable
fun rememberWispGlassState(): WispGlassState = remember { WispGlassState() }

val LocalWispGlassState = androidx.compose.runtime.staticCompositionLocalOf<WispGlassState?> { null }

/** Captures everything drawn inside this subtree into a shared hardware GraphicsLayer. */
fun Modifier.glassSource(state: WispGlassState): Modifier = this then GlassSourceElement(state)

private data class GlassSourceElement(val state: WispGlassState) : ModifierNodeElement<GlassSourceNode>() {
    override fun create(): GlassSourceNode = GlassSourceNode(state)
    override fun update(node: GlassSourceNode) { node.state = state }
    override fun InspectorInfo.inspectableProperties() { name = "glassSource" }
}

private class GlassSourceNode(var state: WispGlassState) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    GlobalPositionAwareModifierNode,
    DrawModifierNode {

    private val area = WispGlassArea()

    override fun onAttach() {
        state.addArea(area)
    }

    override fun onDetach() {
        state.removeArea(area)
        val layer = area.contentLayer
        area.contentLayer = null
        if (layer != null) runCatching { currentValueOf(LocalGraphicsContext).releaseGraphicsLayer(layer) }
        area.positionOnScreen = Offset.Unspecified
        area.size = Size.Unspecified
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val pos = coordinates.positionOnScreen()
        val sz = coordinates.size.toSize()
        if (pos != area.positionOnScreen || sz != area.size) {
            area.positionOnScreen = pos
            area.size = sz
            state.notifyContentDrawn()
        }
    }

    override fun ContentDrawScope.draw() {
        val hardware = drawContext.canvas.nativeCanvas.isHardwareAccelerated
        val tier = glassTierFor(Build.VERSION.SDK_INT, hardware, isLowRamDevice(currentValueOf(LocalContext)))
        if (tier == GlassTier.SOLID || area.positionOnScreen.isUnspecified || size.minDimension < 1f) {
            area.contentLayer?.let { layer ->
                area.contentLayer = null
                runCatching { currentValueOf(LocalGraphicsContext).releaseGraphicsLayer(layer) }
            }
            drawContent()
            return
        }
        area.contentDrawing = true
        try {
            val gc = currentValueOf(LocalGraphicsContext)
            val layer = area.contentLayer?.takeUnless { it.isReleased } ?: gc.createGraphicsLayer().also { area.contentLayer = it }
            val w = size.width.roundToInt().coerceAtLeast(1)
            val h = size.height.roundToInt().coerceAtLeast(1)
            layer.record(density = this, layoutDirection = this.layoutDirection, size = IntSize(w, h)) {
                this@draw.drawContent()
            }
            drawLayer(layer)
            // Notify glass nodes AFTER recording so their next draw sees the fresh layer.
            state.notifyContentDrawn()
        } finally {
            area.contentDrawing = false
        }
    }
}

/**
 * Liquid glass material drawn behind content: captures intersecting real background, applies lens
 * refraction (API 33+) or frosted blur (API 31-32), adds specular rim highlight and a tint that keeps
 * underlying text unreadable. Lists and body text should not use this modifier.
 */
fun Modifier.liquidGlass(
    state: WispGlassState,
    cornerRadius: Dp,
    style: LiquidGlassStyle,
    blurRadius: Dp = 18.dp,
    refraction: Dp = 11.dp,
    enabled: Boolean = true,
): Modifier = this
    .clip(RoundedCornerShape(cornerRadius))
    .then(LiquidGlassElement(state, cornerRadius, style, blurRadius, refraction, enabled))

private data class LiquidGlassElement(
    val state: WispGlassState,
    val cornerRadius: Dp,
    val style: LiquidGlassStyle,
    val blurRadius: Dp,
    val refraction: Dp,
    val enabled: Boolean,
) : ModifierNodeElement<LiquidGlassNode>() {
    override fun create() = LiquidGlassNode(state, cornerRadius, style, blurRadius, refraction, enabled)
    override fun update(node: LiquidGlassNode) {
        node.state = state
        node.cornerRadius = cornerRadius
        node.style = style
        node.blurRadius = blurRadius
        node.refraction = refraction
        node.enabled = enabled
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "liquidGlass"
        properties["cornerRadius"] = cornerRadius
    }
}

private class LiquidGlassNode(
    var state: WispGlassState,
    var cornerRadius: Dp,
    var style: LiquidGlassStyle,
    var blurRadius: Dp,
    var refraction: Dp,
    var enabled: Boolean,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    GlobalPositionAwareModifierNode,
    DrawModifierNode {

    private var positionOnScreen: Offset = Offset.Unspecified
    private var nodeSize: Size = Size.Unspecified
    private var tempLayer: GraphicsLayer? = null
    private var cachedComposeEffect: RenderEffect? = null
    private var effectKey: String = ""
    private val invalidator: () -> Unit = { invalidateDraw() }

    override fun onAttach() {
        state.effectInvalidations.add(invalidator)
    }

    override fun onDetach() {
        state.effectInvalidations.remove(invalidator)
        tempLayer?.let { layer ->
            runCatching { currentValueOf(LocalGraphicsContext).releaseGraphicsLayer(layer) }
        }
        tempLayer = null
        cachedComposeEffect = null
        effectKey = ""
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val pos = coordinates.positionOnScreen()
        val sz = coordinates.size.toSize()
        if (pos != positionOnScreen || sz != nodeSize) {
            positionOnScreen = pos
            nodeSize = sz
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val lowRam = isLowRamDevice(currentValueOf(LocalContext))
        val hardware = drawContext.canvas.nativeCanvas.isHardwareAccelerated
        val tier = if (enabled) glassTierFor(Build.VERSION.SDK_INT, hardware, lowRam) else GlassTier.SOLID
        if (tier == GlassTier.SOLID || positionOnScreen.isUnspecified || nodeSize.minDimension < 1f) {
            drawRect(style.fallback)
            drawSpecularRim(0f)
            drawContent()
            return
        }
        val area = state.areas.firstOrNull { a ->
            val b = a.bounds
            b != null && b.overlaps(Rect(positionOnScreen, nodeSize))
        }
        val areaBounds = area?.bounds
        val areaLayer = area?.contentLayer
        if (area == null || areaBounds == null || areaLayer == null || areaLayer.isReleased || area.contentDrawing) {
            drawRect(style.fallback)
            drawSpecularRim(0f)
            drawContent()
            return
        }

        val pad = blurRadius.toPx() * 2.2f
        val ownRect = Rect(positionOnScreen, nodeSize)
        val inflated = ownRect.inflate(pad).intersect(areaBounds)
        val w = inflated.width.roundToInt()
        val h = inflated.height.roundToInt()
        if (w < 2 || h < 2) {
            drawRect(style.fallback)
            drawSpecularRim(0f)
            drawContent()
            return
        }

        drawRect(style.fallback)
        val gc = currentValueOf(LocalGraphicsContext)
        val layer = tempLayer?.takeUnless { it.isReleased } ?: gc.createGraphicsLayer().also { tempLayer = it }
        layer.renderEffect = null
        layer.record(density = this, layoutDirection = this.layoutDirection, size = IntSize(w, h)) {
            translate(inflated.left - area.positionOnScreen.x, inflated.top - area.positionOnScreen.y) {
                drawLayer(areaLayer)
            }
        }

        val blurPx = blurRadius.toPx()
        val refractPx = if (tier == GlassTier.REFRACT) refraction.toPx() else 0f
        val originX = ownRect.left - inflated.left
        val originY = ownRect.top - inflated.top
        val radiusPx = cornerRadius.toPx()
        val key = "$tier|$w|$h|$originX|$originY|$radiusPx|$blurPx|$refractPx"
        if (key != effectKey) {
            effectKey = key
            val androidEffect = when (tier) {
                GlassTier.REFRACT -> if (Build.VERSION.SDK_INT >= 33) {
                    createLensBlurEffect(originX, originY, nodeSize.width, nodeSize.height, radiusPx, refractPx, blurPx)
                } else null
                GlassTier.BLUR -> if (Build.VERSION.SDK_INT >= 31) {
                    AndroidRenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
                } else null
                GlassTier.SOLID -> null
            }
            cachedComposeEffect = androidEffect?.asComposeRenderEffect()
        }
        layer.renderEffect = cachedComposeEffect
        layer.alpha = 1f

        // Draw only the part intersecting the capsule; outer .clip(shape) clips the rounded corners.
        clipRect(0f, 0f, size.width, size.height) {
            translate(inflated.left - ownRect.left, inflated.top - ownRect.top) {
                drawLayer(layer)
            }
        }
        drawRect(style.tint)
        drawSpecularRim(radiusPx)
        drawContent()
    }

    private fun DrawScope.drawSpecularRim(radiusPx: Float) {
        val strokeWidth = 0.65.dp.toPx()
        val r = radiusPx.coerceAtLeast(0f)
        val inset = strokeWidth / 2f
        drawRoundRect(
            brush = Brush.verticalGradient(listOf(style.highlightTop, style.highlightBottom)),
            topLeft = Offset(inset, inset),
            size = Size((size.width - strokeWidth).coerceAtLeast(0f), (size.height - strokeWidth).coerceAtLeast(0f)),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r.coerceAtMost(size.minDimension / 2f), r.coerceAtMost(size.minDimension / 2f)),
            style = Stroke(width = strokeWidth),
        )
    }

    @RequiresApi(33)
    private fun createLensBlurEffect(
        originX: Float,
        originY: Float,
        rectW: Float,
        rectH: Float,
        radiusPx: Float,
        strengthPx: Float,
        blurPx: Float,
    ): android.graphics.RenderEffect {
        val shader = RuntimeShader(LENS_AGSL).apply {
            setFloatUniform("rectOrigin", originX, originY)
            setFloatUniform("rectSize", rectW, rectH)
            setFloatUniform("cornerRadius", radiusPx)
            setFloatUniform("strength", strengthPx)
        }
        val lens = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
        val blur = AndroidRenderEffect.createBlurEffect(blurPx.coerceAtLeast(1f), blurPx.coerceAtLeast(1f), Shader.TileMode.CLAMP)
        return AndroidRenderEffect.createChainEffect(lens, blur)
    }
}

/**
 * AGSL lens pass sampled after the blur pass. It displaces samples near the rounded rim inward,
 * producing local refraction without RGB channel splitting (never creates green color fringes).
 */
private const val LENS_AGSL = """
uniform shader content;
uniform float2 rectOrigin;
uniform float2 rectSize;
uniform float cornerRadius;
uniform float strength;

float sdRoundBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 fragCoord) {
    float2 halfSize = rectSize * 0.5;
    float2 center = rectOrigin + halfSize;
    float2 local = fragCoord - center;
    float d = sdRoundBox(local, halfSize, cornerRadius);
    if (d > 1.0 || strength <= 0.0) {
        return content.eval(fragCoord);
    }
    float edgeDist = -d;
    float2 innerB = max(halfSize - cornerRadius, float2(0.5));
    float2 q = abs(local) - innerB;
    float2 normalInward;
    if (q.x > 0.0 || q.y > 0.0) {
        normalInward = normalize(max(q, float2(0.0))) * float2(sign(local.x), sign(local.y)) * -1.0;
    } else {
        if ((halfSize.x - abs(local.x)) < (halfSize.y - abs(local.y))) {
            normalInward = float2(local.x > 0.0 ? -1.0 : 1.0, 0.0);
        } else {
            normalInward = float2(0.0, local.y > 0.0 ? -1.0 : 1.0);
        }
    }
    float rim = exp(-edgeDist / max(strength * 1.35, 1.0));
    float2 samplePos = fragCoord + normalInward * rim * strength + local * 0.018;
    return content.eval(samplePos);
}
"""
