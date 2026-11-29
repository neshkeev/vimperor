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
import com.maddyhome.idea.vim.host.HeadlessMessages
import com.maddyhome.idea.vim.host.TestVimCaret
import com.maddyhome.idea.vim.host.TestVimEditor
import com.maddyhome.idea.vim.key.KeySource
import com.maddyhome.idea.vim.vimscript.model.CommandLineVimLContext
import com.maddyhome.idea.vim.vimscript.model.ExecutionResult
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `.` after `gi` inserts at the caret, the way `.` after `i` does (`:help gi`).
 *
 * The caret is on the `i` of `ipsum` at the start, which is where IdeaVim's own cases start.
 * A mapping is set through the script executor: this host has no command-line prompt to type
 * `:nmap` into, and the mapping is what the keys do, not how it was declared.
 */
class HeadlessGiRepeatTest {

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

    fun map(line: String) {
      val result = injector.vimscriptExecutor.execute(
        line,
        editor,
        HeadlessExecutionContext,
        skipHistory = true,
        indicateErrors = true,
        CommandLineVimLContext,
      )
      val error = (injector.messages as HeadlessMessages).lastError
      assertEquals(ExecutionResult.Success, result, error ?: line)
    }
  }

  private fun session(text: String, caretOffset: Int): Session {
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    engineCommandProvider.getCommands().forEach { injector.keyGroup.registerCommandAction(it) }
    // `.` is a host command. The engine test registers the same repeat the host calls.
    injector.keyGroup.registerCommandAction(
      LazyVimCommand(
        setOf(injector.parser.parseKeys(".")),
        setOf(MappingMode.NORMAL),
        "RepeatChangeAction",
        { Dot() },
      ),
    )
    // The redo buffer is an object, so it outlives the injector.
    VimRedoBuffer.resetAll()
    return Session(text, caretOffset)
  }

  private fun twoLines(): Session = session(TWO_LINES, TWO_LINES.indexOf("ipsum"))

  @Test
  fun `test dot after gi inserts at the caret`() {
    val s = twoLines()

    s.press("giX<Esc>j0.")

    assertEquals("Lorem Xipsum dolor\nXsit amet consectetur", s.editor.text)
    assertEquals(s.editor.text.indexOf("\n") + 1, s.caret.offset, "the X typed on the second line")
  }

  @Test
  fun `test dot after a mapping that runs gi inserts at the caret`() {
    val s = twoLines()
    s.map("nmap <Bslash>d gi")

    s.press("iX<Esc>j0\\dY<Esc>j0.")

    assertEquals("Lorem XYipsum dolor\nYsit amet consectetur", s.editor.text)
    assertEquals(s.editor.text.indexOf("\n") + 1, s.caret.offset, "the Y typed on the second line")
  }

  @Test
  fun `test a count typed before the mapping is kept`() {
    val s = twoLines()
    s.map("nmap <Bslash>d gi")

    s.press("iX<Esc>j02\\dY<Esc>j0.")

    assertEquals("Lorem XYYipsum dolor\nYYsit amet consectetur", s.editor.text)
    assertEquals(s.editor.text.indexOf("\n") + 2, s.caret.offset, "the second Y of the repeated insert")
  }

  @Test
  fun `test a count that belongs to the mapping is kept`() {
    val s = twoLines()
    s.map("nmap xy 2gi")

    s.press("iX<Esc>j0xyZ<Esc>j0.")

    assertEquals("Lorem XZZipsum dolor\nZZsit amet consectetur", s.editor.text)
    assertEquals(s.editor.text.indexOf("\n") + 2, s.caret.offset, "the second Z of the repeated insert")
  }

  @Test
  fun `test a key typed to give up a mapping that starts with gi is the first inserted character`() {
    val s = twoLines()
    s.map("nmap gix dd")

    s.press("iQ<Esc>j0giyZ<Esc>j0.")

    assertEquals("Lorem QyZipsum dolor\nyZsit amet consectetur", s.editor.text)
    assertEquals(s.editor.text.indexOf("\n") + 2, s.caret.offset, "the Z of the repeated insert")
  }

  @Test
  fun `test dot repeats a macro that inserted with gi by running the macro again`() {
    val s = session(THREE_LINES, THREE_LINES.indexOf("ipsum"))

    s.press("iX<Esc>j0qagiY<Esc>qj0@aj0.")

    assertEquals(
      "Lorem XYYYipsum dolor\nsit amet consectetur\nadipiscing elit",
      s.editor.text,
    )
    assertEquals(9, s.caret.offset, "the last Y, back on the first line")
  }

  private companion object {
    private const val TWO_LINES = "Lorem ipsum dolor\nsit amet consectetur"
    private const val THREE_LINES = "Lorem ipsum dolor\nsit amet consectetur\nadipiscing elit"
  }
}

