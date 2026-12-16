/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.host

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.action.engineCommandProvider
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.host.HeadlessExecutionContext
import com.maddyhome.idea.vim.host.HeadlessInjector
import com.maddyhome.idea.vim.host.HeadlessMessages
import com.maddyhome.idea.vim.host.HeadlessOutputPanelService
import com.maddyhome.idea.vim.host.TestVimCaret
import com.maddyhome.idea.vim.host.TestVimEditor
import com.maddyhome.idea.vim.key.KeySource
import com.maddyhome.idea.vim.vimscript.model.CommandLineVimLContext
import com.maddyhome.idea.vim.vimscript.model.ExecutionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * `"\<BS>"`, `"\<Left>"` and `"\<F1>"` stay the key they name.
 *
 * A key with no character was stored as one. Backspace is 8, which is `<C-H>`. Left is 37, which is `%`.
 * A key with a modifier was left as the text `\<C-Left>`. `<CR>`, `<Esc>`, `<Tab>` and Ctrl+letter are characters,
 * and a mapleader of Enter has to match the Enter key rather than `<C-M>`.
 */
class HeadlessSpecialKeyStringTest {

  private class Session(text: String) {
    val caret = TestVimCaret(0, isPrimary = true)
    val editor = TestVimEditor(text, listOf(caret)).also { caret.editorRef = it }
    val output: List<String>
      get() = (injector.outputPanel as HeadlessOutputPanelService).lines.map { it.trimEnd('\n') }

    fun run(line: String): ExecutionResult {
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
      return result
    }

    fun press(keys: String) {
      val handler = KeyHandler.getInstance()
      handler.reset(editor)
      val state = handler.keyHandlerState
      for (stroke in injector.parser.parseKeys(keys)) {
        handler.handleKey(editor, stroke, KeySource.TYPED, HeadlessExecutionContext, state)
      }
    }
  }

  private fun session(text: String): Session {
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    engineCommandProvider.getCommands().forEach { injector.keyGroup.registerCommandAction(it) }
    return Session(text)
  }

  @Test
  fun `test a key with no character survives a double quoted string`() {
    injector = HeadlessInjector()
    val parser = injector.parser
    val keys = listOf(
      "<BS>", "<Del>", "<Insert>", "<Left>", "<Home>", "<PageDown>", "<F1>", "<S-F1>", "<S-Tab>",
      "<C-Left>", "<C-Space>", "<M-x>", "<k0>", "<Plug>",
    )
    for (key in keys) {
      val stored = parser.parseVimScriptString("a\\$key")
      assertEquals(parser.parseKeys("a$key"), parser.stringToKeys(stored), key)
      assertEquals(parser.parseKeys("a$key"), parser.parseKeys(stored), key)
    }
  }

  @Test
  fun `test BS and C-H stay different characters`() {
    injector = HeadlessInjector()
    assertNotEquals(
      injector.parser.parseVimScriptString("\\<BS>"),
      injector.parser.parseVimScriptString("\\<C-H>"),
    )
  }

  /** These already have a character, and a string keeps that character. */
  @Test
  fun `test CR Esc Tab and a ctrl letter stay characters`() {
    injector = HeadlessInjector()
    val parser = injector.parser
    assertEquals("\r", parser.parseVimScriptString("\\<CR>"))
    assertEquals(27.toChar().toString(), parser.parseVimScriptString("\\<Esc>"))
    assertEquals("\t", parser.parseVimScriptString("\\<Tab>"))
    assertEquals(1.toChar().toString(), parser.parseVimScriptString("\\<C-A>"))
    assertFalse(parser.parseVimScriptString("\\<CR>").contains('\uFDD0'))
    assertTrue(parser.parseVimScriptString("\\<Left>").contains('\uFDD0'))
  }

  @Test
  fun `test a mapleader of Enter matches Enter`() {
    val s = session("\n")
    s.run("""let mapleader = "\<CR>"""")
    s.run("nmap <Leader>z izzz<Esc>")
    s.press("<CR>z")
    assertEquals("zzz\n", s.editor.text)
  }

  @Test
  fun `test a mapleader of Backspace matches Backspace`() {
    val s = session("\n")
    s.run("""let mapleader = "\<BS>"""")
    s.run("nmap <Leader>z izzz<Esc>")
    s.press("<BS>z")
    assertEquals("zzz\n", s.editor.text)
  }

  @Test
  fun `test a mapleader of Ctrl-H matches Ctrl-H`() {
    val s = session("\n")
    s.run("""let mapleader = "\<C-H>"""")
    s.run("nmap <Leader>z izzz<Esc>")
    s.press("<C-H>z")
    assertEquals("zzz\n", s.editor.text)
  }

  @Test
  fun `test a single quoted mapleader is the key it names`() {
    val s = session("\n")
    s.run("""let mapleader = '\<C-SPACE>'""")
    s.run("nmap <Leader>z izzz<Esc>")
    s.press("<C-Space>z")
    assertEquals("zzz\n", s.editor.text)
  }

  @Test
  fun `test execute normal moves with Right and End and Backspace`() {
    val s = session("a(b)c")
    s.run("""execute "normal \<Right>x\<End>\<BS>"""")
    assertEquals("ab)c", s.editor.text)
    assertEquals(s.editor.text.indexOf(')'), s.caret.offset)
  }

  @Test
  fun `test a macro stored with Right deletes the next character`() {
    val s = session("abc")
    s.run("""let @a = "\<Right>x"""")
    s.press("@a")
    assertEquals("ac", s.editor.text)
    assertEquals(1, s.caret.offset)
  }

  @Test
  fun `test a macro copied from another register keeps Right`() {
    val s = session("abc")
    s.run("""let @a = "\<Right>x"""")
    s.run("let @b = @a")
    s.press("@b")
    assertEquals("ac", s.editor.text)
    assertEquals(1, s.caret.offset)
  }

  @Test
  fun `test a register compares equal to the string it was set from`() {
    val s = session("abc")
    s.run("""let @a = "a\<CR>\<Left>\<BS>"""")
    s.run("""echo @a == "a\<CR>\<Left>\<BS>"""")
    assertEquals(listOf("1"), s.output)
  }
}
