package dawin.york.indexer

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class TrieTokenIndex<K> : TokenIndex<K> {

    private class Node<K> {
        val children: ConcurrentHashMap<Char, Node<K>> = ConcurrentHashMap()
        val keys: MutableSet<K> = ConcurrentHashMap.newKeySet()
    }

    private val root = Node<K>()
    private val writeLock = Mutex()
    private val forwardIndex = ConcurrentHashMap<K, Set<String>>()

    override suspend fun add(key: K, tokens: Set<String>) = writeLock.withLock {
        removeInternal(key)
        forwardIndex[key] = tokens
        for (token in tokens) {
            var node = root
            for (char in token) {
                node = node.children.getOrPut(char) { Node() }
            }
            node.keys.add(key)
        }
    }

    override suspend fun remove(key: K) = writeLock.withLock {
        removeInternal(key)
    }

    // Returns all keys whose indexed token starts with the given prefix
    override fun search(prefix: String): Set<K> {
        var node = root
        for (char in prefix) {
            node = node.children[char] ?: return emptySet()
        }
        val result = HashSet<K>()
        collectKeys(node, result)
        return result
    }

    override fun keys(): Set<K> = forwardIndex.keys.toHashSet()

    private fun collectKeys(node: Node<K>, result: MutableSet<K>) {
        result.addAll(node.keys)
        for (child in node.children.values) {
            collectKeys(child, result)
        }
    }

    private fun removeInternal(key: K) {
        val oldTokens = forwardIndex.remove(key) ?: return
        for (token in oldTokens) {
            var node: Node<K>? = root
            for (char in token) {
                node = node?.children?.get(char)
            }
            node?.keys?.remove(key)
        }
    }
}
