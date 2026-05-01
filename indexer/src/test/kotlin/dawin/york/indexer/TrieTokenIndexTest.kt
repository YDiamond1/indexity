package dawin.york.indexer

import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrieTokenIndexTest {

    @Test
    fun `exact token is found`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc1", setOf("hello"))
        assertTrue("doc1" in index.search("hello"))
    }

    @Test
    fun `prefix returns all matching keys`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc1", setOf("hello"))
        index.add("doc2", setOf("help"))
        index.add("doc3", setOf("world"))
        val results = index.search("hel")
        assertTrue("doc1" in results)
        assertTrue("doc2" in results)
        assertTrue("doc3" !in results)
    }

    @Test
    fun `search returns empty set for absent prefix`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc1", setOf("hello"))
        assertTrue(index.search("xyz").isEmpty())
    }

    @Test
    fun `remove eliminates key from results`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc1", setOf("hello"))
        index.remove("doc1")
        assertTrue(index.search("hel").isEmpty())
        assertTrue(index.search("hello").isEmpty())
    }

    @Test
    fun `re-adding same key removes stale tokens`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc1", setOf("old"))
        index.add("doc1", setOf("new"))
        assertTrue(index.search("old").isEmpty())
        assertTrue("doc1" in index.search("new"))
    }

    @Test
    fun `keys returns all indexed keys`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc1", setOf("a"))
        index.add("doc2", setOf("b"))
        assertEquals(setOf("doc1", "doc2"), index.keys())
    }

    @Test
    fun `keys does not include removed keys`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc1", setOf("a"))
        index.add("doc2", setOf("b"))
        index.remove("doc1")
        assertEquals(setOf("doc2"), index.keys())
    }

    @Test
    fun `single character prefix matches all words starting with it`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc1", setOf("apple"))
        index.add("doc2", setOf("avocado"))
        index.add("doc3", setOf("banana"))
        val results = index.search("a")
        assertTrue("doc1" in results)
        assertTrue("doc2" in results)
        assertTrue("doc3" !in results)
    }

    @Test
    fun `concurrent reads and writes do not throw`() = runBlocking {
        val index = TrieTokenIndex<String>()
        index.add("doc0", setOf("hello"))
        (1..50).map { i ->
            launch {
                if (i % 5 == 0) {
                    index.add("doc$i", setOf("token$i"))
                } else {
                    index.search("hel")
                    index.keys()
                }
            }
        }.joinAll()
    }
}
