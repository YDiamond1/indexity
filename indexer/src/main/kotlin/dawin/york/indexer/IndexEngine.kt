package dawin.york.indexer

import java.io.Reader
import java.nio.file.Path

internal class IndexEngine(
    private val lexer: Lexer = WhitespaceLexer,
    private val index: TokenIndex<Path> = HashMapTokenIndex(),
    private val isDebug: Boolean = false
) {
    suspend fun index(key: Path, reader: Reader) {
        if(isDebug) println("tokenizing: $key")
        val tokens = lexer.tokenize(reader).toHashSet()
        if(isDebug) println("adding to index: $key")
        index.add(key, tokens)
    }

    suspend fun remove(key: Path) = index.remove(key)

    fun search(token: String): Set<Path> = index.search(token)

    fun indexedFiles(): Set<Path> = index.keys()
}
