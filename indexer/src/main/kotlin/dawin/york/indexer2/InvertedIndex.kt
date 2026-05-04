package dawin.york.indexer2

interface InvertedIndex<K> {
    suspend fun add(key: K, tokens: Set<String>)
    suspend fun add(files: Map<K, Set<String>>)
    suspend fun remove(key: K)
    suspend fun remove(files: Set<K>)
    fun search(token: String): Set<K>
    fun keys(): Set<K>
}
