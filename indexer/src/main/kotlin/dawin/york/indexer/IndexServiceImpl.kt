package dawin.york.indexer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

data class Details(val opened: Int)

class IndexServiceImpl(
    lexer: Lexer = WhitespaceLexer,
    index: TokenIndex<Path> = HashMapTokenIndex(),
    private val fileProvider: FileProvider = FileProviderImpl,
    private val isDebug: Boolean = false
) : IndexService {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine = IndexEngine(lexer, index, isDebug)
    private val readDispatcher = Dispatchers.IO.limitedParallelism(16)
    private val stateMutex = Mutex()
    private val trackedDirs = HashSet<Path>()
    private val trackedFiles = HashSet<Path>()

    private val watcher = FileWatcher(
        scope = scope,
        onCreated = { path -> scope.launch { handleCreated(path) } },
        onModified = { path -> scope.launch { handleModified(path) } },
        onDeleted = { path -> scope.launch { handleDeleted(path) } },
        isDebug = isDebug
    )

    init {
        watcher.start()
    }

    override suspend fun addFile(path: Path): Result<Unit> {
        val normalized = path.toAbsolutePath().normalize()

        if (!normalized.isRegularFile())
            return Result.failure(IllegalArgumentException("Not a regular file: $normalized"))

        return stateMutex.withLock {
            val coveredByDir = trackedDirs.any { dir -> normalized.startsWith(dir) }
            if (!coveredByDir) {
                indexFile(normalized).onSuccess {
                    trackedFiles.add(normalized)
                    watcher.watchFile(normalized)
                }
            } else {
                Result.failure(IllegalArgumentException("Already indexed: $normalized"))
            }
        }
    }

    override suspend fun addDirectory(path: Path): Result<Details> {
        val normalized = path.toAbsolutePath().normalize()
        if (!normalized.isDirectory())
            return Result.failure(NotDirectoryException(normalized.toString()))

        return stateMutex.withLock {
            if (!trackedDirs.add(normalized)) return@withLock Result.failure(IllegalArgumentException("already indexed: $normalized"))

            trackedFiles.forEach {
                if(it.startsWith(normalized)) {
                    trackedFiles.remove(it)
                    watcher.unwatchFile(it)
                }
            }

            val result = scope.async {
                watcher.watchDirectory(normalized)
                walkAndIndex(normalized)
            }

            Result.success(Details(result.await()))
        }
    }

    override suspend fun removeFile(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        stateMutex.withLock {
            if (!trackedFiles.remove(normalized)) return@withLock
            engine.remove(normalized)
            watcher.unwatchFile(normalized)
        }
    }

    override suspend fun removeDirectory(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        stateMutex.withLock {
            if (!trackedDirs.remove(normalized)) return@withLock
            removeDirectoryInternal(normalized)
            watcher.unwatchDirectory(normalized)
        }
    }

    override fun search(token: String): Set<Path> = engine.search(token)

    override fun indexedFiles(): Set<Path> = engine.indexedFiles()

    override fun close() {
        scope.cancel()
        watcher.close()
    }

    private suspend fun indexFile(path: Path): Result<Unit> = withContext(readDispatcher) {
        if (!path.isRegularFile()) return@withContext Result.success(Unit)

        fileProvider.open(path).fold(
            onSuccess = { reader ->
                runCatching {
                    reader.use { engine.index(path, it) }
                }
            },
            onFailure = { Result.failure(it) },
        )
    }

    private suspend fun walkAndIndex(
        dir: Path,
    ) = coroutineScope {
        val walkScope = this
        var opened = 0
        // possible problem if one of the coroutine will fail
        Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(subDir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!walkScope.isActive) return FileVisitResult.TERMINATE
                if (subDir != dir) {
                    if (isDebug) println("visiting dir $subDir")
                    walkScope.launch { watcher.watchDirectory(subDir) }
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!walkScope.isActive) return FileVisitResult.TERMINATE
                opened++
                if (isDebug) println("visiting file $file")
                walkScope.launch { indexFile(file) }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                if (!walkScope.isActive) return FileVisitResult.TERMINATE
                if (isDebug) println("failed visiting $file, exception ${exc.message}")
                return FileVisitResult.CONTINUE
            }

        })
        return@coroutineScope opened
    }

    private suspend fun handleCreated(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        if(isDebug) println("created new entry $normalized")
        val tracked = stateMutex.withLock {
            trackedDirs.any { dir -> normalized.startsWith(dir) && dir != normalized }
        }
        if (!tracked) return
        if (normalized.isDirectory()) {
            watcher.watchDirectory(normalized)
            walkAndIndex(normalized)
        } else {
            indexFile(normalized)
        }
    }

    private suspend fun handleModified(path: Path) {
        if (isDebug) println("modified  new entry $path")
        indexFile(path.toAbsolutePath().normalize())
    }

    private suspend fun handleDeleted(path: Path) {
        if(isDebug) println("deleted entry $path")
        val normalized = path.toAbsolutePath().normalize()
        stateMutex.withLock {
            if(path.isDirectory()) {
                removeDirectoryInternal(normalized)
            } else {
                trackedFiles.remove(normalized)
                engine.remove(normalized)
                watcher.unwatchFile(normalized)
            }
        }

    }

    private suspend fun removeDirectoryInternal(dir: Path) = coroutineScope {
        val scope = this
        Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (isDebug) println("deleting from tracking $file")
                scope.launch {
                    engine.remove(file)
                    watcher.unwatchFile(file)
                    trackedFiles.remove(file)
                }
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (isDebug) println("deleting from tracking $dir")
                scope.launch {
                    trackedDirs.remove(dir)
                    watcher.unwatchDirectory(dir)
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                if (!scope.isActive) return FileVisitResult.TERMINATE
                if (isDebug) println("failed visiting $file, exception ${exc.message}, continue")
                return FileVisitResult.CONTINUE
            }
        })
    }
}
