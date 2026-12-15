/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.host

import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.common.Direction
import com.maddyhome.idea.vim.host.HeadlessExecutionContext
import com.maddyhome.idea.vim.host.HeadlessInjector
import com.maddyhome.idea.vim.host.HeadlessMessages
import com.maddyhome.idea.vim.host.TestVimCaret
import com.maddyhome.idea.vim.host.TestVimEditor
import com.maddyhome.idea.vim.vimscript.model.CommandLineVimLContext
import com.maddyhome.idea.vim.vimscript.model.ExecutionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What `:s` stores, and what a later pattern's `~` matches.
 *
 * The atom itself is [com.maddyhome.idea.vim.regexp.LastSubstitutePatternTest]. These tests are the
 * other half: the replacement is stored after its own `~` has been expanded, an empty replacement
 * clears it, a `\=` expression leaves it, and `/`, `:s` and `:g` all read the same string.
 */
class HeadlessLastSubstituteTest {

  private class Session(text: String) {
    val caret = TestVimCaret(0, isPrimary = true)
    val editor = TestVimEditor(text, listOf(caret)).also { caret.editorRef = it }
    val messages: HeadlessMessages get() = injector.messages as HeadlessMessages

    fun run(line: String): ExecutionResult =
      injector.vimscriptExecutor.execute(
        line,
        editor,
        HeadlessExecutionContext,
        skipHistory = true,
        indicateErrors = true,
        CommandLineVimLContext,
      )

    fun search(pattern: String, from: Int = 0, dir: Direction = Direction.FORWARDS): Int? =
      injector.searchGroup.processSearchCommand(editor, pattern, from, 1, dir)?.first
  }

  private fun session(text: String): Session {
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    return Session(text)
  }

  @Test
  fun `test a search for tilde with no previous substitute is E33 and the next search still runs`() {
    val s = session("alpha beta ~ gamma")

    assertNull(s.search("~"))
    assertTrue(s.messages.lastError?.contains("E33") == true, "said: ${s.messages.lastError}")
    assertEquals("alpha beta ~ gamma", s.editor.text)

    // `n` repeats the pattern that just failed. It reports E33 again, rather than throwing.
    assertNull(s.search(""))
    assertTrue(s.messages.lastError?.contains("E33") == true, "said: ${s.messages.lastError}")

    assertEquals(13, s.search("gamma"))
  }

  @Test
  fun `test a search for tilde finds the last replacement forwards and backwards`() {
    val s = session("foo one bar two ~ three bar")
    s.run("s/foo/bar/")

    val first = s.search("~")
    assertEquals(8, first)
    assertEquals(24, s.search("~", from = first!!))
    assertEquals(8, s.search("~", from = 24, dir = Direction.BACKWARDS))
  }

  @Test
  fun `test an empty replacement clears the last substitute string`() {
    val s = session("foo bar")
    s.run("s/foo//")

    assertNull(injector.searchGroup.lastSubstituteString)
    assertEquals(" bar", s.editor.text)
    assertNull(s.search("~"))
    assertTrue(s.messages.lastError?.contains("E33") == true, "said: ${s.messages.lastError}")
  }

  @Test
  fun `test a tilde in the replacement is expanded before it is stored`() {
    val s = session("a x yxz y~z")
    s.run("s/a/x/")
    s.run("s/x/y~z/")

    assertEquals("yxz", injector.searchGroup.lastSubstituteString)
    assertEquals("yxz x yxz y~z", s.editor.text)
    // The caret sits on the first `yxz`, which the search steps past.
    assertEquals(6, s.search("~"))
  }

  @Test
  fun `test an expression replacement leaves the previous substitute string`() {
    val s = session("foo bar baz")
    s.run("s/foo/bar/")
    s.run("s/baz/\\=1+1/")

    assertEquals("bar", injector.searchGroup.lastSubstituteString)
    assertEquals("bar bar 2", s.editor.text)
    assertEquals(4, s.search("~"))
  }

  @Test
  fun `test substitute and global read the same last substitute string`() {
    val s = session("foo\nkeep\nbar")
    s.run("1s/foo/bar/")
    s.run("1s/~/baz/")
    assertEquals("baz\nkeep\nbar", s.editor.text)

    // The second substitute stored `baz`, so `:g/~/` deletes that line and leaves the earlier `bar`.
    s.run("g/~/d")
    assertEquals("keep\nbar", s.editor.text)
  }

  @Test
  fun `test sort on a pattern reads the last substitute string`() {
    val s = session("qq\nxx zz\nyy\nzz aa")
    s.run("1s/qq/zz/")
    s.run("sort r/~/")

    assertEquals("yy\nzz\nxx zz\nzz aa", s.editor.text)
  }
}
