package dawin.york.indexer2

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class HashMapInvertedIndex<K> : InvertedIndex<K> {
    private val writeLock     = Mutex()
    private val invertedIndex = ConcurrentHashMap<String, MutableSet<K>>()
    private val forwardIndex  = ConcurrentHashMap<K, Set<String>>()

    override suspend fun add(key: K, tokens: Set<String>) = writeLock.withLock {
        addInternal(key, tokens)
    }


    override suspend fun add(files: Map<K, Set<String>>) = writeLock.withLock {
        files.forEach{
            addInternal(it.key, it.value)
        }
    }

    override suspend fun remove(files: Set<K>) = writeLock.withLock {
        files.forEach{
            removeInternal(it)
        }
    }

    override suspend fun remove(key: K) = writeLock.withLock {
        removeInternal(key)
    }

    override fun search(token: String): Set<K> =
        invertedIndex[token]?.toHashSet() ?: emptySet()

    override fun keys(): Set<K> =
        forwardIndex.keys.toHashSet()

    private fun addInternal(key: K, tokens: Set<String>) {
        removeInternal(key)
        forwardIndex[key] = tokens
        for (token in tokens) {
            invertedIndex.getOrPut(token) { ConcurrentHashMap.newKeySet() }.add(key)
        }
    }

    private fun removeInternal(key: K) {
        val oldTokens = forwardIndex.remove(key) ?: return
        for (token in oldTokens) {
            val keys = invertedIndex[token] ?: continue
            keys.remove(key)
            if (keys.isEmpty()) invertedIndex.remove(token)
        }
    }
}
