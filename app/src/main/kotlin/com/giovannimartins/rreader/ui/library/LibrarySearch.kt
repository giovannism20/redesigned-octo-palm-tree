package com.giovannimartins.rreader.ui.library

import com.giovannimartins.rreader.data.library.LibraryBook
import java.text.Normalizer
import java.util.Locale

/**
 * Finds books in the library by title or author. Accents, case and extra spaces do not matter, so "memorias" finds
 * "Memórias Posthumas" and "assis" finds Machado de Assis; every word typed must appear.
 */
internal object LibrarySearch {
    private val MARKS = Regex("\\p{M}+")
    private val SPACES = Regex("\\s+")

    /** The books of [books] that match [query], in the same order; all of them for a blank query. */
    fun filter(
        books: List<LibraryBook>,
        query: String,
    ): List<LibraryBook> {
        val words = simple(query).split(' ').filter(String::isNotEmpty)
        if (words.isEmpty()) return books
        return books.filter { book ->
            val text = simple(book.title + " " + book.authors.joinToString(" "))
            words.all(text::contains)
        }
    }

    private fun simple(text: String): String =
        Normalizer
            .normalize(text, Normalizer.Form.NFD)
            .replace(MARKS, "")
            .lowercase(Locale.ROOT)
            .replace(SPACES, " ")
            .trim()
}
