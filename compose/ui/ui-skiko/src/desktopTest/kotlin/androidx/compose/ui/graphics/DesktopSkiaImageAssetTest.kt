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

package androidx.compose.ui.graphics

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.IRect
import org.jetbrains.skia.impl.Stats
import org.jetbrains.skia.impl.use

@OptIn(InternalComposeUiApi::class)
class DesktopSkiaImageAssetTest {
    init {
        registerSkikoComposeImplementation()
    }

    @Test
    fun repeatedDrawsAndMutations_doNotLeakCachedSkiaImages() {
        val previousStatsEnabled = Stats.enabled
        val retained = List(20) { ImageBitmap(16, 16) }
        val atlas = ImageBitmap(16, 8)
        val targetCanvas = Canvas(ImageBitmap(16, 16))
        val drawPaint = Paint()
        val redPaint = Paint().apply { color = Color.Red }
        val bluePaint = Paint().apply { color = Color.Blue }
        try {
            retained.forEach { Canvas(it).drawRect(Rect(0f, 0f, 16f, 16f), redPaint) }
            Canvas(atlas).apply {
                drawRect(Rect(0f, 0f, 8f, 8f), redPaint)
                drawRect(Rect(8f, 0f, 16f, 8f), bluePaint)
            }

            Bitmap().use { subsetTile ->
                assertTrue(atlas.asSkiaBitmap().extractSubset(subsetTile, IRect.makeXYWH(0, 0, 8, 8)))
                val wrappedSubset = subsetTile.asComposeImageBitmap()

                Stats.enabled = true
                val imagesBefore = Stats.allocated.getOrDefault("Image", 0)
                val pixmapsBefore = Stats.allocated.getOrDefault("Pixmap", 0)
                val colorSpacesBefore = Stats.allocated.getOrDefault("ColorSpace", 0)

                repeat(50) { retained.forEach { targetCanvas.drawImage(it, Offset.Zero, drawPaint) } }
                assertTrue(Stats.allocated.getOrDefault("Image", 0) <= imagesBefore + retained.size)
                val cachedBeforeHitLoop = retained[0].useSkiaImage { it }
                val imagesBeforeHitLoop = Stats.allocated.getOrDefault("Image", 0)
                repeat(100) { targetCanvas.drawImage(retained[0], Offset.Zero, drawPaint) }
                assertTrue(Stats.allocated.getOrDefault("Image", 0) <= imagesBeforeHitLoop)
                assertSame(cachedBeforeHitLoop, retained[0].useSkiaImage { it })

                repeat(50) { step ->
                    val fill = if (step % 2 == 0) bluePaint else redPaint
                    retained.forEach { bitmap ->
                        Canvas(bitmap).drawRect(Rect(0f, 0f, 16f, 16f), fill)
                        bitmap.prepareToDraw()
                        targetCanvas.drawImage(bitmap, Offset.Zero, drawPaint)
                    }
                    val tileX = if (step % 2 == 0) 8 else 0
                    assertTrue(atlas.asSkiaBitmap().extractSubset(subsetTile, IRect.makeXYWH(tileX, 0, 8, 8)))
                    targetCanvas.drawImage(wrappedSubset, Offset.Zero, drawPaint)
                    targetCanvas.drawImage(wrappedSubset, Offset.Zero, drawPaint)
                }
                assertTrue(Stats.allocated.getOrDefault("Image", 0) <= imagesBefore + retained.size + 1)
                assertTrue(Stats.allocated.getOrDefault("Pixmap", 0) <= pixmapsBefore)
                assertTrue(Stats.allocated.getOrDefault("ColorSpace", 0) <= colorSpacesBefore + 1)
                assertEquals(20, retained.size)
            }
        } finally {
            Stats.enabled = previousStatsEnabled
        }
    }

    @Test
    fun concurrentDraws_shareCachedSkiaImageSafely() {
        val errors = ConcurrentLinkedQueue<Throwable>()
        repeat(20) { round ->
            val expectedColor = if (round % 2 == 0) Color.Red else Color.Blue
            val shared = ImageBitmap(32, 32)
            Canvas(shared).drawRect(Rect(0f, 0f, 32f, 32f), Paint().apply { color = expectedColor })

            val startGate = CountDownLatch(1)
            val doneGate = CountDownLatch(4)
            repeat(4) {
                Thread {
                    val localTarget = ImageBitmap(32, 32)
                    val localCanvas = Canvas(localTarget)
                    val localPaint = Paint()
                    try {
                        startGate.await()
                        repeat(50) { localCanvas.drawImage(shared, Offset.Zero, localPaint) }
                        assertEquals(expectedColor, localTarget.toPixelMap()[16, 16])
                    } catch (t: Throwable) {
                        errors.add(t)
                    } finally {
                        doneGate.countDown()
                    }
                }.start()
            }
            startGate.countDown()
            assertTrue(doneGate.await(15, TimeUnit.SECONDS))
            assertTrue(errors.isEmpty(), "Unexpected concurrent draw errors: $errors")
            assertFalse(shared.useSkiaImage { it.isClosed })
        }
    }
}
