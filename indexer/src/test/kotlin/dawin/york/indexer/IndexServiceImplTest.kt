package dawin.york.indexer

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds

class IndexServiceImplTest {

    @TempDir
    lateinit var tempDir: Path

    private suspend fun waitFor(timeoutMs: Long = 5000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            delay(100.milliseconds)
        }
        assertTrue(false, "Condition not met within ${timeoutMs}ms")
    }

    @Test
    fun `addFile indexes file and search finds it`() = runBlocking {
        val file = tempDir.resolve("hello.txt").also { it.writeText("hello world") }
        IndexServiceImpl().use { service ->
            assertTrue(service.addFile(file).isSuccess)
            assertTrue(file in service.search("hello"))
            assertTrue(file in service.search("world"))
        }
    }

    @Test
    fun `addFile returns failure for non-existent file`(): Unit = runBlocking {
        IndexServiceImpl().use { service ->
            val result = service.addFile(tempDir.resolve("missing.txt"))
            assertTrue(result.isFailure)
            assertNotNull(result.exceptionOrNull())
        }
    }

    @Test
    fun `addDirectory returns failure for non-existent directory`(): Unit = runBlocking {
        IndexServiceImpl().use { service ->
            val result = service.addDirectory(tempDir.resolve("missing"))
            assertTrue(result.isFailure)
            assertNotNull(result.exceptionOrNull())
        }
    }

    @Test
    fun `addFile returns failure for binary file`() = runBlocking {
        val binary = tempDir.resolve("data.bin").also {
            it.toFile().writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x7F, 0x00, 0xFF.toByte()))
        }
        IndexServiceImpl().use { service ->
            val result = service.addFile(binary)
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message?.contains("Binary") ?: false)
        }
    }

    @Test
    fun `addDirectory flat indexes direct files only`() = runBlocking {
        val file = tempDir.resolve("a.txt").also { it.writeText("flat") }
        val sub = tempDir.resolve("sub").also { it.createDirectory() }
        val nested = sub.resolve("b.txt").also { it.writeText("nested") }

        IndexServiceImpl().use { service ->
            service.addDirectory(tempDir, recursive = false)
            waitFor { file in service.search("flat") }
            assertFalse(nested in service.search("nested"))
        }
    }

    @Test
    fun `addDirectory recursive indexes nested files`() = runBlocking {
        val sub = tempDir.resolve("sub").also { it.createDirectory() }
        val nested = sub.resolve("b.txt").also { it.writeText("deep") }

        IndexServiceImpl().use { service ->
            service.addDirectory(tempDir, recursive = true)
            waitFor { nested in service.search("deep") }
        }
    }

    @Test
    fun `removeFile removes it from the index`() = runBlocking {
        val file = tempDir.resolve("remove.txt").also { it.writeText("gone") }
        IndexServiceImpl().use { service ->
            service.addFile(file)
            waitFor { file in service.search("gone") }
            service.removeFile(file)
            assertFalse(file in service.search("gone"))
        }
    }

    @Test
    fun `removeDirectory removes all its files from the index`() = runBlocking {
        val file = tempDir.resolve("a.txt").also { it.writeText("bye") }
        IndexServiceImpl().use { service ->
            service.addDirectory(tempDir)
            waitFor { file in service.search("bye") }
            service.removeDirectory(tempDir)
            assertFalse(file in service.search("bye"))
        }
    }

    @Test
    fun `watcher re-indexes modified file`() = runBlocking {
        val file = tempDir.resolve("watch.txt").also { it.writeText("original") }
        IndexServiceImpl().use { service ->
            service.addFile(file)
            waitFor { file in service.search("original") }

            file.writeText("updated")
            waitFor { file in service.search("updated") }
            assertFalse(file in service.search("original"))
        }
    }

    @Test
    fun `watcher removes deleted file from index`() = runBlocking {
        val file = tempDir.resolve("delete.txt").also { it.writeText("temporary") }
        IndexServiceImpl().use { service ->
            service.addFile(file)
            waitFor { file in service.search("temporary") }

            file.toFile().delete()
            waitFor { file !in service.search("temporary") }
        }
    }

    @Test
    fun `watcher indexes new file created in watched directory`() = runBlocking {
        IndexServiceImpl().use { service ->
            service.addDirectory(tempDir)

            val newFile = tempDir.resolve("new.txt").also { it.writeText("arrived") }
            waitFor { newFile in service.search("arrived") }
        }
    }
}
