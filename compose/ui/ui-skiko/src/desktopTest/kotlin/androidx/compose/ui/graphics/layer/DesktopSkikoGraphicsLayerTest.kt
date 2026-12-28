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

package androidx.compose.ui.graphics.layer

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SkiaGraphicsContext
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skia.impl.Stats

@OptIn(InternalComposeUiApi::class)
class DesktopSkikoGraphicsLayerTest {
    init {
        registerSkikoComposeImplementation()
    }

    @Test
    fun updateLayerProperties_doesNotLeakSkPaint() {
        val previousStatsEnabled = Stats.enabled
        val graphicsContext = SkiaGraphicsContext()
        try {
            val layer = graphicsContext.createGraphicsLayer()
            val tint = ColorFilter.tint(Color.Blue)
            layer.alpha = 0.5f
            layer.alpha = 1f

            Stats.enabled = true
            val paintsBefore = Stats.allocated.getOrDefault("Paint", 0)
            repeat(1_000) { i ->
                layer.alpha = if (i % 2 == 0) 0.5f else 0.75f
                layer.colorFilter = if (i % 2 == 0) tint else null
                layer.blendMode = if (i % 2 == 0) BlendMode.Multiply else BlendMode.SrcOver
                layer.compositingStrategy =
                    if (i % 2 == 0) CompositingStrategy.Offscreen else CompositingStrategy.Auto
            }
            layer.colorFilter = null
            layer.blendMode = BlendMode.SrcOver
            layer.compositingStrategy = CompositingStrategy.Auto
            layer.alpha = 1f
            graphicsContext.releaseGraphicsLayer(layer)
            layer.alpha = 0.25f

            val paintsAfter = Stats.allocated.getOrDefault("Paint", 0)
            // Background Cleaner finalization of paints from earlier tests can decrement the global counter.
            assertTrue(
                paintsAfter <= paintsBefore,
                "Expected no unclosed SkPaint allocations, but live count increased by ${paintsAfter - paintsBefore}",
            )
        } finally {
            Stats.enabled = previousStatsEnabled
            graphicsContext.close()
        }
    }
}
