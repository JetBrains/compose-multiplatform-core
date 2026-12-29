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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

@OptIn(InternalComposeUiApi::class)
class NativeSkiaImageAssetTest {
    init {
        registerSkikoComposeImplementation()
    }

    @Test
    fun concurrentDrawsAndExternalEscape_areThreadSafeOnNative() = runBlocking {
        repeat(15) { round ->
            val expectedColor = if (round % 2 == 0) Color.Red else Color.Blue
            val shared = ImageBitmap(32, 32)
            Canvas(shared).drawRect(
                Rect(0f, 0f, 32f, 32f),
                Paint().apply { color = expectedColor },
            )

            val workers = List(4) { workerId ->
                async(Dispatchers.Default) {
                    val target = ImageBitmap(32, 32)
                    val targetCanvas = Canvas(target)
                    val paint = Paint()
                    repeat(40) { step ->
                        if (workerId == 0 && step == 20 && round % 3 == 0) {
                            shared.asSkiaBitmap()
                        } else if (step % 10 == 0) {
                            shared.prepareToDraw()
                        }
                        targetCanvas.drawImage(shared, Offset.Zero, paint)
                    }
                    assertEquals(expectedColor, target.toPixelMap()[16, 16])
                }
            }
            workers.awaitAll()
            if (round % 3 == 0) {
                val transient = shared.useSkiaImage {
                    assertFalse(it.isClosed)
                    it
                }
                assertTrue(transient.isClosed)
            } else {
                assertFalse(shared.useSkiaImage { it }.isClosed)
            }
        }
    }
}
