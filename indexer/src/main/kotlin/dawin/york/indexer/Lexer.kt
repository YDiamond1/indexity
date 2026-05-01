package dawin.york.indexer

import java.io.Reader
import java.util.Scanner

fun interface Lexer {
    fun tokenize(reader: Reader): Sequence<String>
}

class RegexLexer(private val delimiterPattern: Regex) : Lexer {
    override fun tokenize(reader: Reader): Sequence<String> = sequence {
        val scanner = Scanner(reader).useDelimiter(delimiterPattern.toPattern())
        while (scanner.hasNext()) {
            val token = scanner.next()
            if (token.isNotEmpty()) yield(token)
        }
    }
}

val WhitespaceLexer: Lexer = Lexer { reader ->
    RegexLexer(Regex("\\s+")).tokenize(reader).map { it.lowercase() }
}
