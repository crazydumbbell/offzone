package com.exchip.offzone

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Decodes pixel-art PNG drawables without density scaling (`inScaled = false`) and caches
 * their [ImageBitmap] instances so every sprite renders with crisp nearest-neighbor filtering.
 */
internal object PixelSpriteCache {
    private val cache = LruCache<Int, ImageBitmap>(32)

    fun get(resources: Resources, @DrawableRes resId: Int): ImageBitmap {
        cache.get(resId)?.let { return it }
        val opts = BitmapFactory.Options().apply {
            inScaled = false
        }
        val bitmap = requireNotNull(BitmapFactory.decodeResource(resources, resId, opts)) {
            "Unable to decode pixel sprite resource $resId"
        }
        return bitmap.asImageBitmap().also { cache.put(resId, it) }
    }
}

@Composable
internal fun rememberPixelBitmap(@DrawableRes resId: Int): ImageBitmap {
    val resources = LocalContext.current.resources
    return remember(resId) { PixelSpriteCache.get(resources, resId) }
}

/** The 16-bit Pixel Nook Cat across all 12 expressions shared by onboarding, dialogs, and screens. */
enum class NookExpression(@param:DrawableRes val asset: Int) {
    WELCOME(R.drawable.nook_px_cat_idle),
    READY(R.drawable.nook_px_cat_idle),
    FOCUSED(R.drawable.nook_px_cat_guard),
    REFLECTION(R.drawable.nook_px_cat_temptation),
    FINISHED(R.drawable.nook_px_cat_celebrate),
    RECOVERED(R.drawable.nook_px_cat_celebrate),
    NEEDS_ACTION(R.drawable.nook_px_cat_alert),
    FAILED(R.drawable.nook_px_cat_sleepy),
    WELCOME_FULL(R.drawable.nook_px_cat_idle),
    READY_FULL(R.drawable.nook_px_cat_idle),
    FOCUSED_FULL(R.drawable.nook_px_cat_guard),
    RECOVERED_FULL(R.drawable.nook_px_cat_celebrate),
}

/**
 * Draw-phase animated 16-bit Pixel Nook Cat with crisp nearest-neighbor scaling (`FilterQuality.None`),
 * 3.2s breathing, expression-change bounce, and optional tap greeting with haptic feedback.
 * Stops ambient loops immediately when Reduce Motion is enabled or the lifecycle stops.
 */
@Composable
fun NookCatView(
    expression: NookExpression,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    ambient: Boolean = true,
    onTap: (() -> Unit)? = null,
) {
    val motion = LocalMotion.current
    val started = rememberLifecycleStarted()
    val haptic = LocalHapticFeedback.current
    val tapHint = stringResource(R.string.nook_tap_hint)
    val baseDescription = stringResource(R.string.nook_description)
    val pixelBitmap = rememberPixelBitmap(expression.asset)

    val allowAmbient = ambient && motion && started
    val breathState: State<Float>? = if (allowAmbient) {
        val infinite = rememberInfiniteTransition(label = "nook-breath")
        infinite.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "nook-breath-phase",
        )
    } else {
        null
    }

    val hopY = remember { Animatable(0f) }
    val squashY = remember { Animatable(1f) }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    var tapCount by remember { mutableIntStateOf(0) }
    var firstRender by remember { mutableStateOf(true) }

    LaunchedEffect(expression) {
        if (firstRender) {
            firstRender = false
            return@LaunchedEffect
        }
        if (!motion || !started) return@LaunchedEffect
        squashY.animateTo(0.95f, tween(70))
        hopY.animateTo(-4f, OffzoneMotion.focalBeatSpring)
        squashY.animateTo(1.02f, OffzoneMotion.focalBeatSpring)
        hopY.animateTo(0f, OffzoneMotion.stateMorphSpring)
        squashY.animateTo(1f, OffzoneMotion.stateMorphSpring)
    }

    LaunchedEffect(tapCount) {
        if (tapCount == 0 || !motion || !started) return@LaunchedEffect
        squashY.animateTo(0.94f, tween(80))
        hopY.animateTo(-6f, OffzoneMotion.focalBeatSpring)
        squashY.animateTo(0.96f, tween(110))
        hopY.animateTo(0f, OffzoneMotion.stateMorphSpring)
        squashY.animateTo(1f, OffzoneMotion.stateMorphSpring)
    }

    fun triggerGreeting() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTapMs < 920L) return
        lastTapMs = now
        haptic.confirm()
        tapCount++
        onTap?.invoke()
    }

    val interaction = remember { MutableInteractionSource() }
    val touchModifier = if (interactive) {
        Modifier
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = tapHint,
                onClick = ::triggerGreeting,
            )
            .semantics {
                contentDescription = baseDescription
                onClick(label = tapHint) {
                    triggerGreeting()
                    true
                }
            }
    } else {
        Modifier
    }

    Image(
        bitmap = pixelBitmap,
        contentDescription = baseDescription,
        filterQuality = FilterQuality.None,
        modifier = modifier
            .then(touchModifier)
            .graphicsLayer {
                transformOrigin = TransformOrigin(0.5f, 1f)
                val breath = breathState?.value ?: 0f
                translationY = (breath * 2.5f + hopY.value).dp.toPx()
                scaleY = squashY.value
                scaleX = 1f + (1f - squashY.value) * 0.45f
            },
        contentScale = ContentScale.Fit,
    )
}
