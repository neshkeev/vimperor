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
import com.maddyhome.idea.vim.host.TestVimCaret
import com.maddyhome.idea.vim.host.TestVimEditor
import com.maddyhome.idea.vim.key.KeySource
import com.maddyhome.idea.vim.vimscript.model.CommandLineVimLContext
import com.maddyhome.idea.vim.vimscript.model.ExecutionResult
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `*` and `#` search for the word under the caret.
 *
 * The word used to be copied into the pattern unchanged. With `*` or `.` in `'iskeyword'` that
 * word is also a pattern: `\<foo*\>` is "fo" and any number of "o", and `\<foo.\>` is "foo"
 * followed by any character. A `.` on its own is any one-character word, so `*` on the period at
 * the end of a sentence jumped to the first one.
 */
class HeadlessStarSearchTest {

  private class Session(text: String, caretOffset: Int) {
    val caret = TestVimCaret(caretOffset, isPrimary = true)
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
    return Session(text, caretOffset)
  }

  @Test
  fun `test star on a word containing an asterisk finds that word`() {
    val text = "foo\nfoo*\nfoo.\nfoo*\n"
    val s = session(text, text.indexOf('*'))
    s.run("set iskeyword+=*,.")

    s.press("*")

    assertEquals(text.lastIndexOf("foo*"), s.caret.offset)
    assertEquals("\\<foo\\*\\>", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test star on a word containing a dot does not match a different character`() {
    val text = "foo.\nfoo\nfoo*\nfoo.\n"
    val s = session(text, 0)
    s.run("set iskeyword+=*,.")

    s.press("*")

    assertEquals(text.lastIndexOf("foo."), s.caret.offset)
    assertEquals("\\<foo\\.\\>", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test hash searches backward for the same word`() {
    val text = "foo*\nfoo.\nfoo\nfoo*\n"
    val s = session(text, text.lastIndexOf('*'))
    s.run("set iskeyword+=*,.")

    s.press("#")

    assertEquals(0, s.caret.offset)
    assertEquals("\\<foo\\*\\>", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test a tilde in the word is not the last substitute string`() {
    val text = "a~b\nab\na~b\n"
    val s = session(text, 0)
    s.run("set iskeyword+=~")

    s.press("*")

    assertEquals(text.lastIndexOf("a~b"), s.caret.offset)
    assertEquals("\\<a\\~b\\>", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test a dollar in the word is not the end of the line`() {
    // `g*` uses the word as the whole pattern, so a `$` at the end of it is the end-of-line anchor.
    // Inside `\<a$b\>` the same character is already literal.
    val text = "ab\$\nab\nab\$\n"
    val s = session(text, 0)
    s.run("set iskeyword+=\$")

    s.press("g*")

    assertEquals(text.lastIndexOf("ab\$"), s.caret.offset)
    assertEquals("ab\\\$", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test a caret in the word is not an anchor`() {
    // 94 is `^`. A leading `^` in an `'iskeyword'` item removes the characters after it.
    // `g*` puts that `^` at the start of the pattern, where it would mean "start of the line".
    val text = "^xy\nxy\n^xy\n"
    val s = session(text, 0)
    s.run("set iskeyword+=94")

    s.press("g*")

    assertEquals(text.lastIndexOf("^xy"), s.caret.offset)
    assertEquals("\\^xy", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test a backslash and a bracket in the word are literal`() {
    val text = "a\\[b]\nab\na\\[b]\n"
    val s = session(text, 0)
    s.run("set iskeyword+=\\,[,]")

    s.press("*")

    assertEquals(text.lastIndexOf("a\\[b]"), s.caret.offset)
    assertEquals("\\<a\\\\\\[b]\\>", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test g-star escapes the word and still matches inside a longer one`() {
    val text = "foo*\nyyfoo\nfoo*\n"
    val s = session(text, 0)
    s.run("set iskeyword+=*")

    s.press("g*")

    assertEquals(text.lastIndexOf("foo*"), s.caret.offset)
    assertEquals("foo\\*", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test star on a period stays on it`() {
    // `\<.\>` is any one-character word. The period at the end of the sentence is not one.
    val text = "I found it\npass."
    val dot = text.length - 1
    val s = session(text, dot)

    s.press("*")

    assertEquals(dot, s.caret.offset)
    assertEquals("\\<\\.\\>", injector.searchGroup.lastSearchPattern)
  }

  @Test
  fun `test an ordinary word is still matched whole`() {
    val text = "abc\nabcd\nabc\n"
    val s = session(text, 0)

    s.press("*")

    assertEquals(text.lastIndexOf("abc"), s.caret.offset)
    assertEquals("\\<abc\\>", injector.searchGroup.lastSearchPattern)
  }
}
