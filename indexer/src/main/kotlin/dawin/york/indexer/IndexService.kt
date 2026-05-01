package dawin.york.indexer

import java.nio.file.Path

interface IndexService : AutoCloseable {
    suspend fun addFile(path: Path): Result<Unit>
    suspend fun addDirectory(path: Path, recursive: Boolean = true): Result<Details>
    suspend fun removeFile(path: Path)
    suspend fun removeDirectory(path: Path)
    fun search(token: String): Set<Path>
    fun indexedFiles(): Set<Path>
    override fun close()
}
