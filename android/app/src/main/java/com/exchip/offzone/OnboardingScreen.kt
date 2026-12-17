package com.exchip.offzone

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

object OnboardingProfile {
    private val windows = setOf("morning", "afternoon", "evening", "custom", "unsure")
    private fun prefs(context: Context) = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
    fun completed(context: Context) = prefs(context).getBoolean("completed", false)
    fun goal(context: Context) = prefs(context).getString("goal", "work")?.takeIf { it in JournalStore.contexts } ?: "work"
    fun window(context: Context) = prefs(context).getString("window", "morning")?.takeIf { it in windows } ?: "morning"
    fun customStartMinutes(context: Context) = prefs(context).getInt("custom_start_minutes", 12 * 60).coerceIn(0, 1439)
    fun startMinutes(context: Context): Int = when (window(context)) {
        "afternoon" -> 14 * 60
        "evening" -> 20 * 60
        "custom" -> customStartMinutes(context)
        "unsure" -> if (goal(context) == "work") 9 * 60 else 20 * 60
        else -> 9 * 60
    }
    fun endMinutes(context: Context) = (startMinutes(context) + 60) % (24 * 60)

    /** Marks first-run onboarding as completed on this device. */
    fun complete(context: Context): Boolean = prefs(context).edit().putBoolean("completed", true).commit()

    fun save(context: Context, goal: String, window: String, customStartMinutes: Int = 12 * 60): Boolean {
        require(goal in JournalStore.contexts && window in windows && customStartMinutes in 0..1439)
        return prefs(context).edit().putString("goal", goal).putString("window", window)
            .putInt("custom_start_minutes", customStartMinutes).putBoolean("completed", true).commit()
    }
}

internal fun goalLabel(goal: String) = when (goal) {
    "rest" -> R.string.goal_rest
    "presence" -> R.string.goal_presence
    "personal" -> R.string.goal_personal
    else -> R.string.goal_work
}

private data class WelcomeTileSpec(
    @param:DrawableRes val res: Int,
    val dx: Float,
    val dy: Float,
    val rotation: Float,
    val sizeDp: Int,
)

private val welcomeTiles = listOf(
    WelcomeTileSpec(R.drawable.pro_tile_1, -86f, -50f, -10f, 56),
    WelcomeTileSpec(R.drawable.pro_tile_2, 86f, -60f, 9f, 52),
    WelcomeTileSpec(R.drawable.pro_tile_3, -80f, 48f, 7f, 52),
    WelcomeTileSpec(R.drawable.pro_tile_4, 88f, 54f, -8f, 56),
)

/** Single-step welcome screen leading into first-rule creation or existing subscriber sign-in. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(onGetStarted: () -> Unit, onSignIn: () -> Unit) {
    val motion = LocalMotion.current
    val haptic = LocalHapticFeedback.current
    val spread = remember { Animatable(if (motion) 0f else 1f) }
    var replayToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(motion, replayToken) {
        if (!motion) {
            spread.snapTo(1f)
            return@LaunchedEffect
        }
        if (replayToken > 0) {
            spread.snapTo(0.2f)
        } else {
            delay(120L)
        }
        spread.animateTo(1f, OffzoneMotion.focalBeatSpring)
    }

    Scaffold(
        containerColor = Butter,
        bottomBar = {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrimaryButton(onClick = onGetStarted, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.onboarding_start))
                }
                TextButton(onClick = onSignIn, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.onboarding_sign_in), color = Ink)
                }
            }
        },
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize().padding(innerPadding).verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val previewInteraction = remember { MutableInteractionSource() }
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = previewInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptic.segmentTick()
                            replayToken++
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val scale = (maxWidth.value / 300f).coerceIn(0.76f, 1.05f)
                Box(Modifier.fillMaxWidth().height((228 * scale).dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size((196 * scale).dp)
                            .graphicsLayer {
                                val p = 0.7f + 0.3f * spread.value
                                scaleX = p
                                scaleY = p
                                alpha = 0.55f + 0.45f * spread.value
                            }
                            .background(Mint, CircleShape),
                    )
                    welcomeTiles.forEach { tile ->
                        Image(
                            painter = painterResource(tile.res),
                            contentDescription = null,
                            modifier = Modifier
                                .size((tile.sizeDp * scale).dp)
                                .graphicsLayer {
                                    val p = spread.value
                                    translationX = (tile.dx * scale).dp.toPx() * p
                                    translationY = (tile.dy * scale).dp.toPx() * p
                                    rotationZ = tile.rotation * p
                                    val s = 0.58f + 0.42f * p
                                    scaleX = s
                                    scaleY = s
                                    alpha = p.coerceIn(0f, 1f)
                                },
                            contentScale = ContentScale.Fit,
                        )
                    }
                    NookCatView(
                        expression = NookExpression.WELCOME_FULL,
                        modifier = Modifier.height((178 * scale).dp),
                        interactive = true,
                        onTap = { replayToken++ },
                    )
                }
            }
            Text(
                stringResource(R.string.onboarding_title),
                style = MaterialTheme.typography.headlineLarge,
                color = Ink,
                textAlign = TextAlign.Center,
            )
            Text(
                stringResource(R.string.onboarding_detail),
                style = MaterialTheme.typography.bodyLarge,
                color = InkMuted,
                textAlign = TextAlign.Center,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    R.string.onboarding_chip_deep_lock,
                    R.string.onboarding_chip_no_vpn,
                    R.string.onboarding_chip_free_trial,
                ).forEach { chipRes ->
                    Surface(
                        color = WarmIvory,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, PineHairline),
                    ) {
                        Text(
                            stringResource(chipRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = Pine,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}
