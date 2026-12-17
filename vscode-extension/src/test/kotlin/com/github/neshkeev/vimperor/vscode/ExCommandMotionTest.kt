/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.action.change.VimRedoBuffer
import com.maddyhome.idea.vim.action.engineCommandProvider
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.key.KeySource
import com.maddyhome.idea.vim.state.mode.Mode
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An operator whose motion is an Ex command: `d:normal! 6l<CR>`, and the operator-pending mapping
 * `onoremap in( :<C-U>normal! f(vi(<CR>`.
 *
 * The command used to run inside the operator and then return no motion, so the operator did
 * nothing. It runs first. A Visual area it leaves is what the operator acts on, and otherwise the
 * text the caret moved over. `.` repeats the operator, not the keys the command typed.
 */
class ExCommandMotionTest {

  private class Session(text: String, caretOffset: Int = 0) {
    val fake = FakeEditor(text)
    val editor: VsCodeEditor

    init {
      UndoStops.reset()
      VimRedoBuffer.resetAll()
      val vimInjector = VsCodeInjector()
      injector = vimInjector
      vimInjector.register(VsCodeEditor(fake))
      engineCommandProvider.getCommands().forEach { injector.keyGroup.registerCommandAction(it) }
      VsCodeCommandProvider.getCommands().forEach { injector.keyGroup.registerCommandAction(it) }
      injector.functionService.registerHandlers()

      editor = injector.editorGroup.getEditors().first() as VsCodeEditor
      editor.primaryCaret().moveToOffsetNative(caretOffset)
      KeyHandler.getInstance().fullReset(editor)
    }

    fun type(keys: String) {
      val handler = KeyHandler.getInstance()
      val state = handler.keyHandlerState
      for (stroke in injector.parser.parseKeys(keys)) {
        handler.handleKey(editor, stroke, KeySource.TYPED, VsCodeExecutionContext, state)
      }
      editor.flush()
    }

    fun command(line: String) {
      injector.vimscriptExecutor.execute(line, editor, VsCodeExecutionContext, skipHistory = true)
    }

    fun register(name: Char): String? =
      injector.registerGroup.getRegister(editor, VsCodeExecutionContext, name)?.text

    val text: String get() = fake.document.content
    val caret: Int get() = editor.primaryCaret().offset
  }

  @Test
  fun `test change with an operator-pending mapping that selects with normal`() {
    val session = Session("test_func(\"123\")")
    session.command("onoremap in\" :<C-U>normal! f\"vi\"<CR>")

    session.type("cin\"")

    assertEquals("test_func(\"\")", session.text)
    assertEquals(Mode.INSERT, session.editor.mode)
    assertEquals("test_func(\"".length, session.caret)
  }

  @Test
  fun `test yank with an operator-pending mapping that selects with normal`() {
    val session = Session("test_func(\"123\")")
    session.command("onoremap in( :<C-U>normal! f(vi(<CR>")

    session.type("yin(")

    assertEquals("test_func(\"123\")", session.text)
    assertEquals(Mode.NORMAL(), session.editor.mode)
    assertEquals("test_func(".length, session.caret)
    assertEquals("\"123\"", session.register('0'))
  }

  @Test
  fun `test delete with an operator-pending mapping that selects lines`() {
    val session = Session("one\ntwo\nthree\nfour")
    session.command("onoremap il :<C-U>normal! jVj<CR>")

    session.type("dil")

    assertEquals("one\nfour", session.text)
    assertEquals(Mode.NORMAL(), session.editor.mode)
    assertEquals("one\n".length, session.caret)
  }

  @Test
  fun `test a search motion stays a search`() {
    val session = Session("alpha bravo charlie")

    session.type("d/bravo<CR>")

    assertEquals("bravo charlie", session.text)
    assertEquals(0, session.caret)
  }

  @Test
  fun `test delete with an ex command motion`() {
    val session = Session("alpha bravo charlie")

    session.type("d:normal! 6l<CR>")

    assertEquals("bravo charlie", session.text)
    assertEquals(Mode.NORMAL(), session.editor.mode)
    assertEquals(0, session.caret)
  }

  @Test
  fun `test yank into a named register`() {
    val session = Session("test_func(\"123\")")
    session.command("onoremap in\" :<C-U>normal! f\"vi\"<CR>")

    session.type("\"ayin\"")

    assertEquals("123", session.register('a'))
  }

  @Test
  fun `test dot repeats a change whose motion is an operator-pending mapping`() {
    val session = Session("first(\"123\")\nsecond(\"456\")")
    session.command("onoremap in\" :<C-U>normal! f\"vi\"<CR>")

    session.type("cin\"new<Esc>j0.")

    assertEquals("first(\"new\")\nsecond(\"new\")", session.text)
    assertEquals("first(\"new\")\nsecond(\"ne".length, session.caret)
  }

  @Test
  fun `test dot repeats a delete whose motion is an ex command`() {
    val session = Session("alpha bravo charlie")

    session.type("d:normal! 6l<CR>.")

    assertEquals("charlie", session.text)
    assertEquals(0, session.caret)
  }

  @Test
  fun `test delete lines with normal as the motion`() {
    val session = Session("1\n2\n3\n4\n5\n6\n7")

    session.type("d:normal5j<CR>")

    assertEquals("6\n7", session.text)
    assertEquals(0, session.caret)
  }

  @Test
  fun `test delete with an operator-pending mapping that selects a paragraph`() {
    val session = Session("one\n\ntwo\nthree\n\nfour", caretOffset = "one\n\n".length)
    session.command("omap ap2 :normal Vip<CR>")

    session.type("dap2")

    assertEquals("one\n\n\nfour", session.text)
    assertEquals("one\n\n".length, session.caret)
  }
}
