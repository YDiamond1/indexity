package dawin.york.indexer

import java.io.Reader
import java.nio.file.Path

internal class IndexEngine(
    private val lexer: Lexer = WhitespaceLexer,
    private val index: TokenIndex<Path> = HashMapTokenIndex(),
) {
    suspend fun index(key: Path, reader: Reader) {
        val tokens = lexer.tokenize(reader).toHashSet()
        index.add(key, tokens)
    }

    suspend fun remove(key: Path) = index.remove(key)

    suspend fun removeUnder(dir: Path) {
        index.keys().filter { it.startsWith(dir) }.forEach { index.remove(it) }
    }

    fun search(token: String): Set<Path> = index.search(token)

    fun indexedFiles(): Set<Path> = index.keys()
}
