package com.giovannimartins.rreader.ui.library

import com.giovannimartins.rreader.data.db.BookStatus
import com.giovannimartins.rreader.data.library.LibraryBook
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LibrarySearchTest {
    private val memorias = book("Memorias Posthumas de Braz Cubas", "Machado de Assis")
    private val esau = book("Esaú e Jacó", "Machado de Assis")
    private val iracema = book("Iracema", "José de Alencar")
    private val all = listOf(memorias, esau, iracema)

    @Test
    fun `a blank search shows every book`() {
        assertThat(LibrarySearch.filter(all, "  ")).isEqualTo(all)
    }

    @Test
    fun `finds by title or author, whatever the accents and case`() {
        assertThat(LibrarySearch.filter(all, "MEMÓRIAS")).containsExactly(memorias)
        assertThat(LibrarySearch.filter(all, "esau")).containsExactly(esau)
        assertThat(LibrarySearch.filter(all, "alencar")).containsExactly(iracema)
        assertThat(LibrarySearch.filter(all, "machado")).containsExactly(memorias, esau).inOrder()
    }

    @Test
    fun `every word typed must appear, in any order`() {
        assertThat(LibrarySearch.filter(all, "cubas  machado")).containsExactly(memorias)
        assertThat(LibrarySearch.filter(all, "cubas alencar")).isEmpty()
    }

    private fun book(
        title: String,
        author: String,
    ) = LibraryBook(
        id = title,
        title = title,
        authors = listOf(author),
        status = BookStatus.READY,
        failure = null,
        coverFile = null,
        charsRead = 0,
        totalChars = 100,
    )
}
