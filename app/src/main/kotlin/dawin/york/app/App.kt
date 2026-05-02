package dawin.york.app

import dawin.york.indexer.HashMapTokenIndex
import dawin.york.indexer.IndexServiceImpl
import dawin.york.indexer.TokenIndex
import dawin.york.indexer.TrieTokenIndex
import kotlinx.coroutines.runBlocking
import java.nio.file.Path

fun main(args: Array<String>) = runBlocking {
    val prefixSearch = "--prefix-search" in args
    val debug = "--debug" in args
    val index: TokenIndex<Path> = if (prefixSearch) TrieTokenIndex() else HashMapTokenIndex()
    IndexServiceImpl(index = index, isDebug = debug).use { service ->
        Repl(service, prefixSearch = prefixSearch).run()
    }
}
