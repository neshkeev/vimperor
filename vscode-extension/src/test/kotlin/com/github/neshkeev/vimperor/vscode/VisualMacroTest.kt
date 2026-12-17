/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.action.engineCommandProvider
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.key.KeySource
import com.maddyhome.idea.vim.state.mode.Mode
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `@` in Visual mode.
 *
 * The key was registered for Normal only, so a selection beeped. A characterwise or blockwise
 * selection runs the macro once. A linewise selection runs it on each line, which is
 * `:'<,'>normal! @x`, and `@:` runs the last command on the lines the selection covers.
 */
class VisualMacroTest {

  private class Session(text: String, caretOffset: Int = 0) {
    val fake = FakeEditor(text)
    val editor: VsCodeEditor

    init {
      UndoStops.reset()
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

    fun caretsAt(vararg offsets: Int) {
      editor.primaryCaret().moveToOffset(offsets.first())
      offsets.drop(1).forEach { editor.addCaret(it) }
    }

    val text: String get() = fake.document.content
    val caret: Int get() = editor.primaryCaret().offset
    val colon: String? get() = injector.registerGroup.getRegister(editor, VsCodeExecutionContext, ':')?.text
  }

  @Test
  fun `test a macro uppercases a characterwise selection`() {
    val session = Session("lorem ipsum dolor")
    session.type(":let @a = 'U'<CR>")

    session.type("ve@a")

    assertEquals("LOREM ipsum dolor", session.text)
    assertEquals(Mode.NORMAL(), session.editor.mode)
    assertEquals(0, session.caret)
  }

  @Test
  fun `test a macro recorded in Visual mode applies to the next selection`() {
    val session = Session("lorem ipsum dolor")

    session.type("veqaUqwve@a")

    assertEquals("LOREM IPSUM dolor", session.text)
    assertEquals(6, session.caret)
  }

  @Test
  fun `test @@ repeats the macro on the next selection`() {
    val session = Session("lorem ipsum dolor")
    session.type(":let @a = 'U'<CR>")

    session.type("ve@awve@@")

    assertEquals("LOREM IPSUM dolor", session.text)
    assertEquals(6, session.caret)
  }

  @Test
  fun `test a blockwise selection runs the macro once`() {
    // Per line, `x` at column 0 would delete `a` and `d`. Once, on the block, it deletes `b` and `e`.
    val session = Session("abc\ndef\nghi", caretOffset = 1)

    session.type(":let @a = 'x'<CR>")
    session.type("<C-V>j@a")

    assertEquals("ac\ndf\nghi", session.text)
  }

  @Test
  fun `test a linewise selection runs the macro on each line`() {
    val session = Session(
      """
        123(hello)321
        456(world)654
        789(again)987
        456(NOT THIS)654
      """.trimIndent(),
      caretOffset = "123(hello)321\n".length,
    )
    session.type(":let @a = '0x'<CR>")

    session.type("Vj@a")

    assertEquals(
      """
        123(hello)321
        56(world)654
        89(again)987
        456(NOT THIS)654
      """.trimIndent(),
      session.text,
    )
    assertEquals(Mode.NORMAL(), session.editor.mode)
    assertEquals("123(hello)321\n56(world)654\n".length, session.caret)
  }

  @Test
  fun `test a linewise macro can replace each line`() {
    val session = Session(
      """
        123(hello)321
        456(world)654
        456(NOT THIS)654
      """.trimIndent(),
    )
    session.type(":let @x = 'yi(VP'<CR>")

    session.type("Vj@x")

    assertEquals(
      """
        hello
        world
        456(NOT THIS)654
      """.trimIndent(),
      session.text,
    )
  }

  @Test
  fun `test @@ runs on each line of a linewise selection`() {
    val session = Session("one\ntwo\nthree\nfour")
    session.type(":let @a = '0x'<CR>")

    session.type("@ajVj@@")

    assertEquals("ne\nwo\nhree\nfour", session.text)
    assertEquals("ne\nwo\n".length, session.caret)
  }

  /**
   * `:'<,'>normal! @a` is one command, so `u` puts every line back.
   *
   * Driven through [VimHost] because `u` is VS Code's undo: the document changes out from under
   * the buffer, and the host re-reads it when the command lands. Flushing the buffer afterwards
   * would write the deletion back over the top.
   */
  @Test
  fun `test one undo restores every line of a linewise macro`() {
    val fake = FakeEditor("one\ntwo\nthree")
    val host = VimHost(runCommand = { command, _, onDone ->
      when (command) {
        VsCodeCommands.UNDO -> fake.undo()
        VsCodeCommands.REDO -> fake.redo()
      }
      onDone(true)
    }).also { it.start() }
    KeyHandler.getInstance().fullReset(host.editorFor(fake))
    UndoStops.reset()

    host.key(fake, ":let @a = '0x'<CR>")
    host.key(fake, "Vj@a")
    host.key(fake, "u")

    assertEquals("one\ntwo\nthree", fake.document.content)
    assertEquals(0, host.editorFor(fake).primaryCaret().offset)
  }

  @Test
  fun `test a linewise macro leaves the last command alone`() {
    val session = Session("one\ntwo\nthree")
    session.type(":let @a = '0x'<CR>")

    session.type("Vj@a")

    assertEquals("let @a = '0x'", session.colon)
  }

  @Test
  fun `test @: runs the last command on a linewise selection`() {
    val session = Session("one\ntwo\nthree\nfour")
    session.type(":s/^/-/<CR>")

    session.type("jVj@:")

    assertEquals("-one\n-two\n-three\nfour", session.text)
    assertEquals(Mode.NORMAL(), session.editor.mode)
    assertEquals("-one\n-two\n".length, session.caret)
  }

  @Test
  fun `test @: repeats a command that was typed over a selection`() {
    val session = Session("one\ntwo\nthree\nfour")

    session.type("Vj:s/^/-/<CR>")
    session.type("jvj@:")

    assertEquals("-one\n-two\n-three\n-four", session.text)
    assertEquals("-one\n-two\n-three\n".length, session.caret)
  }

  @Test
  fun `test @: on a selection does not replace the last command`() {
    val session = Session("one\ntwo\nthree\nfour\nfive")
    session.type(":s/^/-/<CR>")

    session.type("jvj@:")
    session.type("jj@:")

    assertEquals("-one\n-two\n-three\nfour\n-five", session.text)
    assertEquals("-one\n-two\n-three\nfour\n".length, session.caret)
    assertEquals("s/^/-/", session.colon)
  }

  @Test
  fun `test several linewise selections each run the macro once`() {
    val session = Session("one\ntwo\nthree\nfour\nfive\nsix")
    session.caretsAt(0, "one\ntwo\nthree\n".length)
    session.type(":let @a = 'U'<CR>")

    session.type("Vj@a")

    assertEquals("ONE\nTWO\nthree\nFOUR\nFIVE\nsix", session.text)
  }

  @Test
  fun `test @ in Normal mode still plays the register`() {
    val session = Session("abc")
    session.type(":let @a = 'x'<CR>")

    session.type("@a")

    assertEquals("bc", session.text)
    assertEquals(0, session.caret)
  }
}
