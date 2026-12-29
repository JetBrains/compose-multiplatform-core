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
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

private const val MIN_CLEANUP_INTERVAL = 64

internal actual class WeakKeysCache<K : Any, V: Any> {
    // TODO Use WeakHashMap once available https://youtrack.jetbrains.com/issue/KT-48075
    private val lock = SynchronizedObject()
    private var cache = HashMap<Key<K>, V>()
    private var removedSinceRebuild = 0
    private var operationsSinceCleanup = 0

    private fun cleanIfNeededLocked() {
        if (++operationsSinceCleanup < maxOf(MIN_CLEANUP_INTERVAL, cache.size)) {
            return
        }
        operationsSinceCleanup = 0
        val previousSize = cache.size
        if (cache.entries.removeAll { it.key.key == null }) {
            removedSinceRebuild += previousSize - cache.size
            if (removedSinceRebuild >= maxOf(MIN_CLEANUP_INTERVAL, cache.size)) {
                cache = HashMap(cache)
                removedSinceRebuild = 0
            }
        }
    }

    internal fun get(key: K): V? = synchronized(lock) {
        cleanIfNeededLocked()
        cache[LookupKey(key)]
    }

    internal fun put(key: K, value: V): V = synchronized(lock) {
        cleanIfNeededLocked()
        val weakKey = WeakKey(key)
        cache.remove(weakKey)
        cache[weakKey] = value
        value
    }

    actual inline fun getOrPut(key: K, loader: (K) -> V): V {
        get(key)?.let { return it }
        return put(key, loader(key))
    }

    private abstract class Key<K : Any> {
        abstract val key: K?

        final override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Key<*>) return false
            val a = key ?: return false
            val b = other.key ?: return false
            return a == b
        }
    }

    private class LookupKey<K : Any>(override val key: K) : Key<K>() {
        override fun hashCode(): Int = key.hashCode()
    }

    private class WeakKey<K : Any>(key: K) : Key<K>() {
        private val ref = WeakReference(key)
        private val hash: Int = key.hashCode()
        override val key: K? get() = ref.get()
        override fun hashCode(): Int = hash
    }
}
