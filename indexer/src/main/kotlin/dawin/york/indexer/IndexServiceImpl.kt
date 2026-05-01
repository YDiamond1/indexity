package dawin.york.indexer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

data class Details(val opened: Int)

class IndexServiceImpl(
    lexer: Lexer = WhitespaceLexer,
    index: TokenIndex<Path> = HashMapTokenIndex(),
    private val fileProvider: FileProvider = FileProviderImpl
) : IndexService {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine = IndexEngine(lexer, index)
    private val readDispatcher = Dispatchers.IO.limitedParallelism(16)
    private val stateMutex = Mutex()
    private val trackedDirs = ConcurrentHashMap<Path, Boolean>()
    private val openedFiles = AtomicInteger()
    private val textFiles = AtomicInteger()

    private val watcher = FileWatcher(
        scope = scope,
        onCreated  = { path -> scope.launch { handleCreated(path) } },
        onModified = { path -> scope.launch { handleModified(path) } },
        onDeleted  = { path -> scope.launch { handleDeleted(path) } },
    )

    init {
        watcher.start()
    }

    override suspend fun addFile(path: Path): Result<Unit> {
        val normalized = path.toAbsolutePath().normalize()
        if (!normalized.isRegularFile())
            return Result.failure(IllegalArgumentException("Not a regular file: $normalized"))
        return indexFile(normalized)
            .onSuccess { watcher.watchFile(normalized) }
    }

    override suspend fun addDirectory(path: Path, recursive: Boolean): Result<Details> {
        val normalized = path.toAbsolutePath().normalize()
        if (!normalized.isDirectory())
            return Result.failure(NotDirectoryException(normalized.toString()))

        val added = stateMutex.withLock {
            trackedDirs.putIfAbsent(normalized, recursive) == null
        }
        if (!added) return Result.success(Details(0))

        watcher.watchDirectory(normalized)
        val openedFiles = walkAndIndex(normalized, recursive)
        return Result.success(Details(openedFiles))
    }

    override suspend fun removeFile(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        engine.remove(normalized)
        watcher.unwatchFile(normalized)
    }

    override suspend fun removeDirectory(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        stateMutex.withLock { trackedDirs.remove(normalized) }
        engine.removeUnder(normalized)
        watcher.unwatchDirectory(normalized)
    }

    override fun search(token: String): Set<Path> = engine.search(token)

    override fun indexedFiles(): Set<Path> = engine.indexedFiles()

    override fun close() {
        scope.cancel()
        watcher.close()
    }

    private suspend fun indexFile(path: Path): Result<Unit> = withContext(readDispatcher) {
        openedFiles.incrementAndGet()
        fileProvider.open(path).fold(
            onSuccess = { reader -> runCatching {
                textFiles.incrementAndGet()
                reader.use { engine.index(path, it)
                } } },
            onFailure = { Result.failure(it) },
        )
    }

    private suspend fun indexFileSilently(path: Path) {
        if (!path.isRegularFile()) return
        indexFile(path)
    }

    private suspend fun walkAndIndex(dir: Path, recursive: Boolean) = withContext(Dispatchers.IO) {
        var openedFiles = 0
        if (recursive) {
            Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(subDir: Path, attrs: BasicFileAttributes): java.nio.file.FileVisitResult {
                    if (subDir != dir) {
                        println("visit directory: $subDir")
                        scope.launch { watcher.watchDirectory(subDir) }
                    }
                    return java.nio.file.FileVisitResult.CONTINUE
                }
                override fun visitFile(file: Path, attrs: BasicFileAttributes): java.nio.file.FileVisitResult {
                    println("open file: $file")
                    openedFiles++
                    scope.launch { indexFileSilently(file) }
                    return java.nio.file.FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(file: Path, exc: IOException): java.nio.file.FileVisitResult =
                    java.nio.file.FileVisitResult.CONTINUE
            })
        } else {
            Files.newDirectoryStream(dir).use { stream ->
                for (entry in stream) {
                    if (entry.isRegularFile()) {
                        openedFiles++
                        scope.launch { indexFileSilently(entry) }
                    }
                }
            }
        }
        openedFiles
    }

    private suspend fun handleCreated(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        if (normalized.isDirectory()) {
            val parentEntry = trackedDirs.entries.firstOrNull { (dir, _) -> normalized.startsWith(dir) }
            if (parentEntry != null) {
                watcher.watchDirectory(normalized)
                walkAndIndex(normalized, parentEntry.value)
            }
        } else {
            if (trackedDirs.keys.any { dir -> normalized.startsWith(dir) }) {
                indexFileSilently(normalized)
            }
        }
    }

    private suspend fun handleModified(path: Path) {
        indexFileSilently(path.toAbsolutePath().normalize())
    }

    private suspend fun handleDeleted(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        engine.remove(normalized)
        engine.removeUnder(normalized)
    }
}
