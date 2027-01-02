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

    /** Persists the user's selected focus goal without marking onboarding completed. */
    fun saveGoal(context: Context, goal: String): Boolean {
        require(goal in JournalStore.contexts)
        return prefs(context).edit().putString("goal", goal).commit()
    }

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

/** Single-step welcome screen aligned left with iOS, featuring a compact Nook hero and goal selector chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    onGetStarted: () -> Unit,
    onSignIn: () -> Unit,
    onGoalSelected: ((String) -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val motion = LocalMotion.current
    val haptic = LocalHapticFeedback.current
    val spread = remember { Animatable(if (motion) 0f else 1f) }
    var replayToken by remember { mutableIntStateOf(0) }
    var selectedGoal by remember { mutableStateOf(OnboardingProfile.goal(context)) }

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
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 14.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrimaryButton(onClick = onGetStarted, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.onboarding_start))
                }
                TextButton(onClick = onSignIn, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.onboarding_sign_in), color = Pine)
                }
            }
        },
    ) { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.Start,
        ) {
            val previewInteraction = remember { MutableInteractionSource() }
            Surface(
                color = WarmIvory,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.5.dp, PineHairline),
                modifier = Modifier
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
            ) {
                BoxWithConstraints(
                    Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val scale = (maxWidth.value / 290f).coerceIn(0.78f, 1.18f)
                    Box(Modifier.fillMaxWidth().height((220 * scale).dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .size((188 * scale).dp)
                                .graphicsLayer {
                                    val p = 0.7f + 0.3f * spread.value
                                    scaleX = p
                                    scaleY = p
                                    alpha = 0.65f + 0.35f * spread.value
                                }
                                .background(AccentSoft, CircleShape),
                        )
                        welcomeTiles.forEach { tile ->
                            Image(
                                painter = painterResource(tile.res),
                                contentDescription = null,
                                modifier = Modifier
                                    .size((tile.sizeDp * scale * 0.92f).dp)
                                    .graphicsLayer {
                                        val p = spread.value
                                        translationX = (tile.dx * scale * 0.95f).dp.toPx() * p
                                        translationY = (tile.dy * scale * 0.90f).dp.toPx() * p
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
                            modifier = Modifier.size((156 * scale).dp),
                            interactive = true,
                            onTap = { replayToken++ },
                        )
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                Text(
                    stringResource(R.string.onboarding_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = Ink,
                    textAlign = TextAlign.Start,
                )
                Text(
                    stringResource(R.string.onboarding_detail),
                    style = MaterialTheme.typography.bodyLarge.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading),
                    color = InkMuted,
                    textAlign = TextAlign.Start,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                listOf("work", "rest", "presence", "personal").forEach { goalKey ->
                    val isSelected = selectedGoal == goalKey
                    val rawLabel = stringResource(goalLabel(goalKey))
                    val displayLabel = if (goalKey == "personal" && rawLabel == "Personal time") "Personal" else rawLabel
                    Surface(
                        color = if (isSelected) Pine else WarmIvory,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) Pine else PineLine),
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clickable(role = Role.RadioButton) {
                                haptic.segmentTick()
                                selectedGoal = goalKey
                                OnboardingProfile.saveGoal(context, goalKey)
                                onGoalSelected?.invoke(goalKey)
                            },
                    ) {
                        Box(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                displayLabel,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                                color = if (isSelected) OnPine else Ink,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}
