package dawin.york.indexer

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.Reader
import java.nio.file.Files
import java.nio.file.Path


interface FileProvider {
    fun open(path: Path): Result<Reader>
}

object FileProviderImpl : FileProvider {

    override fun open(path: Path): Result<Reader> = runCatching {
        val bufferedInputStream = BufferedInputStream(Files.newInputStream(path))
        if (isBinary(bufferedInputStream)) throw IllegalArgumentException("Binary file: $path")
        InputStreamReader(bufferedInputStream, Charsets.UTF_8)
    }

    private fun isBinary( inStream: BufferedInputStream): Boolean {
        val buffer = ByteArray(8192)
        inStream.mark(8192)
        val bytesRead = inStream.read(buffer)
        inStream.reset()
        return buffer.asList().subList(0, bytesRead).any { it == 0.toByte() }
    }
}
