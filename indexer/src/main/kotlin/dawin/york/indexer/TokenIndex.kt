package dawin.york.indexer

interface TokenIndex<K> {
    suspend fun add(key: K, tokens: Set<String>)
    suspend fun remove(key: K)
    fun search(token: String): Set<K>
    fun keys(): Set<K>
}
