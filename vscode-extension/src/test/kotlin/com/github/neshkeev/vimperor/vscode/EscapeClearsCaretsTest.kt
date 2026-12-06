/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.state.mode.Mode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Escape in Normal mode, with carets the mouse added.
 *
 * Reported from a trace: a click left carets at column 1 of `abcd` and column 0 of `efgh`, three
 * presses of `<Esc>` left both, and `<Right>` moved both. A later click was the only way back to
 * one caret. IdeaVim reaches the same end through IntelliJ's `EditorEscape`; this host owns the
 * key, so `executeEsc` is where that answer goes.
 */
class EscapeClearsCaretsTest {

  private class Session(text: String) {
    val fake = FakeEditor(text)
    val host = VimHost().also { it.start() }

    init {
      KeyHandler.getInstance().fullReset(host.editorFor(fake))
    }

    fun type(text: String) = text.forEach { host.type(fake, it.toString()) }
    fun key(notation: String) = host.key(fake, notation)
    val editor: VsCodeEditor get() = host.editorFor(fake)
    val carets: List<Int> get() = editor.carets().map { it.offset }

    /** What the trace recorded: collapsed carets, attributed to the mouse, adopted in Normal. */
    fun mouseCarets(vararg at: Pair<Int, Int>) {
      fake.selections = at.map { (line, column) ->
        val position = Position(line, column)
        Selection(position, position)
      }.toTypedArray()
      host.selectionChanged(fake, TextEditorSelectionChangeKind.Mouse)
    }
  }

  @Test
  fun `test Escape keeps the primary caret the mouse left`() {
    val session = Session("abcd\nefgh\n")
    session.mouseCarets(0 to 1, 1 to 0)
    assertEquals(listOf(1, 5), session.carets)
    assertTrue(session.editor.mode is Mode.NORMAL)

    session.key("<Esc>")

    assertEquals(listOf(1), session.carets, "the caret that was already primary")
    assertEquals(1, session.fake.selections.size, "the window drops the caret too")
    assertTrue(!injector.messages.isError(), "dropping the caret is the host's answer, so it does not beep")

    session.key("l")
    assertEquals(listOf(2), session.carets, "the next motion moves the one caret")
  }

  @Test
  fun `test Escape with one caret still beeps`() {
    val session = Session("abcd\nefgh\n")
    session.key("l")

    session.key("<Esc>")

    assertEquals(listOf(1), session.carets)
    assertTrue(injector.messages.isError(), "one caret is Vim's Escape")
  }

  @Test
  fun `test Escape from Insert keeps every caret until the next press`() {
    val session = Session("abcd\nefgh\n")
    session.mouseCarets(0 to 1, 1 to 0)

    session.key("i")
    session.key("<Esc>")

    assertEquals(2, session.carets.size, "leaving Insert is one press, and both carets were typing")
    session.key("<Esc>")
    assertEquals(1, session.carets.size)
  }

  @Test
  fun `test Escape cancels an operator and the next press drops the extra caret`() {
    val session = Session("abcd\nefgh\n")
    session.mouseCarets(0 to 1, 1 to 0)

    session.type("d")
    session.key("<Esc>")

    assertTrue(session.editor.mode is Mode.NORMAL)
    assertEquals(listOf(1, 5), session.carets, "the operator is what that press cancelled")

    session.key("<Esc>")
    assertEquals(listOf(1), session.carets)
  }
}
