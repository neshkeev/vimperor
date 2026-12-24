/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.host

import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.host.HeadlessInjector
import com.maddyhome.idea.vim.host.TestVimCaret
import com.maddyhome.idea.vim.host.TestVimEditor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deleting the line of an uppercase or numbered mark.
 *
 * Vim keeps a file mark and lets the line number name whatever line slides into the gap. A
 * lowercase mark on that line is removed. The host is what notices a deletion and tells the mark
 * service, the same way `:lockmarks` is tested, so each case here names the range a line delete
 * covers and asks the service directly.
 */
class HeadlessGlobalMarkDeleteTest {

  private class Session(text: String) {
    val caret = TestVimCaret(0, isPrimary = true)
    val editor = TestVimEditor(text, listOf(caret)).also { caret.editorRef = it }

    fun markAt(char: Char, line: Int) {
      caret.moveToOffset(editor.getLineStartOffset(line))
      assertTrue(injector.markService.setMark(editor, char), "could not set '$char'")
    }
  }

  private fun session(text: String = "a\nb\nc"): Session {
    injector = HeadlessInjector()
    return Session(text)
  }

  /** `dd` on `b` in `a / b / c`. The mark stays on line 1, which is now `c`. */
  @Test
  fun `test deleting the line of a global mark keeps the mark`() {
    val s = session()
    s.markAt('A', 1)

    injector.markService.updateMarksFromDelete(s.editor, 2, 2)

    val mark = injector.markService.getGlobalMark('A')
    assertNotNull(mark)
    assertEquals(1, mark.line)
  }

  /** `dd` on the last line includes the newline above it, and the mark moves onto the line that remains. */
  @Test
  fun `test deleting the last line keeps the global mark`() {
    val s = session()
    s.markAt('A', 2)

    injector.markService.updateMarksFromDelete(s.editor, 3, 2)

    val mark = injector.markService.getGlobalMark('A')
    assertNotNull(mark)
    assertEquals(1, mark.line)
  }

  /** A numbered mark is a file mark too. */
  @Test
  fun `test deleting the line of a numbered mark keeps the mark`() {
    val s = session()
    s.markAt('3', 1)

    injector.markService.updateMarksFromDelete(s.editor, 2, 2)

    val mark = injector.markService.getGlobalMark('3')
    assertNotNull(mark)
    assertEquals(1, mark.line)
  }

  /**
   * A deletion that starts above the mark and takes its line with it.
   *
   * The mark moves to the first deleted line, which is where the text below the deletion lands.
   */
  @Test
  fun `test a global mark inside a larger deletion moves to the start of it`() {
    val s = session("a\nb\nc\nd")
    s.markAt('A', 1)

    injector.markService.updateMarksFromDelete(s.editor, 0, 4)

    val mark = injector.markService.getGlobalMark('A')
    assertNotNull(mark)
    assertEquals(0, mark.line)
  }

  /** A file mark below the deleted line still moves up. */
  @Test
  fun `test a global mark below the deleted line moves up`() {
    val s = session()
    s.markAt('A', 2)

    injector.markService.updateMarksFromDelete(s.editor, 0, 2)

    val mark = injector.markService.getGlobalMark('A')
    assertNotNull(mark)
    assertEquals(1, mark.line)
  }

  /** The line delete that keeps `A` still removes `a`. */
  @Test
  fun `test deleting the line of a lowercase mark removes it`() {
    val s = session()
    s.markAt('a', 1)

    injector.markService.updateMarksFromDelete(s.editor, 2, 2)

    assertNull(injector.markService.getMark(s.caret, 'a'))
  }
}
