/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.host

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.action.change.LazyVimCommand
import com.maddyhome.idea.vim.action.change.VimRedoBuffer
import com.maddyhome.idea.vim.action.change.repeatLastChange
import com.maddyhome.idea.vim.action.engineCommandProvider
import com.maddyhome.idea.vim.api.ExecutionContext
import com.maddyhome.idea.vim.api.VimEditor
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.command.Command
import com.maddyhome.idea.vim.command.MappingMode
import com.maddyhome.idea.vim.command.OperatorArguments
import com.maddyhome.idea.vim.handler.VimActionHandler
import com.maddyhome.idea.vim.host.HeadlessExecutionContext
import com.maddyhome.idea.vim.host.HeadlessInjector
import com.maddyhome.idea.vim.host.TestVimCaret
import com.maddyhome.idea.vim.host.TestVimEditor
import com.maddyhome.idea.vim.key.KeySource
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `{count}r{char}` replaces that many characters and leaves the caret on the last one (`:h r`).
 *
 * A count of one is already there, so the move changes nothing. A newline is the other command:
 * only one line break is inserted, and the new line keeps the indent of the line it came from.
 * The caret for that case is unchanged by the counted-character move.
 */
class HeadlessReplaceCharacterTest {

  private class Session(text: String, caretOffset: Int) {
    val caret = TestVimCaret(caretOffset, isPrimary = true)
    val editor = TestVimEditor(text, listOf(caret)).also { caret.editorRef = it }

    fun press(keys: String) {
      val handler = KeyHandler.getInstance()
      handler.reset(editor)
      val state = handler.keyHandlerState
      for (stroke in injector.parser.parseKeys(keys)) {
        handler.handleKey(editor, stroke, KeySource.TYPED, HeadlessExecutionContext, state)
      }
    }
  }

  private fun session(text: String, caretOffset: Int = 0): Session {
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    engineCommandProvider.getCommands().forEach { injector.keyGroup.registerCommandAction(it) }
    // `.` is a host command. The engine test registers the same repeat the host calls, so `l.` can
    // be checked here. Without it the key aborts the command and the redo buffer is thrown away.
    injector.keyGroup.registerCommandAction(
      LazyVimCommand(
        setOf(injector.parser.parseKeys(".")),
        setOf(MappingMode.NORMAL),
        "RepeatChangeAction",
        { Dot() },
      ),
    )
    // `.` replays whatever the previous test changed. The buffer is an object, so it outlives the injector.
    VimRedoBuffer.resetAll()
    return Session(text, caretOffset)
  }

  @Test
  fun `test a counted replace leaves the caret on the last character`() {
    val s = session("Lorem ipsum dolor")

    s.press("3rX")

    assertEquals("XXXem ipsum dolor", s.editor.text)
    assertEquals(2, s.caret.offset, "the third X, which is the last character 3rX replaced")
  }

  @Test
  fun `test l and dot continue after the replaced characters`() {
    val s = session("Lorem ipsum dolor")

    s.press("3rXl.")

    assertEquals("XXXXXXipsum dolor", s.editor.text)
    assertEquals(5, s.caret.offset, "the last X of the repeated replace")
  }

  @Test
  fun `test a count of one leaves the caret where it was`() {
    val s = session("foobar", caretOffset = 2)

    s.press("rX")

    assertEquals("foXbar", s.editor.text)
    assertEquals(2, s.caret.offset)
  }

  @Test
  fun `test a count past the end of the line changes nothing`() {
    val s = session("foobar", caretOffset = 2)

    s.press("6rX")

    assertEquals("foobar", s.editor.text)
    assertEquals(2, s.caret.offset)
  }

  @Test
  fun `test a newline replace still indents the new line`() {
    // The caret sits on the 'o' of "obar". Three characters become one newline, and the indent of
    // "  foobar" is copied onto the line that starts with what was left.
    val s = session("  foobar\nbaz", caretOffset = 4)

    s.press("3r<CR>")

    assertEquals("  fo\n  r\nbaz", s.editor.text)
    assertEquals(6, s.caret.offset, "the end of the copied indent, which is where a newline replace already landed")
  }

  @Test
  fun `test each caret of a counted replace sits on its last character`() {
    val first = TestVimCaret(0, isPrimary = true)
    val second = TestVimCaret(3)
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    engineCommandProvider.getCommands().forEach { injector.keyGroup.registerCommandAction(it) }
    VimRedoBuffer.resetAll()
    val editor = TestVimEditor("ab cd", listOf(first, second)).also {
      first.editorRef = it
      second.editorRef = it
    }
    val handler = KeyHandler.getInstance()
    handler.reset(editor)
    val state = handler.keyHandlerState
    for (stroke in injector.parser.parseKeys("2rz")) {
      handler.handleKey(editor, stroke, KeySource.TYPED, HeadlessExecutionContext, state)
    }

    assertEquals("zz zz", editor.text)
    assertEquals(1, first.offset)
    assertEquals(4, second.offset)
  }
}

/** The host's `.`. One line, the same call `RepeatChangeAction` makes. */
private class Dot : VimActionHandler.SingleExecution() {
  override val type: Command.Type = Command.Type.OTHER_WRITABLE

  override fun execute(
    editor: VimEditor,
    context: ExecutionContext,
    cmd: Command,
    operatorArguments: OperatorArguments,
  ): Boolean = repeatLastChange(editor, context, cmd, operatorArguments)
}
