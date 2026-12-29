/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.foundation.cupertino

import androidx.compose.animation.core.FloatDecayAnimationSpec
import androidx.compose.foundation.gestures.UnityDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong
import platform.UIKit.UIScrollViewDecelerationRateNormal

private val CupertinoStopVelocityThreshold = 10.dp

/**
 * A class that represents the animation specification for a scroll decay animation
 * using iOS-style decay behavior.
 *
 * @property decelerationRate The rate at which the velocity decelerates over time.
 * Default value is equal to one used by default UIScrollView behavior.
 */
internal class CupertinoScrollDecayAnimationSpec(
    density: Density = UnityDensity,
    private val decelerationRate: Float = UIScrollViewDecelerationRateNormal.toFloat(),
) : FloatDecayAnimationSpec {

    private val coefficient: Float = 1000f * ln(decelerationRate)

    override val absVelocityThreshold: Float =
        max(0.0000001f, with(density) { CupertinoStopVelocityThreshold.toPx() })

    override fun getTargetValue(initialValue: Float, initialVelocity: Float): Float {
        if (abs(initialVelocity) <= absVelocityThreshold) {
            return initialValue
        }
        return getValueFromNanos(
            playTimeNanos = getDurationNanos(initialValue, initialVelocity),
            initialValue = initialValue,
            initialVelocity = initialVelocity,
        )
    }

    override fun getValueFromNanos(
        playTimeNanos: Long,
        initialValue: Float,
        initialVelocity: Float
    ): Float {
        val playTimeSeconds = convertNanosToSeconds(playTimeNanos).toFloat()
        val initialVelocityOverTimeIntegral =
            (decelerationRate.pow(1000f * playTimeSeconds) - 1f) / coefficient * initialVelocity
        return initialValue + initialVelocityOverTimeIntegral
    }

    override fun getDurationNanos(initialValue: Float, initialVelocity: Float): Long {
        val absVelocity = abs(initialVelocity)

        if (absVelocity <= absVelocityThreshold) {
            return 0L
        }

        val seconds = ln(absVelocityThreshold / absVelocity) / coefficient

        return convertSecondsToNanos(seconds).coerceAtLeast(0L)
    }

    override fun getVelocityFromNanos(
        playTimeNanos: Long,
        initialValue: Float,
        initialVelocity: Float
    ): Float {
        val playTimeSeconds = convertNanosToSeconds(playTimeNanos).toFloat()

        return initialVelocity * decelerationRate.pow(1000f * playTimeSeconds)
    }
}

internal const val SecondsToNanos: Long = 1_000_000_000L

internal fun convertSecondsToNanos(seconds: Float): Long =
    (seconds.toDouble() * SecondsToNanos).roundToLong()

internal fun convertNanosToSeconds(nanos: Long): Double =
    nanos.toDouble() / SecondsToNanos
