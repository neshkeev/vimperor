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
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Backspace in Replace mode after a recorded character has moved.
 *
 * IdeaVim's `InsertBackspaceActionTest` covers the same keys. The second caret's `x` is pushed
 * along by the register the first caret inserts, and backspace has to restore what that `x`
 * replaced at the new offset.
 */
class ReplaceMaskTest {

  private class Session(text: String) {
    val fake = FakeEditor(text)
    val host = VimHost().also { it.start() }

    init {
      KeyHandler.getInstance().fullReset(host.editorFor(fake))
    }

    fun type(text: String) = text.forEach { host.type(fake, it.toString()) }
    fun key(notation: String) = host.key(fake, notation)

    fun caretsAt(vararg offsets: Int) {
      val editor = host.editorFor(fake)
      editor.primaryCaret().moveToOffset(offsets.first())
      offsets.drop(1).forEach { editor.addCaret(it) }
    }

    fun script(line: String) =
      injector.vimscriptExecutor.execute(line, host.editorFor(fake), VsCodeExecutionContext, skipHistory = true)

    val content: String get() = fake.document.content
    val carets: List<Int> get() = host.editorFor(fake).carets().map { it.offset }
    val markers: Int get() = host.editorFor(fake).buffer.markerCount
  }

  @Test
  fun `test backspace restores a replaced character after another caret inserts in front of it`() {
    val session = Session("abcd\nefgh")
    session.caretsAt(1, 5)
    session.script("let @a = 'zz'")

    val before = session.markers

    session.key("R")
    session.type("x")
    session.key("<C-R>")
    session.type("a")

    assertEquals("axzzcd\nxzzfgh", session.content, "the register is inserted, and it moves the second x")

    repeat(3) { session.key("<BS>") }

    assertEquals("abzzcd\nezzfgh", session.content, "the x each caret typed is put back, including the one that moved")
    assertEquals(listOf(1, 7), session.carets)

    session.key("<Esc>")
    // One per caret: where the replace session began. The markers that followed the typed
    // characters go with the mask, including the one backspace already took off the stack.
    assertEquals(before + 2, session.markers, "leaving replace mode drops the mask's markers")
  }
}
