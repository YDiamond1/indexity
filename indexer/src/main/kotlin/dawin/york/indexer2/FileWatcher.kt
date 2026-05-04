package dawin.york.indexer2

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.StandardWatchEventKinds.OVERFLOW
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.util.concurrent.ConcurrentHashMap

internal class FileWatcher(
    private val scope: CoroutineScope,
    private val onCreated: (Path) -> Unit,
    private val onModified: (Path) -> Unit,
    private val onDeleted: (Path) -> Unit,
    private val isDebug: Boolean = false
) {
    private val watchService = FileSystems.getDefault().newWatchService()
    private val stateMutex = Mutex()

    // Accessed from both mutex context and polling loop
    private val keyToDir = ConcurrentHashMap<WatchKey, Path>()
    private val dirToKey = ConcurrentHashMap<Path, WatchKey>()

    // Read by polling loop without a lock, modified under stateMutex — concurrent sets required
    private val trackedFiles = ConcurrentHashMap.newKeySet<Path>()
    private val watchedDirs  = ConcurrentHashMap.newKeySet<Path>()

    // Only accessed under stateMutex — plain map is safe
    private val dirFileCount = HashMap<Path, Int>()

    suspend fun watchDirectory(dir: Path) = stateMutex.withLock {
        watchedDirs.add(dir)
        registerDir(dir)
    }

    suspend fun unwatchDirectory(dir: Path) = stateMutex.withLock {
        watchedDirs.remove(dir)
        if ((dirFileCount[dir] ?: 0) == 0) cancelDir(dir)
    }

    suspend fun watchFile(file: Path) = stateMutex.withLock {
        trackedFiles.add(file)
        val dir = file.parent
        dirFileCount[dir] = (dirFileCount[dir] ?: 0) + 1
        registerDir(dir)
    }

    suspend fun unwatchFile(file: Path) = stateMutex.withLock {
        if(trackedFiles.remove(file)) return@withLock
        val dir = file.parent
        val count = (dirFileCount[dir] ?: 1) - 1
        if (count <= 0) {
            dirFileCount.remove(dir)
            if (dir !in watchedDirs) cancelDir(dir)
        } else {
            dirFileCount[dir] = count
        }
    }

    fun start(): Job = scope.launch(Dispatchers.IO) {
        try {
            while (isActive) {
                val key = watchService.take()
                val dir = keyToDir[key] ?: run { key.reset(); continue }
                val pollEvents = key.pollEvents()
                for (event in pollEvents) {
                    if(isDebug) println("${event.kind()} ${event.context()} ${event.count()}")
                    handleEvent(dir, event)
                }
                if (!key.reset()) keyToDir.remove(key)
            }
        } catch (_: ClosedWatchServiceException) {
            println("Watch service closed!")
        } catch (_: InterruptedException) {
            println("Watch service closed!")
        }
    }

    fun close() {
        watchService.close()
    }

    private fun handleEvent(dir: Path, event: WatchEvent<*>) {
        if (event.kind() == OVERFLOW) {
            // exceptional case
            trackedFiles.filter { it.parent == dir }.forEach { onModified(it) }
            if (dir in watchedDirs) onCreated(dir)
            return
        }

        @Suppress("UNCHECKED_CAST")
        val fullPath = dir.resolve((event as WatchEvent<Path>).context())

        when (event.kind()) {
            ENTRY_CREATE -> if (dir in watchedDirs) onCreated(fullPath)
            ENTRY_MODIFY -> if (dir in watchedDirs || fullPath in trackedFiles) onModified(fullPath)
            ENTRY_DELETE -> if (dir in watchedDirs || fullPath in trackedFiles) onDeleted(fullPath)
        }
    }

    private fun registerDir(dir: Path) {
        dirToKey[dir] ?: dir.also {
            val key = it.register(watchService, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE)
            keyToDir[key] = it
            dirToKey[it] = key
        }
    }

    private fun cancelDir(dir: Path) {
        val key = dirToKey.remove(dir) ?: return
        key.cancel()
        keyToDir.remove(key)
    }
}