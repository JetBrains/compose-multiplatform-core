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

package androidx.compose.ui.platform

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.uikit.utils.CMPViewReservedRegion
import androidx.compose.ui.uikit.utils.CMPHingeStatusClosed
import androidx.compose.ui.uikit.utils.CMPHingeStatusFullyOpen
import androidx.compose.ui.uikit.utils.CMPHingeStatusPartiallyOpen
import androidx.compose.ui.unit.Density
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIEdgeInsetsMake

class WindowPostureMappingTest {
    private val density = Density(2f)

    private fun reservedRegion(
        x: Double,
        y: Double,
        width: Double,
        height: Double,
        leftMargin: Double = 0.0,
        topMargin: Double = 0.0,
        rightMargin: Double = 0.0,
        bottomMargin: Double = 0.0,
        active: Boolean = true,
    ) = CMPViewReservedRegion(
        frame = CGRectMake(x, y, width, height),
        margins = UIEdgeInsetsMake(topMargin, leftMargin, bottomMargin, rightMargin),
        active = active,
    )

    @Test
    fun mapsPartiallyOpenHorizontalHingeWithMarginsAndOcclusion() {
        val posture = UIKitWindowPostureSnapshot(
            hinge = UIKitWindowHingeSnapshot(
                status = CMPHingeStatusPartiallyOpen,
                angle = 1.2,
            ),
            divisionRegions = listOf(
                reservedRegion(
                    x = 10.0,
                    y = 20.0,
                    width = 100.0,
                    height = 10.0,
                    leftMargin = 2.0,
                    topMargin = 3.0,
                    rightMargin = 4.0,
                    bottomMargin = 5.0,
                )
            ),
            occlusionRegions = listOf(
                reservedRegion(x = 0.0, y = 24.0, width = 200.0, height = 1.0)
            ),
        ).toPlatformWindowPosture(density)

        assertTrue(posture.isTabletop)
        assertEquals(1, posture.hingeList.size)

        val hinge = posture.hingeList.single()
        assertEquals(Rect(24f, 46f, 212f, 50f), hinge.bounds)
        assertFalse(hinge.isFlat)
        assertFalse(hinge.isVertical)
        assertTrue(hinge.isSeparating)
        assertTrue(hinge.isOccluding)
    }

    @Test
    fun mapsFullyOpenVerticalHingeWithoutOcclusion() {
        val posture = UIKitWindowPostureSnapshot(
            hinge = UIKitWindowHingeSnapshot(
                status = CMPHingeStatusFullyOpen,
                angle = PI,
            ),
            divisionRegions = listOf(
                reservedRegion(x = 50.0, y = 0.0, width = 0.0, height = 200.0, active = false)
            ),
            occlusionRegions = listOf(
                reservedRegion(x = 0.0, y = 210.0, width = 200.0, height = 10.0)
            ),
        ).toPlatformWindowPosture(density)

        assertFalse(posture.isTabletop)
        assertEquals(1, posture.hingeList.size)

        val hinge = posture.hingeList.single()
        assertEquals(Rect(100f, 0f, 100f, 400f), hinge.bounds)
        assertTrue(hinge.isFlat)
        assertTrue(hinge.isVertical)
        assertFalse(hinge.isSeparating)
        assertFalse(hinge.isOccluding)
    }

    @Test
    fun ignoresClosedAndMissingHinges() {
        val closedPosture = UIKitWindowPostureSnapshot(
            hinge = UIKitWindowHingeSnapshot(
                status = CMPHingeStatusClosed,
                angle = 0.0,
            ),
            divisionRegions = listOf(reservedRegion(0.0, 0.0, 100.0, 100.0)),
        ).toPlatformWindowPosture(density)
        val missingHingePosture = UIKitWindowPostureSnapshot().toPlatformWindowPosture(density)

        assertEquals(PlatformWindowPosture(), closedPosture)
        assertEquals(PlatformWindowPosture(), missingHingePosture)
    }
}
