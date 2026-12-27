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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.clearSkikoComposeImplementation
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Path as SkPath
import org.jetbrains.skia.PathBuilder as SkPathBuilder
import org.jetbrains.skia.PathFillMode

@OptIn(InternalComposeUiApi::class)
class SkikoPathTest {

    @BeforeTest
    fun setup() {
        registerSkikoComposeImplementation()
    }

    @AfterTest
    fun tearDown() {
        clearSkikoComposeImplementation()
    }

    @Test
    fun asSkiaPath_observesSubsequentComposeMutations() {
        val path = Path().apply {
            moveTo(10f, 20f)
            lineTo(30f, 40f)
        }

        val retainedPath = path.asSkiaPath()

        path.lineTo(50f, 60f)

        val expected = Path().apply {
            moveTo(10f, 20f)
            lineTo(30f, 40f)
            lineTo(50f, 60f)
        }

        assertEquals(expected.toSvg(), path.toSvg())
        assertContentEquals(expected.asSkiaPath().serializeToBytes(), retainedPath.serializeToBytes())
    }

    @Test
    fun asComposePath_marksOriginalSkiaPathAsObserved() {
        val skiaPath = SkPathBuilder()
            .moveTo(10f, 20f)
            .lineTo(30f, 40f)
            .snapshot()
        val composePath = skiaPath.asComposePath()

        composePath.lineTo(50f, 60f)

        val expected = Path().apply {
            moveTo(10f, 20f)
            lineTo(30f, 40f)
            lineTo(50f, 60f)
        }

        assertEquals(expected.toSvg(), composePath.toSvg())
        assertContentEquals(expected.asSkiaPath().serializeToBytes(), skiaPath.serializeToBytes())
    }

    @Test
    fun isEmpty() {
        val path = Path()
        assertTrue(path.isEmpty)

        path.addRect(Rect(0f, 0f, 16f, 16f))

        assertFalse(path.isEmpty)
    }

    @Test
    fun isConvex() {
        val path = Path()
        assertTrue(path.isConvex)

        path.addRect(Rect(0f, 0f, 8f, 8f))
        assertTrue(path.isConvex)

        path.addRect(Rect(8f, 8f, 16f, 16f))
        assertFalse(path.isConvex)
    }

    @Test
    fun getBounds() {
        val path = Path()
        assertEquals(Rect(0f, 0f, 0f, 0f), path.getBounds())

        path.addRect(Rect(0f, 0f, 8f, 8f))
        assertEquals(Rect(0f, 0f, 8f, 8f), path.getBounds())

        path.addRect(Rect(8f, 8f, 16f, 16f))
        assertEquals(Rect(0f, 0f, 16f, 16f), path.getBounds())
    }

    @Test
    fun initialParameters() {
        val path = Path()

        assertEquals(PathFillType.NonZero, path.fillType)
    }

    @Test
    fun resetPreservesFillType() {
        val path = Path()

        path.fillType = PathFillType.EvenOdd
        path.reset()

        assertEquals(PathFillType.EvenOdd, path.fillType)
    }

    @Test
    fun rewindClearsPath() {
        val path = Path().apply {
            addRect(Rect(0f, 0f, 100f, 200f))
        }
        assertFalse(path.isEmpty)

        path.rewind()

        assertTrue(path.isEmpty)
    }

    @Test
    fun resetDiscardsPendingChanges() {
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(0f, 0f, 100f, 200f))
        }

        path.reset()

        assertTrue(path.isEmpty)
        assertEquals(PathFillType.EvenOdd, path.fillType)
    }

    @Test
    fun resetPreservesFillTypeSetOnSkiaPath() {
        val skiaPath = SkPath()
        val path = skiaPath.asComposePath()

        skiaPath.fillMode = PathFillMode.EVEN_ODD
        path.reset()

        assertEquals(PathFillType.EvenOdd, path.fillType)
        assertEquals(PathFillMode.EVEN_ODD, skiaPath.fillMode)
    }

    @Test
    fun addPathToItselfWithPendingChanges() {
        val path = Path().apply {
            moveTo(10f, 20f)
            lineTo(30f, 40f)
        }

        path.addPath(path)

        val expected = Path().apply {
            moveTo(10f, 20f)
            lineTo(30f, 40f)
            moveTo(10f, 20f)
            lineTo(30f, 40f)
        }
        assertEquals(expected.toSvg(), path.toSvg())
    }

    @Test
    fun readingPathDoesNotCreatePathBuilder() {
        val skiaPath = SkPathBuilder()
            .moveTo(10f, 20f)
            .lineTo(30f, 40f)
            .detach()
        val path = skiaPath.asComposePath() as SkiaBackedPath

        path.fillType
        path.isEmpty
        path.isConvex
        path.getBounds()
        path.asSkiaPath()

        assertNull(path.pathBuilder)
    }

    @Test
    fun pathBuilderIsReleasedWhenPathIsMaterialized() {
        val path = Path() as SkiaBackedPath
        path.moveTo(10f, 20f)
        path.lineTo(30f, 40f)

        path.materializeSkiaPath()

        assertNull(path.pathBuilder)
    }

    @Test
    fun pathBuilderIsReleasedAfterOp() {
        val path = Path() as SkiaBackedPath
        path.addRect(Rect(0f, 0f, 1f, 1f))

        path.op(
            path1 = Path().apply { addRect(Rect(0f, 0f, 8f, 8f)) },
            path2 = Path().apply { addRect(Rect(4f, 0f, 16f, 8f)) },
            operation = PathOperation.Union
        )

        assertNull(path.pathBuilder)
        assertEquals(Rect(0f, 0f, 16f, 8f), path.getBounds())
    }

    @Test
    fun emptyMeasuredSegmentDoesNotKeepPathBuilder() {
        val path = Path() as SkiaBackedPath

        val hasSegment = PathMeasure().getSegment(0f, 10f, path)

        assertFalse(hasSegment)
        assertNull(path.pathBuilder)
    }

    @Test
    fun editsAfterMaterializationContinuePath() {
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            moveTo(10f, 20f)
            lineTo(30f, 40f)
            close()
        }
        path.materializeSkiaPath()

        // Starts at the first point of the closed contour
        path.relativeLineTo(5f, 5f)

        val expected = Path().apply {
            moveTo(10f, 20f)
            lineTo(30f, 40f)
            close()
            moveTo(10f, 20f)
            lineTo(15f, 25f)
        }
        assertEquals(expected.toSvg(), path.toSvg())
        assertEquals(PathFillType.EvenOdd, path.fillType)
    }
}
