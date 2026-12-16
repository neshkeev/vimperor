/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.host

import com.maddyhome.idea.vim.api.globalOptions
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.common.Direction
import com.maddyhome.idea.vim.host.HeadlessExecutionContext
import com.maddyhome.idea.vim.host.HeadlessInjector
import com.maddyhome.idea.vim.host.TestVimCaret
import com.maddyhome.idea.vim.host.TestVimEditor
import com.maddyhome.idea.vim.register.RegisterConstants
import com.maddyhome.idea.vim.vimscript.model.CommandLineVimLContext
import com.maddyhome.idea.vim.vimscript.model.ExecutionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An autocommand's `:s` writes the search state while it runs, and that state is put back.
 *
 * The pattern `n` repeats, the `/` register and the previous substitute pattern belong to the
 * search the user made. `:nohlsearch` stays cleared. `:set hlsearch` inside the autocommand is
 * kept, and the highlight bit moves with that option.
 */
class HeadlessAutoCmdSearchTest {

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

    fun search(pattern: String, from: Int = 0, dir: Direction = Direction.FORWARDS): Int? =
      injector.searchGroup.processSearchCommand(editor, pattern, from, 1, dir)?.first

    fun searchRegister(): String? =
      injector.registerGroup.getRegister(editor, HeadlessExecutionContext, RegisterConstants.LAST_SEARCH_REGISTER)?.text
  }

  private fun session(text: String): Session {
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    return Session(text)
  }

  @Test
  fun `test a substitute in an autocommand leaves the search the user made`() {
    val s = session("aaa aaa\nbbb bbb\nccc ccc")
    assertEquals(ExecutionResult.Success, s.run("%s/ccc/CCC/e"))
    // A forward search from column 0 takes the next `aaa`. The pattern is what the rest of the test keeps.
    assertNotNull(s.search("aaa"))

    assertEquals(ExecutionResult.Success, s.run("autocmd BufWritePre * %s/bbb/xxx/e"))
    assertEquals(ExecutionResult.Success, s.run("doautocmd BufWritePre"))

    assertEquals("aaa aaa\nxxx bbb\nCCC ccc", s.editor.text)
    assertEquals("aaa", injector.searchGroup.lastSearchPattern)
    assertEquals("ccc", injector.searchGroup.lastSubstitutePattern)
    assertEquals("aaa", s.searchRegister())
    assertEquals(Direction.FORWARDS, injector.searchGroup.getLastSearchDirection())

    s.caret.moveToInlayAwareOffset(s.editor.text.length - 1)
    assertEquals(s.editor.text.indexOf("aaa"), injector.searchGroup.searchNext(s.editor, s.caret, 1))
  }

  @Test
  fun `test a substitute in an autocommand leaves nohlsearch cleared`() {
    val s = session("aaa aaa\nbbb bbb\nccc ccc")
    assertNotNull(s.search("aaa"))
    assertEquals(ExecutionResult.Success, s.run("nohlsearch"))
    assertFalse(injector.searchGroup.isSomeTextHighlighted())

    assertEquals(ExecutionResult.Success, s.run("autocmd BufWritePre * %s/bbb/xxx/e"))
    assertEquals(ExecutionResult.Success, s.run("doautocmd BufWritePre"))

    assertEquals("aaa aaa\nxxx bbb\nccc ccc", s.editor.text)
    assertFalse(injector.searchGroup.isSomeTextHighlighted())
    assertEquals("aaa", s.searchRegister())
    s.caret.moveToInlayAwareOffset(s.editor.text.length - 1)
    assertEquals(s.editor.text.indexOf("aaa"), injector.searchGroup.searchNext(s.editor, s.caret, 1))
  }

  @Test
  fun `test set hlsearch inside an autocommand keeps the highlights and the pattern`() {
    val s = session("aaa aaa\nbbb bbb\nccc ccc")
    assertNotNull(s.search("aaa"))
    assertEquals(ExecutionResult.Success, s.run("nohlsearch"))
    assertFalse(injector.globalOptions().hlsearch)

    assertEquals(ExecutionResult.Success, s.run("autocmd BufWritePre * set hlsearch"))
    assertEquals(ExecutionResult.Success, s.run("autocmd BufWritePre * %s/bbb/xxx/e"))
    assertEquals(ExecutionResult.Success, s.run("doautocmd BufWritePre"))

    assertEquals("aaa aaa\nxxx bbb\nccc ccc", s.editor.text)
    assertTrue(injector.globalOptions().hlsearch)
    assertTrue(injector.searchGroup.isSomeTextHighlighted())
    assertEquals("aaa", injector.searchGroup.lastSearchPattern)
    assertEquals("aaa", s.searchRegister())
  }
}
