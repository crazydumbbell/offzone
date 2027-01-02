package com.exchip.offzone

import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class RoomCatActivity {
    IDLE,
    WALKING,
    NAP_CUSHION,
    PLAY_YARN,
    PERCH_TOWER,
    WATCH_FISH,
}

private enum class RoomPriorityState {
    SLEEPY,
    GUARD,
    ALERT,
    CELEBRATE,
    CALM,
}

/**
 * Living 16-bit retro pixel mini cat room ("Nook Room") rendered with crisp nearest-neighbor
 * filtering (`FilterQuality.None`). Displays time/lock-reactive day/night background, z-sorted
 * placed furniture, priority-driven autonomous Nook animations, top HUD pills, and a clean 1-line
 * status bar below the room viewport.
 */
@Composable
internal fun NookPixelRoomView(
    habitat: RoomHabitatState,
    needsSetup: Boolean,
    isGuarding: Boolean,
    isDeepLock: Boolean,
    alertAppLabel: String?,
    onOpenShop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val started = rememberLifecycleStarted()
    val haptic = LocalHapticFeedback.current
    val isDark = IsDarkTheme
    val isNightRoom = isDark || isDeepLock || isGuarding

    // Celebrate window lasts 3.5s after any reward tick.
    var celebrating by remember { mutableStateOf(false) }
    LaunchedEffect(habitat.recentRewardTick) {
        if (habitat.recentRewardTick > 0L && habitat.recentRewardDelta > 0) {
            celebrating = true
            delay(3_500L)
            celebrating = false
        }
    }

    val priorityState = when {
        needsSetup -> RoomPriorityState.SLEEPY
        isGuarding || isDeepLock -> RoomPriorityState.GUARD
        alertAppLabel != null -> RoomPriorityState.ALERT
        celebrating -> RoomPriorityState.CELEBRATE
        else -> RoomPriorityState.CALM
    }

    // Autonomous calm room behavior state.
    var catX by remember { mutableFloatStateOf(if (RoomItemId.CUSHION in habitat.placedIds) 0.44f else 0.50f) }
    var catY by remember { mutableFloatStateOf(if (RoomItemId.CUSHION in habitat.placedIds) 0.84f else 0.86f) }
    var facingLeft by remember { mutableStateOf(false) }
    var activity by remember {
        mutableStateOf(
            if (RoomItemId.CUSHION in habitat.placedIds) RoomCatActivity.NAP_CUSHION else RoomCatActivity.IDLE,
        )
    }
    var walkDurationMs by remember { mutableIntStateOf(600) }
    var tapToken by remember { mutableIntStateOf(0) }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    var stepIndex by remember { mutableIntStateOf(0) }

    // Pixel heart burst & bounce on direct tap or celebrate.
    val heartProgress = remember { Animatable(1f) }
    val tapBounceY = remember { Animatable(0f) }
    var heartTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(celebrating) {
        if (celebrating) heartTrigger++
    }

    LaunchedEffect(heartTrigger) {
        if (heartTrigger == 0) return@LaunchedEffect
        if (!motion) {
            heartProgress.snapTo(1f)
            return@LaunchedEffect
        }
        heartProgress.snapTo(0f)
        heartProgress.animateTo(1f, tween(1150, easing = FastOutSlowInEasing))
    }

    LaunchedEffect(tapToken) {
        if (tapToken == 0 || !motion || !started) return@LaunchedEffect
        tapBounceY.animateTo(-7f, OffzoneMotion.focalBeatSpring)
        tapBounceY.animateTo(0f, OffzoneMotion.stateMorphSpring)
    }

    // Immediately trot over to a newly placed item when calm!
    LaunchedEffect(habitat.lastPlacedItem, priorityState) {
        val newlyPlaced = habitat.lastPlacedItem ?: return@LaunchedEffect
        if (priorityState != RoomPriorityState.CALM || newlyPlaced !in habitat.placedIds) return@LaunchedEffect
        val (tx, ty, targetAct) = interactionTargetFor(newlyPlaced, habitat.placedIds)
        val dist = abs(tx - catX)
        facingLeft = tx < catX
        if (motion && started && dist > 0.03f) {
            walkDurationMs = (dist * 1800f).roundToInt().coerceIn(380, 1400)
            activity = RoomCatActivity.WALKING
            catX = tx
            catY = ty
            delay(walkDurationMs.toLong())
        } else {
            catX = tx
            catY = ty
        }
        activity = targetAct
    }

    // Autonomous behavior loop (paused when !started || !motion || not CALM).
    LaunchedEffect(priorityState, habitat.placedIds, motion, started, tapToken) {
        if (priorityState != RoomPriorityState.CALM || !started) return@LaunchedEffect
        val interactables = buildList {
            if (RoomItemId.CUSHION in habitat.placedIds) add(RoomItemId.CUSHION)
            if (RoomItemId.YARN in habitat.placedIds) add(RoomItemId.YARN)
            if (RoomItemId.TOWER in habitat.placedIds) add(RoomItemId.TOWER)
            if (RoomItemId.FISHBOWL in habitat.placedIds) add(RoomItemId.FISHBOWL)
        }
        if (!motion) {
            val defaultItem = interactables.firstOrNull()
            if (defaultItem != null) {
                val (tx, ty, act) = interactionTargetFor(defaultItem, habitat.placedIds)
                catX = tx
                catY = ty
                activity = act
            } else {
                catX = 0.50f
                catY = 0.86f
                activity = RoomCatActivity.IDLE
            }
            return@LaunchedEffect
        }

        // If user tapped directly, immediately pick the next playful interaction.
        val triggeredByTap = tapToken > 0
        var immediate = triggeredByTap
        val floorSpots = floatArrayOf(0.28f, 0.50f, 0.68f, 0.36f, 0.60f)
        while (true) {
            if (!immediate) {
                val waitMs = 5_200L + ((stepIndex * 1_100L) % 2_600L)
                delay(waitMs)
            }
            immediate = false
            stepIndex++
            val pickItem = interactables.isNotEmpty() && (triggeredByTap || stepIndex % 3 != 0)
            val (tx, ty, targetAct) = if (pickItem) {
                val item = interactables[stepIndex % interactables.size]
                interactionTargetFor(item, habitat.placedIds)
            } else {
                val spotX = floorSpots[stepIndex % floorSpots.size]
                Triple(spotX, 0.86f, RoomCatActivity.IDLE)
            }
            val dist = abs(tx - catX)
            if (dist > 0.03f) {
                facingLeft = tx < catX
                walkDurationMs = (dist * 1900f).roundToInt().coerceIn(450, 1500)
                activity = RoomCatActivity.WALKING
                catX = tx
                catY = 0.86f
                delay(walkDurationMs.toLong())
            }
            catY = ty
            activity = targetAct
        }
    }

    val targetX = when (priorityState) {
        RoomPriorityState.SLEEPY -> if (RoomItemId.CUSHION in habitat.placedIds) 0.44f else 0.50f
        RoomPriorityState.GUARD, RoomPriorityState.ALERT, RoomPriorityState.CELEBRATE -> 0.50f
        RoomPriorityState.CALM -> catX
    }
    val targetY = when (priorityState) {
        RoomPriorityState.SLEEPY -> if (RoomItemId.CUSHION in habitat.placedIds) 0.84f else 0.86f
        RoomPriorityState.GUARD, RoomPriorityState.ALERT, RoomPriorityState.CELEBRATE -> 0.86f
        RoomPriorityState.CALM -> catY
    }
    val animatedCatX by animateFloatAsState(
        targetValue = targetX,
        animationSpec = if (motion) tween(walkDurationMs, easing = LinearEasing) else tween(0),
        label = "nook-room-x",
    )
    val animatedCatY by animateFloatAsState(
        targetValue = targetY,
        animationSpec = if (motion) tween(320, easing = FastOutSlowInEasing) else tween(0),
        label = "nook-room-y",
    )

    @DrawableRes
    val catSpriteRes = when (priorityState) {
        RoomPriorityState.SLEEPY -> R.drawable.nook_px_cat_sleepy
        RoomPriorityState.GUARD -> R.drawable.nook_px_cat_guard
        RoomPriorityState.ALERT -> R.drawable.nook_px_cat_alert
        RoomPriorityState.CELEBRATE -> R.drawable.nook_px_cat_celebrate
        RoomPriorityState.CALM -> when (activity) {
            RoomCatActivity.WALKING -> R.drawable.nook_px_cat_walk
            RoomCatActivity.NAP_CUSHION -> R.drawable.nook_px_cat_nap
            RoomCatActivity.PLAY_YARN -> R.drawable.nook_px_cat_play
            RoomCatActivity.PERCH_TOWER, RoomCatActivity.WATCH_FISH, RoomCatActivity.IDLE -> R.drawable.nook_px_cat_idle
        }
    }

    val statusDotColor = when (priorityState) {
        RoomPriorityState.SLEEPY, RoomPriorityState.ALERT -> Warning
        RoomPriorityState.GUARD -> Danger
        RoomPriorityState.CELEBRATE, RoomPriorityState.CALM -> Pine
    }
    val statusLine = when (priorityState) {
        RoomPriorityState.SLEEPY -> stringResource(R.string.room_status_sleepy)
        RoomPriorityState.GUARD -> stringResource(
            if (isDeepLock) R.string.room_status_guard_deep else R.string.room_status_guard_locked,
        )
        RoomPriorityState.ALERT -> stringResource(R.string.room_status_alert_one_left, alertAppLabel.orEmpty())
        RoomPriorityState.CELEBRATE -> stringResource(R.string.room_status_celebrate, habitat.recentRewardDelta.coerceAtLeast(5))
        RoomPriorityState.CALM -> when (activity) {
            RoomCatActivity.NAP_CUSHION -> stringResource(R.string.room_status_nap_cushion)
            RoomCatActivity.PLAY_YARN -> stringResource(R.string.room_status_play_yarn)
            RoomCatActivity.PERCH_TOWER -> stringResource(R.string.room_status_perch_tower)
            RoomCatActivity.WATCH_FISH -> stringResource(R.string.room_status_watch_fish)
            RoomCatActivity.WALKING, RoomCatActivity.IDLE -> stringResource(R.string.room_status_calm_roam)
        }
    }

    val roomDesc = stringResource(R.string.room_canvas_description)
    val bgBitmap = rememberPixelBitmap(if (isNightRoom) R.drawable.nook_px_room_night else R.drawable.nook_px_room_day)
    val catBitmap = rememberPixelBitmap(catSpriteRes)
    val placedSpecs = remember(habitat.placedIds) {
        habitat.placedIds
            .map { RoomHabitatStore.spec(it) }
            .sortedBy { it.zOrder }
    }
    val tapInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.5.dp, PineLine),
            color = if (isNightRoom) Color(0xFF151822) else Color(0xFFF3EFE6),
            modifier = Modifier.fillMaxWidth(),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clickable(
                        interactionSource = tapInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastTapMs < 650L) return@clickable
                            lastTapMs = now
                            haptic.confirm()
                            heartTrigger++
                            if (priorityState == RoomPriorityState.CALM) {
                                tapToken++
                            }
                        },
                    )
                    .semantics { contentDescription = roomDesc },
            ) {
                val roomW = constraints.maxWidth.toFloat()
                val roomH = constraints.maxHeight.toFloat()

                // 1. Crisp 16-bit room background
                Image(
                    bitmap = bgBitmap,
                    contentDescription = null,
                    filterQuality = FilterQuality.None,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )

                // 2. Subtle warm light cone beneath LAMP during night / Deep Lock
                if (isNightRoom && RoomItemId.LAMP in habitat.placedIds) {
                    val lampSpec = RoomHabitatStore.spec(RoomItemId.LAMP)
                    Canvas(Modifier.fillMaxSize()) {
                        val cx = size.width * lampSpec.slotX
                        val cy = size.height * (lampSpec.slotY - 0.14f)
                        val radius = size.width * 0.24f
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color(0x52FFE08A),
                                    Color(0x22FFC95A),
                                    Color.Transparent,
                                ),
                                center = Offset(cx, cy),
                                radius = radius,
                            ),
                            radius = radius,
                            center = Offset(cx, cy),
                        )
                    }
                }

                val density = androidx.compose.ui.platform.LocalDensity.current

                // 3. Background & mid-layer furniture items (zOrder <= 2, behind Nook)
                placedSpecs.filter { it.zOrder <= 2 }.forEach { spec ->
                    val (sx, sy) = spec.resolvedSlot(habitat.placedIds)
                    val itemPx = (roomW * spec.sizeFraction).roundToInt()
                    val leftPx = (roomW * sx - itemPx / 2f).roundToInt()
                    val topPx = if (spec.id == RoomItemId.CLOCK) {
                        (roomH * sy - itemPx / 2f).roundToInt().coerceAtLeast(0)
                    } else {
                        (roomH * sy - itemPx).roundToInt().coerceAtLeast(0)
                    }
                    val itemBitmap = rememberPixelBitmap(spec.drawableRes)
                    Image(
                        bitmap = itemBitmap,
                        contentDescription = null,
                        filterQuality = FilterQuality.None,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .offset { IntOffset(leftPx, topPx) }
                            .size(with(density) { itemPx.toDp() }),
                    )
                }

                // 4. Pixel Tuxedo Nook sprite
                val catPx = (roomW * 0.22f).roundToInt()
                val catLeftPx = (roomW * animatedCatX - catPx / 2f).roundToInt()
                val catTopPx = (roomH * animatedCatY - catPx).roundToInt().coerceAtLeast(0)
                val catDp = with(density) { catPx.toDp() }
                val flipX = if (priorityState == RoomPriorityState.CALM && activity == RoomCatActivity.WALKING && facingLeft) -1f else 1f
                Image(
                    bitmap = catBitmap,
                    contentDescription = stringResource(R.string.nook_description),
                    filterQuality = FilterQuality.None,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .offset { IntOffset(catLeftPx, catTopPx) }
                        .size(catDp)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            scaleX = flipX
                            translationY = tapBounceY.value.dp.toPx()
                        },
                )

                // 4b. Foreground furniture items (zOrder >= 3, e.g., yarn ball & fishbowl)
                placedSpecs.filter { it.zOrder >= 3 }.forEach { spec ->
                    val (sx, sy) = spec.resolvedSlot(habitat.placedIds)
                    val itemPx = (roomW * spec.sizeFraction).roundToInt()
                    val leftPx = (roomW * sx - itemPx / 2f).roundToInt()
                    val topPx = (roomH * sy - itemPx).roundToInt().coerceAtLeast(0)
                    val itemBitmap = rememberPixelBitmap(spec.drawableRes)
                    Image(
                        bitmap = itemBitmap,
                        contentDescription = null,
                        filterQuality = FilterQuality.None,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .offset { IntOffset(leftPx, topPx) }
                            .size(with(density) { itemPx.toDp() }),
                    )
                }

                // 5. Crisp pixel heart particle when tapped or celebrating
                if (heartProgress.value < 0.99f) {
                    val p = heartProgress.value
                    val heartCenterX = roomW * animatedCatX
                    val heartTopY = (catTopPx - roomH * 0.04f - p * roomH * 0.16f).coerceAtLeast(8f)
                    val alpha = (1f - p).coerceIn(0f, 1f)
                    Canvas(Modifier.fillMaxSize()) {
                        drawPixelHeart(
                            centerX = heartCenterX,
                            topY = heartTopY,
                            pixelSize = 3.dp.toPx(),
                            alpha = alpha,
                        )
                    }
                }

                // 6. Top-left credits pill
                Surface(
                    color = Color(0xC4111315),
                    contentColor = Color.White,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "★ ${habitat.credits}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                                fontSize = 13.sp,
                            ),
                            color = Color(0xFFFDE047),
                        )
                        if (celebrating && habitat.recentRewardDelta > 0) {
                            Text(
                                text = "+${habitat.recentRewardDelta}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = Color(0xFF34D399),
                            )
                        }
                    }
                }

                // 7. Top-right tactile emerald "Decorate" pill
                val decorateFace = Pine
                val decorateLip = AccentLip
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clickable(
                            role = Role.Button,
                            onClick = {
                                haptic.segmentTick()
                                onOpenShop()
                            },
                        )
                        .drawBehind {
                            val lipPx = 2.5.dp.toPx()
                            drawRoundRect(
                                color = decorateLip,
                                topLeft = Offset(0f, lipPx),
                                size = Size(size.width, (size.height - lipPx).coerceAtLeast(0f)),
                                cornerRadius = CornerRadius(999f, 999f),
                            )
                        }
                        .padding(bottom = 2.5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(decorateFace)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.room_decorate),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.5.sp,
                            ),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Clean 1-line status bar directly below the pixel room canvas
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(statusDotColor, CircleShape),
            )
            Text(
                text = statusLine,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = InkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${habitat.placedIds.size}/${RoomHabitatStore.catalog.size}",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = InkMuted,
            )
        }
    }
}

