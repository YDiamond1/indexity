package dawin.york.indexer

import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HashMapTokenIndexTest {

    @Test
    fun `search finds key after add`() = runBlocking {
        val index = HashMapTokenIndex<String>()
        index.add("doc1", setOf("hello", "world"))
        assertTrue("doc1" in index.search("hello"))
        assertTrue("doc1" in index.search("world"))
    }

    @Test
    fun `search returns empty set for absent token`() = runBlocking {
        val index = HashMapTokenIndex<String>()
        index.add("doc1", setOf("hello"))
        assertTrue(index.search("missing").isEmpty())
    }

    @Test
    fun `remove eliminates key from results`() = runBlocking {
        val index = HashMapTokenIndex<String>()
        index.add("doc1", setOf("hello"))
        index.remove("doc1")
        assertTrue(index.search("hello").isEmpty())
    }

    @Test
    fun `re-adding same key removes stale tokens`() = runBlocking {
        val index = HashMapTokenIndex<String>()
        index.add("doc1", setOf("old"))
        index.add("doc1", setOf("new"))
        assertTrue(index.search("old").isEmpty())
        assertTrue("doc1" in index.search("new"))
    }

    @Test
    fun `token entry is pruned when last key is removed`() = runBlocking {
        val index = HashMapTokenIndex<String>()
        index.add("doc1", setOf("shared"))
        index.add("doc2", setOf("shared"))
        index.remove("doc1")
        assertTrue("doc1" !in index.search("shared"))
        assertTrue("doc2" in index.search("shared"))
        index.remove("doc2")
        assertTrue(index.search("shared").isEmpty())
    }

    @Test
    fun `keys returns all indexed keys`() = runBlocking {
        val index = HashMapTokenIndex<String>()
        index.add("doc1", setOf("a"))
        index.add("doc2", setOf("b"))
        assertEquals(setOf("doc1", "doc2"), index.keys())
    }

    @Test
    fun `keys does not include removed keys`() = runBlocking {
        val index = HashMapTokenIndex<String>()
        index.add("doc1", setOf("a"))
        index.add("doc2", setOf("b"))
        index.remove("doc1")
        assertEquals(setOf("doc2"), index.keys())
    }

    @Test
    fun `concurrent reads and writes do not throw`() = runBlocking {
        val index = HashMapTokenIndex<String>()
        index.add("doc0", setOf("hello"))
        (1..50).map { i ->
            launch {
                if (i % 5 == 0) {
                    index.add("doc$i", setOf("token$i"))
                } else {
                    index.search("hello")
                    index.keys()
                }
            }
        }.joinAll()
    }
}
