package dawin.york.app

import dawin.york.indexer.IndexService
import java.nio.file.Path

internal class Repl(private val service: IndexService, private val prefixSearch: Boolean = false) {

    suspend fun run() {
        printHelp()
        while (true) {
            print("> ")
            val line = readlnOrNull()?.trim() ?: break
            if (line.isBlank()) continue
            val stop = handle(line)
            if (stop) break
        }
    }

    private suspend fun handle(line: String): Boolean {
        val parts = line.split(Regex("\\s+"))
        return try {
            when {
                parts[0] == "exit" -> {
                    println("Goodbye.")
                    true
                }

                parts[0] == "help" -> {
                    printHelp()
                    false
                }

                parts[0] == "list" -> {
                    val files = service.indexedFiles()
                    if (files.isEmpty()) println("(no files indexed)")
                    else {
                        if (files.size > 20) {
                            println("Too much to show. Indexed ${files.size} files")
                        } else {
                            files.forEach(::println)
                        }
                    }
                    false
                }

                parts[0] == "search" && parts.size >= 2 -> {
                    val token = parts[1]
                    val results = service.search(token)
                    if (results.isEmpty()) println("No results for '$token'")
                    else {
                        println("${results.size} result(s) for '$token':")
                        results.forEach { println("  $it") }
                    }
                    false
                }

                parts[0] == "remove" && parts.size >= 2 -> {
                    val path = Path.of(parts[1])
                    if (path.toFile().isDirectory) {
                        service.removeDirectory(path)
                        println("Removed directory: $path")
                    } else {
                        service.removeFile(path)
                        println("Removed file: $path")
                    }
                    false
                }

                parts[0] == "add" && parts.size >= 3 && parts[1] == "file" -> {
                    val path = Path.of(parts[2])
                    service.addFile(path)
                        .onSuccess { println("Indexed: $path") }
                        .onFailure { println("Error: ${it.message}") }
                    false
                }

                parts[0] == "add" && parts.size >= 3 && parts[1] == "dir" -> {
                    val path = Path.of(parts[2])
                    service.addDirectory(path)
                        .onSuccess { println("number of opened ${it.opened}") }
                        .onFailure { println("Error: ${it.message}") }
                    false
                }

                else -> {
                    println("Unknown command: '$line'. Type 'help' for usage.")
                    false
                }
            }
        } catch (e: Exception) {
            println("Error: ${e.message}")
            false
        }
    }

    private fun printHelp() {
        val searchDescription = if (prefixSearch) "Search files by token prefix" else "Search for files containing exact word"
        println("""
            Mode: ${if (prefixSearch) "prefix search (TrieTokenIndex)" else "exact search (HashMapTokenIndex)"}
            Commands:
              add file <path>           Index a single file
              add dir <path>            Index directory recursively
              remove <path>             Remove file or directory from index
              search <word>             $searchDescription
              list                      List all indexed files
              help                      Show this help
              exit                      Quit
        """.trimIndent())
    }
}
