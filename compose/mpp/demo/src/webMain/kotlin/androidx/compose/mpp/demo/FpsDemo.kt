/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.mpp.demo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.EnableHighRefreshRate
import androidx.compose.ui.window.isHighRefreshRateEnabled
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun FpsDemo() {
    val f = isHighRefreshRateEnabled()
    var experimental by remember(f) { mutableStateOf(f) }
    val elapsed = remember { mutableFloatStateOf(0f) }
    EnableHighRefreshRate(experimental)

    var fps by remember { mutableStateOf<Int?>(null) }
    var frameTimeMs by remember { mutableStateOf<Int?>(null) }
    val trail = remember(experimental) { ArrayDeque<Float>() }

    LaunchedEffect(experimental) {
        fps = null
        frameTimeMs = null
        var previous = withFrameNanos { it }
        var sampleStart = previous
        var frames = 0
        while (isActive) {
            withFrameNanos { now ->
                val delta = now - previous
                previous = now
                // Ignore background-tab pauses; movement is time-based, not frame-based.
                if (delta <= 0L || delta > 250_000_000L) {
                    sampleStart = now
                    frames = 0
                    fps = null
                    frameTimeMs = null
                    trail.clear()
                } else {
                    elapsed.floatValue = (elapsed.floatValue + delta / 1_000_000_000f) % 120f
                    frames++
                    val duration = now - sampleStart
                    if (duration >= 1_000_000_000L) {
                        fps = (frames * 1_000_000_000.0 / duration).roundToInt()
                        frameTimeMs = (duration / frames / 100_000.0).roundToInt()
                        sampleStart = now
                        frames = 0
                    }
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(Color(0xFF101827)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("${fps?.toString() ?: "…"} FPS", color = Color.White, fontSize = 40.sp)
        Text(
            "Compose frame clock · ${frameTimeMs?.let { "${it / 10}.${it % 10} ms" } ?: "measuring…"}\n" +
                "Skiko: ${if (experimental) "high FPS requested" else "normal rAF"}",
            color = Color(0xFFB7C7DD)
        )
        Button(onClick = { experimental = !experimental }) {
            Text(if (experimental) "Disable high FPS" else "Enable high FPS")
        }
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            // Reading animation state only in draw avoids recomposing the UI every frame.
            val seconds = elapsed.floatValue
            val radius = minOf(28.dp.toPx(), size.minDimension / 2f)
            val orbitRadius = (size.minDimension / 2f - radius).coerceAtLeast(0f)
            // Keep the current position and ten previous drawn animation frames.
            // This is draw-local history, not snapshot state: it must not invalidate itself.
            if (trail.lastOrNull() != seconds) {
                trail.addLast(seconds)
                if (trail.size > 11) trail.removeFirst()
            }
            trail.forEachIndexed { index, frameSeconds ->
                // One revolution every 1.5 seconds, independent of the frame rate.
                val angle = frameSeconds * (2 * PI / 1.5).toFloat()
                val x = center.x + orbitRadius * cos(angle)
                val y = center.y + orbitRadius * sin(angle)
                val age = trail.lastIndex - index
                drawCircle(
                    Color(0xFF49E3C2),
                    radius,
                    Offset(x, y),
                    alpha = 1f - age / 11f
                )
            }
        }
        Text(
            "Counts Compose frames, not physical display refreshes. " +
                "Validate presentation on a ProMotion iPhone; disable Low Power Mode.",
            color = Color(0xFFB7C7DD),
            style = MaterialTheme.typography.bodySmall
        )
    }
}
