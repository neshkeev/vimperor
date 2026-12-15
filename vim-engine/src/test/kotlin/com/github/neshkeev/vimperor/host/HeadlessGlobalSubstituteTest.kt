/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.host

import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.host.HeadlessExecutionContext
import com.maddyhome.idea.vim.host.HeadlessInjector
import com.maddyhome.idea.vim.host.TestVimCaret
import com.maddyhome.idea.vim.host.TestVimEditor
import com.maddyhome.idea.vim.vimscript.model.CommandLineVimLContext
import com.maddyhome.idea.vim.vimscript.model.ExecutionResult
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `g` takes every match from the line as it is, then replaces them.
 *
 * Searching again after a replacement makes an anchor match the text the replacement just moved.
 * `:s/^.//g` on `abcd` deletes `a`, the next character is now in column 0, and `^` matches it too,
 * until the line is gone.
 */
class HeadlessGlobalSubstituteTest {

  private class Session(text: String) {
    val caret = TestVimCaret(0, isPrimary = true)
    val editor = TestVimEditor(text, listOf(caret)).also { caret.editorRef = it }

    fun run(line: String): ExecutionResult =
      injector.vimscriptExecutor.execute(
        line,
        editor,
        HeadlessExecutionContext,
        skipHistory = true,
        indicateErrors = true,
        CommandLineVimLContext,
      )
  }

  private fun session(text: String): Session {
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    return Session(text)
  }

  @Test
  fun `test g on a start of line match removes one character`() {
    val s = session("abcd\n")
    s.run("s/^.//g")
    assertEquals("bcd\n", s.editor.text)
    assertEquals(0, s.caret.offset)
  }

  @Test
  fun `test gdefault makes a start of line substitute remove one character`() {
    val s = session("abcd\n")
    s.run("set gdefault")
    s.run("s/^./")
    assertEquals("bcd\n", s.editor.text)
  }

  @Test
  fun `test g on a start of line match applies to each line of a range`() {
    val s = session("abc\ndef\nghi\n")
    s.run("%s/^.//g")
    assertEquals("bc\nef\nhi\n", s.editor.text)
    assertEquals(s.editor.text.indexOf('h'), s.caret.offset)
  }

  @Test
  fun `test g on leading spaces removes one run per line`() {
    val s = session("    a  b\n    c  d\n")
    s.run("%s/^  //g")
    assertEquals("  a  b\n  c  d\n", s.editor.text)
  }

  @Test
  fun `test g still replaces a later alternative on the same line`() {
    val s = session("abcd\n")
    s.run("s/^.\\|c//g")
    assertEquals("bd\n", s.editor.text)
  }

  @Test
  fun `test g on a start of line match replaced with a newline leaves the rest`() {
    val s = session("abcd\n")
    s.run("s/^./\\r/g")
    assertEquals("\nbcd\n", s.editor.text)
  }

  @Test
  fun `test g on a word start removes the first character of each word`() {
    val s = session("abc def\n")
    s.run("s/\\<.//g")
    assertEquals("bc ef\n", s.editor.text)
  }

  @Test
  fun `test g still replaces every match that the replacement does not recreate`() {
    val s = session("a-a-a\n")
    s.run("s/a/X/g")
    assertEquals("X-X-X\n", s.editor.text)
  }

  @Test
  fun `test g on a match that crosses a line continues after that match`() {
    val s = session("a\na\nb\n")
    s.run("%s/^a\\n/X/g")
    assertEquals("Xa\nb\n", s.editor.text)
  }
}
