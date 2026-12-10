package org.lineageos.pcinstaller.ui

import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext

// Motion shared with the other PC apps: the emphasized easing, about 300 ms for a screen, and nothing
// moving at all when the person turned animations off (Settings > Developer options > Animator scale: off).

val EMPHASIZED = CubicBezierEasing(0.2f, 0f, 0f, 1f)
const val SCREEN_MS = 300
const val BAR_MS = 600

/** True when the system's animator scale is 0: screens and bars jump to their end state. */
val LocalReducedMotion = compositionLocalOf { false }

@Composable
fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** The tween every animation of the app uses, or a jump under reduced motion. */
@Composable
fun <T> motionSpec(durationMs: Int = SCREEN_MS): FiniteAnimationSpec<T> {
    val specs = mapOf(true to snap<T>(), false to tween<T>(durationMs, easing = EMPHASIZED))
    return specs.getValue(LocalReducedMotion.current)
}

/** A fraction that eases to [target]; the first value is 0, so bars grow in when their card appears. */
@Composable
fun animatedFraction(target: Float, label: String): Float {
    var isStarted by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { isStarted = true }
    val value by animateFloatAsState(target.coerceIn(0f, 1f).takeIf { isStarted } ?: 0f, motionSpec(BAR_MS), label = label)
    return value
}
