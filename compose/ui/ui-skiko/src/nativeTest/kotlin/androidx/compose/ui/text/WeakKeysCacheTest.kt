/*
 * Copyright 2023 The Android Open Source Project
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

package androidx.compose.ui.text

import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

@OptIn(NativeRuntimeApi::class)
class WeakKeysCacheTest {
    data class MyKey(val v: Int)

    @Test
    fun clearOnGC() {
        val cache = WeakKeysCache<MyKey, Int>()
        var created = 0

        // Accessing to weak reference creates strong one in stack now.
        // So to make GC work, wrap it into separate function.
        fun checkCache(expected: Int) {
            assertEquals(expected, cache.getOrPut(MyKey(42)) { ++created })
            assertEquals(expected, cache.getOrPut(MyKey(42)) { ++created })
        }
        checkCache(1)
        GC.collect()
        checkCache(2)
    }

    @Test
    fun repeatedHitsDoNotRetainValuesWhoseKeysWereCollected() {
        val cache = WeakKeysCache<MyKey, Any>()
        val pinned = MyKey(0)
        val stable = cache.getOrPut(pinned) { Any() }

        fun cacheTemporaryValue(): Pair<WeakReference<MyKey>, WeakReference<Any>> {
            val key = MyKey(1)
            val value = cache.getOrPut(key) { Any() }
            return WeakReference(key) to WeakReference(value)
        }

        val (key, value) = cacheTemporaryValue()
        GC.collect()
        assertEquals(null, key.get(), "Temporary key still reachable")
        repeat(4096) {
            assertEquals(stable, cache.getOrPut(pinned) { error("Live entry lost") })
        }
        GC.collect()
        assertEquals(null, value.get(), "Dead key still retains a value after 4096 live cache hits")
        assertEquals(stable, cache.getOrPut(pinned) { error("Live entry lost") })
    }

    @Test
    fun largeCacheReleasesTemporaryValuesDuringLiveHitsOnly() {
        val cache = WeakKeysCache<MyKey, Any>()
        val pinned = MyKey(0)
        val stable = cache.getOrPut(pinned) { Any() }

        fun populate(): List<Pair<WeakReference<MyKey>, WeakReference<Any>>> {
            val keys = List(256) { MyKey(it + 1) }
            val refs = keys.map { key ->
                WeakReference(key) to WeakReference(cache.getOrPut(key) { Any() })
            }
            assertEquals(256, keys.last().v)
            return refs
        }

        val refs = populate()
        GC.collect()
        assertEquals(0, refs.count { it.first.get() != null })
        repeat(257) {
            assertEquals(stable, cache.getOrPut(pinned) { error("Live key lost") })
        }
        GC.collect()
        assertEquals(0, refs.count { it.second.get() != null })
        assertEquals(stable, cache.getOrPut(pinned) { error("Live key lost") })
    }

    private class CollidingKey(val id: Int) {
        override fun hashCode(): Int = 7
        override fun equals(other: Any?): Boolean = other is CollidingKey && id == other.id
    }

    @Test
    fun collidingKeysAndGcCleanup() {
        val cache = WeakKeysCache<CollidingKey, Int>()
        val pinned = CollidingKey(1)
        var created = 0

        assertEquals(1, cache.getOrPut(pinned) { ++created })

        fun populateTransient() {
            assertEquals(2, cache.getOrPut(CollidingKey(2)) { ++created })
            assertEquals(2, cache.getOrPut(CollidingKey(2)) { ++created })
        }
        populateTransient()
        GC.collect()

        assertEquals(1, cache.getOrPut(CollidingKey(1)) { ++created })
        fun repopulateTransient() {
            assertEquals(3, cache.getOrPut(CollidingKey(2)) { ++created })
        }
        repopulateTransient()
        assertEquals(1, cache.getOrPut(pinned) { ++created })
    }

    @Test
    fun reentrantPutWithEqualKeyReplacesStoredWeakReference() {
        val cache = WeakKeysCache<MyKey, String>()
        val otherPinned = MyKey(0)
        val pinned = MyKey(7)
        cache.getOrPut(otherPinned) { "zero" }

        fun insertTransientEqualKey() {
            assertEquals("inner", cache.getOrPut(MyKey(7)) { "inner" })
        }

        val outer = cache.getOrPut(pinned) {
            insertTransientEqualKey()
            "outer"
        }
        assertEquals("outer", outer)

        GC.collect()
        repeat(128) {
            assertEquals("zero", cache.getOrPut(otherPinned) { error("Pinned entry lost") })
        }
        assertEquals("outer", cache.getOrPut(pinned) { error("Pinned equal key was evicted") })
    }

    @Test
    fun concurrentGetOrPutAcrossThreadsIsThreadSafe() = runBlocking {
        val cache = WeakKeysCache<MyKey, Int>()
        val sharedKeys = List(16) { MyKey(it) }
        repeat(6) { round ->
            val jobs = List(4) { worker ->
                async(Dispatchers.Default) {
                    repeat(80) { step ->
                        val shared = sharedKeys[step % sharedKeys.size]
                        assertEquals(shared.v, cache.getOrPut(shared) { it.v })
                        val transientId = 1_000 + round * 1_000 + worker * 100 + step
                        assertEquals(transientId, cache.getOrPut(MyKey(transientId)) { it.v })
                    }
                }
            }
            jobs.awaitAll()
            GC.collect()
        }
        sharedKeys.forEach { key ->
            assertEquals(key.v, cache.getOrPut(key) { error("Shared key ${key.v} missing") })
        }
    }
}
