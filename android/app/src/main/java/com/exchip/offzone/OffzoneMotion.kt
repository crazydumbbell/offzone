package com.exchip.offzone

import android.database.ContentObserver
import android.graphics.RuntimeShader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.PI
import kotlin.math.sin

/**
 * Shared spring-first motion tokens mirrored with iOS `OffzoneMotion`.
 * Continuous motion reads values strictly inside draw/layer phases to keep 120fps frames clean.
 */
internal object OffzoneMotion {
    val tactilePressSpring: SpringSpec<Float> = spring(dampingRatio = 0.85f, stiffness = 700f)
    val selectionSnapSpring: SpringSpec<Float> = spring(dampingRatio = 0.82f, stiffness = 520f)
    val stateMorphSpring: SpringSpec<Float> = spring(dampingRatio = 0.86f, stiffness = 340f)
    val routePushSpring: SpringSpec<IntOffset> = spring(dampingRatio = 0.92f, stiffness = 420f)
    val routeFadeSpring: SpringSpec<Float> = spring(dampingRatio = 0.95f, stiffness = 450f)
    val focalBeatSpring: SpringSpec<Float> = spring(dampingRatio = 0.72f, stiffness = 260f)
    const val REDUCED_FADE_MS = 120
    const val PRESS_SCALE = 0.97f
}

/** Observes `Settings.Global.ANIMATOR_DURATION_SCALE` live and refreshes across lifecycle resumes. */
@Composable
internal fun rememberSystemMotionEnabled(): Boolean {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    fun read(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }.getOrDefault(true)

    var enabled by remember(context) { mutableStateOf(read()) }
    DisposableEffect(context, lifecycleOwner) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = read()
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        runCatching { context.contentResolver.registerContentObserver(uri, false, observer) }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) enabled = read()
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }
    return enabled
}

/** Tracks whether the host Lifecycle is currently started/visible so ambient loops halt in background. */
@Composable
internal fun rememberLifecycleStarted(): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    var started by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            started = when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> true
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> false
                else -> started
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return started
}

/** Returns animated tactile press scale read exclusively inside [graphicsLayer] for zero recomposition. */
@Composable
internal fun rememberTactileScale(interactionSource: InteractionSource, enabled: Boolean = true): State<Float> {
    val motion = LocalMotion.current
    val pressed by interactionSource.collectIsPressedAsState()
    val target = if (enabled && motion && pressed) OffzoneMotion.PRESS_SCALE else 1f
    return animateFloatAsState(
        targetValue = target,
        animationSpec = OffzoneMotion.tactilePressSpring,
        label = "tactile-press",
    )
}

/** Applies a draw-phase scale driven by [scaleState] without triggering layout or composition work. */
internal fun Modifier.tactilePress(scaleState: State<Float>): Modifier = graphicsLayer {
    val s = scaleState.value
    scaleX = s
    scaleY = s
}

/** Semantic haptic helpers mapped cleanly to Compose 1.8 feedback constants. */
internal fun HapticFeedback.confirm() = performHapticFeedback(HapticFeedbackType.Confirm)
internal fun HapticFeedback.segmentTick() = performHapticFeedback(HapticFeedbackType.SegmentTick)
internal fun HapticFeedback.toggle(checked: Boolean) =
    performHapticFeedback(if (checked) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

private const val AURA_AGSL = """
uniform float2 iResolution;
uniform float iTime;
layout(color) uniform half4 iColorA;
layout(color) uniform half4 iColorB;
half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(iResolution, float2(1.0));
    float2 center = float2(0.76 + 0.06 * sin(iTime * 0.55), 0.24 + 0.05 * cos(iTime * 0.45));
    float d = distance(uv, center);
    float glow = smoothstep(0.95, 0.0, d);
    float pulse = 0.55 + 0.45 * sin(iTime * 1.15);
    float strength = glow * (0.14 + 0.10 * pulse);
    return mix(iColorA, iColorB, glow) * strength;
}
"""

/**
 * Ambient breathing aura for active focus sanctuary cards.
 * Uses AGSL [RuntimeShader] on API 33+, a GPU radial gradient fallback on API 26-32,
 * and freezes at frame 0 when Reduce Motion is active or the lifecycle is stopped.
 */
@Composable
internal fun ThresholdAura(
    active: Boolean,
    color: Color,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val started = rememberLifecycleStarted()
    val animate = active && motion && started
    val time = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(animate) {
        if (!animate) {
            time.floatValue = 0f
            return@LaunchedEffect
        }
        val originNanos = withFrameNanos { it }
        while (true) {
            withFrameNanos { frameNanos ->
                time.floatValue = ((frameNanos - originNanos) / 1_000_000_000f)
            }
        }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember { RuntimeShader(AURA_AGSL) }
        val shaderBrush = remember(shader) { ShaderBrush(shader) }
        Box(
            modifier.drawBehind {
                if (!active) return@drawBehind
                shader.setFloatUniform("iResolution", size.width, size.height)
                shader.setFloatUniform("iTime", if (motion && started) time.floatValue else 0f)
                shader.setColorUniform("iColorA", color.toArgb())
                shader.setColorUniform("iColorB", accentColor.toArgb())
                drawRect(brush = shaderBrush)
            },
        )
    } else {
        Box(
            modifier.drawBehind {
                if (!active) return@drawBehind
                val t = if (motion && started) time.floatValue else 0f
                val pulse = 0.5f + 0.5f * sin(t * 1.15f)
                val center = Offset(
                    size.width * (0.76f + 0.05f * sin(t * 0.55f)),
                    size.height * (0.24f + 0.04f * sin(t * 0.45f + PI.toFloat() / 2f)),
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.16f + 0.08f * pulse),
                            color.copy(alpha = 0.06f),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = size.maxDimension * 0.85f,
                    ),
                )
            },
        )
    }
}
