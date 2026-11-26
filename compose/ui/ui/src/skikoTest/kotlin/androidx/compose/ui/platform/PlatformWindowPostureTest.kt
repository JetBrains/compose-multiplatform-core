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

@file:OptIn(ExperimentalMediaQueryApi::class, InternalComposeUiApi::class)

package androidx.compose.ui.platform

import androidx.compose.ui.ExperimentalMediaQueryApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.UiMediaScope
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlatformWindowPostureTest {
    private val posture = PlatformWindowPosture(
        isTabletop = true,
        hingeList = listOf(
            PlatformWindowHinge(
                bounds = Rect(0f, 100f, 200f, 100f),
                isFlat = false,
                isVertical = false,
                isSeparating = true,
                isOccluding = false,
            ),
            PlatformWindowHinge(
                bounds = Rect(100f, 0f, 100f, 200f),
                isFlat = true,
                isVertical = true,
                isSeparating = false,
                isOccluding = false,
            ),
        ),
    )

    private val platformContext = object : PlatformContext.Empty() {
        override val windowPosture: PlatformWindowPosture = posture
    }

    @Test
    fun platformContextProvidesWindowPosture() {
        assertEquals(posture, platformContext.windowPosture)
    }

    @Test
    fun platformWindowPostureIsProjectedToUiMediaScope() {
        val mediaPosture = posture.toUiMediaScopePosture()

        assertTrue(mediaPosture.isTabletop)
        assertEquals(2, mediaPosture.folds.size)
        assertEquals(UiMediaScope.FoldState.HalfOpened, mediaPosture.folds[0].state)
        assertEquals(UiMediaScope.FoldOrientation.Horizontal, mediaPosture.folds[0].orientation)
        assertEquals(UiMediaScope.FoldState.Flat, mediaPosture.folds[1].state)
        assertEquals(UiMediaScope.FoldOrientation.Vertical, mediaPosture.folds[1].orientation)
    }

    @Test
    fun defaultPlatformContextPostureIsEmpty() {
        assertEquals(PlatformWindowPosture(), PlatformContext.Empty().windowPosture)
    }
}
