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
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `float2nr()` at the edges of the integer range, on both targets.
 *
 * Vim's documentation (`:h float2nr`) says out-of-range values are truncated to `0x7fffffff` or
 * `-0x7fffffff` - note the asymmetry, the negative bound is not `Int.MIN_VALUE` - and NaN results
 * in `-0x80000000`. The implementation this replaces was `Double.toInt()`, which saturates to
 * `Int.MIN_VALUE` for large negatives and answers 0 for NaN.
 *
 * The positive-side tests are the guards: they pass through `toInt()` unchanged and rely on its
 * saturation, which both the JVM's `d2i` and Kotlin/JS's `doubleToInt` provide - asserted here
 * rather than assumed, because the JS runtime is the one nobody reads.
 */
class HeadlessFloat2NrFunctionTest {

  private fun evaluate(expression: String): String {
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    val parsed = injector.vimscriptParser.parseExpression(expression)
      ?: throw AssertionError("failed to parse: $expression")
    val editor = TestVimEditor("", listOf(TestVimCaret(0)))
    return parsed.evaluate(editor, HeadlessExecutionContext, CommandLineVimLContext).toOutputString()
  }

  // ---- the regressions -------------------------------------------------------------------------

  /** A large negative clamps to -2147483647, not to Int.MIN_VALUE. */
  @Test
  fun `test a large negative clamps to minus Int MAX_VALUE`() {
    assertEquals("-2147483647", evaluate("float2nr(-1.0e150)"))
    assertEquals("-2147483647", evaluate("float2nr(-1.0/0.0)"))
    assertEquals("-2147483647", evaluate("float2nr(-2147483648.0)"))
  }

  /** NaN is -0x80000000, which is the one case Vim answers with Int.MIN_VALUE. */
  @Test
  fun `test NaN is Int MIN_VALUE`() {
    assertEquals("-2147483648", evaluate("float2nr(0.0/0.0)"))
  }

  // ---- the guards ------------------------------------------------------------------------------

  /** The positive side saturates through toInt(), on both runtimes. */
  @Test
  fun `test a large positive clamps to Int MAX_VALUE`() {
    assertEquals("2147483647", evaluate("float2nr(1.0e100)"))
    assertEquals("2147483647", evaluate("float2nr(1.0/0.0)"))
    assertEquals("2147483647", evaluate("float2nr(2147483647.0)"))
  }

  /** Truncation is toward zero, not floor - the negative fractional case tells them apart. */
  @Test
  fun `test fractional values truncate toward zero`() {
    assertEquals("3", evaluate("float2nr(3.95)"))
    assertEquals("-23", evaluate("float2nr(-23.45)"))
    assertEquals("0", evaluate("float2nr(1.0e-100)"))
    assertEquals("0", evaluate("float2nr(-0.5)"))
  }

  /** The negative bound itself is in range and stays itself. */
  @Test
  fun `test the negative bound stays itself`() {
    assertEquals("-2147483647", evaluate("float2nr(-2147483647.0)"))
  }

  /** An integer argument passes through untouched. */
  @Test
  fun `test an integer argument passes through`() {
    assertEquals("42", evaluate("float2nr(42)"))
    assertEquals("-42", evaluate("float2nr(-42)"))
  }
}
