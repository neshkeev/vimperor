/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `]p`, `[p`, `]P` and `[P` put a linewise yank at the caret line's indent.
 *
 * `indent = false` only stops an IDE paste from reindenting, so the lines used to come back with
 * the indent they were yanked at. The first non-empty line is shifted to the caret line and the
 * others keep their distance from it. A plain `p` still puts the yanked indent.
 */
class PutIndentTest {

  private class Session(text: String) {
    val fake = FakeEditor(text)
    val host = VimHost().also { it.start() }

    init {
      KeyHandler.getInstance().fullReset(host.editorFor(fake))
    }

    fun type(text: String) = text.forEach { host.type(fake, it.toString()) }

    val content: String get() = fake.document.content
    val caretLine: Int get() = fake.selection.active.line
    val caretColumn: Int get() = fake.selection.active.character
  }

  @Test
  fun `test close bracket p puts the line below at the current indent`() {
    val session = Session("if x:\n    a = 1\nb = 2")
    session.type("jjyyk]p")

    assertEquals("if x:\n    a = 1\n    b = 2\nb = 2", session.content)
    assertEquals(2, session.caretLine)
    assertEquals(4, session.caretColumn)
  }

  @Test
  fun `test close bracket capital P puts the line above at the current indent`() {
    val session = Session("if x:\n    a = 1\nb = 2")
    session.type("jjyyk]P")

    assertEquals("if x:\n    b = 2\n    a = 1\nb = 2", session.content)
    assertEquals(1, session.caretLine)
    assertEquals(4, session.caretColumn)
  }

  @Test
  fun `test open bracket p puts the line above at the current indent`() {
    val session = Session("    a = 1\nb = 2")
    session.type("yyj[p")

    assertEquals("    a = 1\na = 1\nb = 2", session.content)
    assertEquals(1, session.caretLine)
    assertEquals(0, session.caretColumn)
  }

  @Test
  fun `test a count adjusts every copy`() {
    val session = Session("if x:\n    a = 1\nb = 2")
    session.type("jjyyk2]p")

    assertEquals("if x:\n    a = 1\n    b = 2\n    b = 2\nb = 2", session.content)
    assertEquals(2, session.caretLine)
    assertEquals(4, session.caretColumn)
  }

  @Test
  fun `test the other lines keep their indent relative to the first`() {
    val session = Session("if y:\n  c = 3\n\nend:\n    a = 1\ndone")
    session.type("2yy4j]p")

    assertEquals("if y:\n  c = 3\n\nend:\n    a = 1\n    if y:\n      c = 3\ndone", session.content)
    assertEquals(5, session.caretLine)
    assertEquals(4, session.caretColumn)
  }

  @Test
  fun `test an empty line stays empty and the indent does not pass column zero`() {
    val session = Session("    one\n\n  two\nthree\nfour")
    session.type("3yy3j]p")

    assertEquals("    one\n\n  two\nthree\none\n\ntwo\nfour", session.content)
    assertEquals(4, session.caretLine)
    assertEquals(0, session.caretColumn)
  }

  @Test
  fun `test characterwise text is put after the caret`() {
    val session = Session("foo\nbar")
    session.type("yiwj]p")

    assertEquals("foo\nbfooar", session.content)
    assertEquals(1, session.caretLine)
    assertEquals(3, session.caretColumn)
  }

  /** The same keys with `p` leave the yanked indent, which is what makes `]p` the different command. */
  @Test
  fun `test p keeps the indent the line was yanked with`() {
    val session = Session("if x:\n    a = 1\nb = 2")
    session.type("jjyykp")

    assertEquals("if x:\n    a = 1\nb = 2\nb = 2", session.content)
    assertEquals(2, session.caretLine)
    assertEquals(0, session.caretColumn)
  }

  /**
   * A tab on the caret line is `'tabstop'` columns, four in this file, so the put line is four
   * spaces. Counting the tab as one character would indent by one space.
   */
  @Test
  fun `test a tab on the current line is its width in columns`() {
    val session = Session("\tcode\nbar")
    session.type("jyyk]p")

    assertEquals("\tcode\n    bar\nbar", session.content)
    assertEquals(1, session.caretLine)
    assertEquals(4, session.caretColumn)
  }
}
