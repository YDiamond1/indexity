package dawin.york.indexer2


import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.FileVisitor
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.filterKeys
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

interface NewIndexService {
    suspend fun include(path: Path)
    suspend fun exclude(path: Path)
    fun search(string: String): Set<Path>
    fun indexedFiles(): Set<Path>
    fun close()
}


internal class NewIndexServiceImpl(
    private val fileProvider: FileProvider,
    private val lexer: Lexer,
    private val invertedIndex: InvertedIndex<Path>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob())
) : NewIndexService {

    private val readDispatcher = Dispatchers.IO.limitedParallelism(16)
    private val transaction = Mutex()

    private val includedFiles = ConcurrentHashMap.newKeySet<Path>()
    private val excludedFiles = ConcurrentHashMap.newKeySet<Path>()
    private val includedDirs = ConcurrentHashMap.newKeySet<Path>()
    private val excludedDirs = ConcurrentHashMap.newKeySet<Path>()

    private val fileWatcher = FileWatcher(
        scope = scope,
        {scope.launch{ onCreated(it) }},
        {scope.launch{ onModified(it) }},
        {scope.launch{ onDeleted(it) }}
        )

    private suspend fun onCreated(path: Path) {
        if(includedDirs.contains(path.parent)) {
            if (path.isDirectory()) {
                onCreatedDirectory(path)
            } else if (path.isRegularFile()) {
                onCreatedFile(path)
            }
        }
    }

    private suspend fun onDeleted(path: Path) {
        if(includedDirs.contains(path.parent) && !excludedDirs.contains(path) && !excludedFiles.contains(path)) {
            if (path.isDirectory()) {
                onDeletedDirectory(path)
            } else if (path.isRegularFile()) {
                onDeletedFile(path)
            }
        }
    }

    private suspend fun onDeletedFile(path: Path) {
        if(!includedFiles.contains(path)) {
            return
        }

        transaction.withLock {
            if(!includedFiles.contains(path)) {
                return@withLock
            }
            includedFiles.remove(path)
            invertedIndex.remove(path)
            fileWatcher.unwatchFile(path)
        }
    }

    private suspend fun onDeletedDirectory(path: Path) {
        val scannedDirs = HashSet<Path>()
        val scannedFiles = HashSet<Path>()
        withContext(readDispatcher) {
            visit(path) {
                when (it.kind) {
                    Type.FILE -> scannedFiles.add(it.path)
                    Type.DIRECTORY -> scannedDirs.add(it.path)
                }
            }
        }

        if(!includedDirs.contains(path)) {
            return
        }

        transaction.withLock {
            if(!includedDirs.contains(path)) {
                return@withLock
            }
            includedFiles.removeAll(scannedFiles)
            excludedFiles.removeAll(scannedDirs)
            excludedDirs.removeAll(scannedDirs)
            includedDirs.removeAll(scannedDirs)
            invertedIndex.remove(scannedFiles)

            fileWatcher
        }
    }

    private suspend fun onCreatedFile(path: Path) {
        if (excludedDirs.contains(path.parent) || excludedFiles.contains(path)) {
            return
        }

        val tokens = withContext(readDispatcher) {
            tokenizedFile(path)
        }

        if (excludedDirs.contains(path.parent) || excludedFiles.contains(path)) {
            return
        }

        transaction.withLock {
            if ((includedDirs.contains(path.parent) && !includedFiles.contains(path)) || excludedDirs.contains(path.parent) || excludedFiles.contains(path)) {
                return@withLock
            }

            includedFiles.add(path)
            invertedIndex.add(path, tokens)
            fileWatcher.watchFile(path)
        }
    }

    private suspend fun onCreatedDirectory(path: Path) {
        val scannedDirs = HashSet<Path>()
        val scannedFiles = ConcurrentHashMap<Path, Set<String>>()

        withContext(readDispatcher) {
            visit(path) {
                when (it.kind) {
                    Type.FILE -> launch { scannedFiles[it.path] = tokenizedFile(it.path) }
                    Type.DIRECTORY -> scannedDirs.add(it.path)
                }
            }
        }

        if(!includedDirs.contains(path.parent) || excludedDirs.contains(path.parent)) {
            return
        }

        transaction.withLock {
            val temp: Path? = findExcludedDir(path)
            if(includedDirs.contains(path.parent) && !excludedDirs.contains(temp) && !excludedDirs.contains(path)) { // duplication looks like we need to introduce kinda sec of exclusion level for include directory

                val filteredFiles = scannedFiles.filterKeys { !excludedFiles.contains(it) && !includedFiles.contains(it) }
                val filteredDirs = scannedDirs.filterTo(HashSet()) { !excludedDirs.contains(it) && !includedDirs.contains(it) }

                val filePaths = filteredFiles.keys
                includedFiles.addAll(filePaths)
                includedDirs.addAll(filteredDirs)

                invertedIndex.add(filteredFiles)
                fileWatcher.watchFile(normalized)
            }
        }
    }

    private fun findExcludedDir(path: Path): Path? {
        var temp: Path? = path
        while (temp?.parent != null && !excludedDirs.contains(temp.parent)) {
            temp = temp.parent
        }
        return temp
    }

    private suspend fun onModified(path: Path) {

        if(path.isRegularFile() && includedFiles.contains(path) && !excludedFiles.contains(path)) {

            val tokens = withContext(readDispatcher) {
                tokenizedFile(path)
            }

            transaction.withLock {
                if(includedFiles.contains(path) && !excludedFiles.contains(path)) {
                    invertedIndex.add(path, tokens)
                }
            }

        }
    }

    override suspend fun include(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        if (normalized.isDirectory()) {
            includeDirectory(normalized)
        } else if (normalized.isRegularFile()) {
            includeFile(normalized)
        } else {
            throw IllegalArgumentException("Not a regular file: $normalized")
        }
    }

    private suspend fun includeDirectory(normalized: Path) {
        if (includedDirs.contains(normalized)) {
            return
        }
        val scannedDirs = HashSet<Path>()
        val scannedFiles = ConcurrentHashMap<Path, Set<String>>()

        withContext(readDispatcher) {
            visit(normalized) {
                when (it.kind) {
                    Type.FILE -> launch { scannedFiles[it.path] = tokenizedFile(it.path) }
                    Type.DIRECTORY -> scannedDirs.add(it.path)
                }
            }
        }

        transaction.withLock {
            val filteredFiles = scannedFiles.filterKeys { !includedFiles.contains(it) }
            val filteredDirs = scannedDirs.filterTo(HashSet()) { !includedDirs.contains(it) }

            val filePaths = filteredFiles.keys
            includedFiles.addAll(filePaths)
            excludedFiles.removeAll(filePaths)
            includedDirs.addAll(filteredDirs)
            excludedDirs.removeAll(filteredDirs)

            invertedIndex.add(filteredFiles)
            fileWatcher.watchFile(normalized)
        }
    }

    enum class Type { FILE, DIRECTORY }
    data class VisitEvent(val kind: Type, val path: Path)

    private fun visit(
        normalized: Path,
        callback: (event: VisitEvent) -> Unit,
    ): Path? = Files.walkFileTree(normalized, object : FileVisitor<Path> {
        override fun preVisitDirectory(dir: Path?, attrs: BasicFileAttributes): FileVisitResult {
            callback(VisitEvent(Type.DIRECTORY, dir!!))
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path?, attrs: BasicFileAttributes): FileVisitResult {
            callback(VisitEvent(Type.FILE, file!!))
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(file: Path?, exc: IOException): FileVisitResult {
            throw exc
        }

        override fun postVisitDirectory(dir: Path?, exc: IOException?): FileVisitResult {
            if (exc != null) {
                throw exc
            }
            return FileVisitResult.CONTINUE
        }
    })

    private suspend fun includeFile(normalized: Path) {

        if (includedFiles.contains(normalized)) {
            return
        }

        val tokens = withContext(readDispatcher) {
            tokenizedFile(normalized)
        }

        if (includedFiles.contains(normalized)) {
            return
        }

        transaction.withLock {
            if (includedFiles.contains(normalized)) {
                return@withLock
            }

            includedFiles.add(normalized)
            excludedFiles.remove(normalized)
            val excludedDir = findExcludedDir(normalized)
            excludedDirs.remove(excludedDir)

            invertedIndex.add(normalized, tokens)
            fileWatcher.watchFile(normalized)
        }

    }

    private fun CoroutineScope.tokenizedFile(normalized: Path): MutableSet<String> =
        fileProvider.open(normalized).use { file ->
            val tokens = mutableSetOf<String>()

            lexer.tokenize(file).forEach {
                ensureActive()
                tokens.add(it)
            }

            return tokens
        }

    override suspend fun exclude(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        if (normalized.isDirectory()) {
            excludeDirectory(normalized)
        } else if (normalized.isRegularFile()) {
            excludeFile(normalized)
        } else {
            throw IllegalArgumentException("Not a regular file: $normalized")
        }
    }

    private suspend fun excludeDirectory(normalized: Path) {
        if (excludedDirs.contains(normalized)) {
            return
        }

        val scannedDirs = HashSet<Path>()
        val scannedFiles = HashSet<Path>()
        withContext(readDispatcher) {
            visit(normalized) {
                when (it.kind) {
                    Type.FILE -> scannedFiles.add(it.path)
                    Type.DIRECTORY -> scannedDirs.add(it.path)
                }
            }
        }

        transaction.withLock {
            val filteredFiles = scannedFiles.filterTo(HashSet()) { !excludedFiles.contains(it) }
            val filteredDirs = scannedDirs.filterTo(HashSet()) { !excludedDirs.contains(it) }

            excludedFiles.addAll(filteredFiles)
            includedFiles.removeAll(filteredFiles)
            excludedDirs.addAll(filteredDirs)
            includedDirs.removeAll(filteredDirs)
            invertedIndex.remove(filteredFiles)

            fileWatcher.unwatchFile()
        }

    }

    private suspend fun excludeFile(normalized: Path) {
        if (excludedFiles.contains(normalized)) {
            return
        }

        transaction.withLock {
            if (excludedFiles.contains(normalized)) {
                return@withLock
            }

            excludedFiles.add(normalized)
            includedFiles.remove(normalized)
            invertedIndex.remove(normalized)

            fileWatcher.unwatchFile(normalized)
        }
    }

    override fun search(string: String) = invertedIndex.search(string)

    override fun indexedFiles() = includedFiles.toHashSet()

    override fun close() {
        scope.cancel()
    }
}