private fun interactionTargetFor(
    item: RoomItemId,
    placedIds: Set<RoomItemId>,
): Triple<Float, Float, RoomCatActivity> {
    val spec = RoomHabitatStore.spec(item)
    val (sx, sy) = spec.resolvedSlot(placedIds)
    return when (item) {
        RoomItemId.CUSHION -> Triple(sx, sy - 0.01f, RoomCatActivity.NAP_CUSHION)
        RoomItemId.YARN -> Triple((sx - 0.06f).coerceIn(0.20f, 0.80f), sy, RoomCatActivity.PLAY_YARN)
        RoomItemId.TOWER -> Triple(sx + 0.01f, 0.59f, RoomCatActivity.PERCH_TOWER)
        RoomItemId.FISHBOWL -> Triple((sx - 0.11f).coerceIn(0.20f, 0.78f), 0.85f, RoomCatActivity.WATCH_FISH)
        else -> Triple(sx.coerceIn(0.22f, 0.78f), 0.86f, RoomCatActivity.IDLE)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPixelHeart(
    centerX: Float,
    topY: Float,
    pixelSize: Float,
    alpha: Float,
) {
    val pattern = arrayOf(
        ".XX.XX.",
        "XXXXXXX",
        "XXXXXXX",
        ".XXXXX.",
        "..XXX..",
        "...X...",
    )
    val totalW = pattern[0].length * pixelSize
    val startX = centerX - totalW / 2f
    val color = Color(0xFFF43F5E).copy(alpha = alpha)
    val highlight = Color(0xFFFFA3B1).copy(alpha = alpha)
    pattern.forEachIndexed { row, line ->
        line.forEachIndexed { col, ch ->
            if (ch == 'X') {
                val c = if (row == 1 && col == 1) highlight else color
                drawRect(
                    color = c,
                    topLeft = Offset(startX + col * pixelSize, topY + row * pixelSize),
                    size = Size(pixelSize, pixelSize),
                )
            }
        }
    }
}
