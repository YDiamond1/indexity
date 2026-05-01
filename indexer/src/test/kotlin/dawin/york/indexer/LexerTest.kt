package dawin.york.indexer

import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LexerTest {

    private fun tokenize(lexer: Lexer, input: String): List<String> =
        lexer.tokenize(StringReader(input)).toList()

    @Test
    fun `WhitespaceLexer splits on spaces`() {
        assertEquals(listOf("hello", "world"), tokenize(WhitespaceLexer, "hello world"))
    }

    @Test
    fun `WhitespaceLexer splits on tabs and newlines`() {
        assertEquals(listOf("a", "b", "c"), tokenize(WhitespaceLexer, "a\tb\nc"))
    }

    @Test
    fun `WhitespaceLexer lowercases tokens`() {
        assertEquals(listOf("hello", "world"), tokenize(WhitespaceLexer, "Hello WORLD"))
    }

    @Test
    fun `WhitespaceLexer handles leading and trailing whitespace`() {
        assertEquals(listOf("hello"), tokenize(WhitespaceLexer, "  hello  "))
    }

    @Test
    fun `WhitespaceLexer handles multiple consecutive spaces`() {
        assertEquals(listOf("a", "b"), tokenize(WhitespaceLexer, "a   b"))
    }

    @Test
    fun `WhitespaceLexer returns empty on blank input`() {
        assertTrue(tokenize(WhitespaceLexer, "").isEmpty())
        assertTrue(tokenize(WhitespaceLexer, "   ").isEmpty())
    }

    @Test
    fun `WhitespaceLexer handles Unicode characters`() {
        val tokens = tokenize(WhitespaceLexer, "héllo wörld 中文 😀")
        assertEquals(listOf("héllo", "wörld", "中文", "😀"), tokens)
    }

    @Test
    fun `WhitespaceLexer handles input with no newlines`() {
        val input = "word ".repeat(100_000).trim()
        val tokens = tokenize(WhitespaceLexer, input)
        assertEquals(100_000, tokens.size)
        assertTrue(tokens.all { it == "word" })
    }

    @Test
    fun `RegexLexer uses custom delimiter`() {
        val csvLexer = RegexLexer(Regex(",\\s*"))
        assertEquals(listOf("a", "b", "c"), tokenize(csvLexer, "a, b, c"))
    }

    @Test
    fun `RegexLexer handles pipe delimiter`() {
        val pipeLexer = RegexLexer(Regex("\\|"))
        assertEquals(listOf("one", "two", "three"), tokenize(pipeLexer, "one|two|three"))
    }
}
