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

package androidx.compose.ui.window

import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.node.FrameRateVoteCollector
import androidx.compose.ui.uikit.utils.CMPFrameRateRangeDefault
import kotlin.test.Test
import kotlin.test.assertEquals
import platform.QuartzCore.CADisplayLink
import platform.darwin.NSInteger

class DisplayLinkFrameRateTest {

    private val displayLink = FakeDisplayLink()
    private val frameRate = DisplayLinkFrameRate(displayLink).apply {
        maximumFramesPerSecond = 120
    }
    private val defaultFps = CMPFrameRateRangeDefault.preferred.toLong()

    private fun voteAndApply(rate: Float = Float.NaN, category: Float = 0f): Long {
        frameRate.voteFrameRate(frameRate = rate, frameRateCategory = category)
        frameRate.updateFrameRateIfNeeded()
        assertEquals(frameRate.preferredFramesPerSecond, displayLink.preferredFramesPerSecond)
        return displayLink.preferredFramesPerSecond
    }

    @Test
    fun categoryAndEmptyVotesResolveExpectedPreferredFrameRates() {
        assertEquals(120L, voteAndApply(category = FrameRateCategory.High.value))
        assertEquals(defaultFps, voteAndApply(category = FrameRateCategory.Default.value))

        frameRate.voteFrameRate(Float.NaN, FrameRateCategory.High.value)
        assertEquals(120L, voteAndApply(category = FrameRateCategory.Default.value))

        assertEquals(60L, voteAndApply(category = FrameRateCategory.Normal.value))
        assertEquals(60L, voteAndApply(rate = Float.NaN, category = 0f))
        assertEquals(60L, voteAndApply(rate = Float.NaN, category = -1f))
    }

    @Test
    fun explicitFrameRateTakesPrecedenceOverDefaultCategory() {
        assertEquals(30L, voteAndApply(rate = 30f, category = FrameRateCategory.Default.value))

        frameRate.voteFrameRate(Float.NaN, FrameRateCategory.Default.value)
        assertEquals(45L, voteAndApply(rate = 45f))

        frameRate.voteFrameRate(60f, 0f)
        assertEquals(60L, voteAndApply(category = FrameRateCategory.Default.value))
    }

    @Test
    fun collectorForwardsDefaultAndDemandingCategoryVotes() {
        val collector = FrameRateVoteCollector(frameRate::voteFrameRate)
        fun submitAndApply(vararg votes: Float): Long {
            votes.forEach(collector::collectVote)
            collector.submitVoteIfNeeded()
            frameRate.updateFrameRateIfNeeded()
            return displayLink.preferredFramesPerSecond
        }

        assertEquals(120L, submitAndApply(FrameRateCategory.High.value))
        assertEquals(defaultFps, submitAndApply(FrameRateCategory.Default.value))
        assertEquals(120L, submitAndApply(FrameRateCategory.High.value, FrameRateCategory.Default.value))
        assertEquals(60L, submitAndApply(FrameRateCategory.Default.value, FrameRateCategory.Normal.value))
        assertEquals(30L, submitAndApply(30f))
        assertEquals(30L, submitAndApply())
    }

    private class FakeDisplayLink : CADisplayLink() {
        private var currentPreferredFramesPerSecond: NSInteger = 0

        override fun preferredFramesPerSecond(): NSInteger = currentPreferredFramesPerSecond

        override fun setPreferredFramesPerSecond(preferredFramesPerSecond: NSInteger) {
            currentPreferredFramesPerSecond = preferredFramesPerSecond
        }
    }
}
