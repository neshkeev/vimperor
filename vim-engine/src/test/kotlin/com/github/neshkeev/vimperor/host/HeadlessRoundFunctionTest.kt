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
 * `round()`, on both targets.
 *
 * Vim uses C's `round()`, which rounds halfway cases away from zero. The implementation this
 * replaces was `floor(x + 0.5)`, and the addition itself can round: `0.49999999999999994 + 0.5`
 * is `1.0` in floating point, so a value below one half came out as `1.0`. Odd integers above
 * 2^52 have the same problem from the other side - they are exactly representable, `x + 0.5` is
 * not, and it rounds up to `x + 1`. Comparing the exact fractional part against 0.5 avoids both.
 *
 * The halfway tests are the guards: `kotlin.math.round` is bankers' rounding and would answer
 * `4.0` for `round(4.5)`, so a fix that reached for it would pass the regressions and fail these.
 */
class HeadlessRoundFunctionTest {

  private fun evaluate(expression: String): String {
    injector = HeadlessInjector()
    injector.functionService.registerHandlers()
    val parsed = injector.vimscriptParser.parseExpression(expression)
      ?: throw AssertionError("failed to parse: $expression")
    val editor = TestVimEditor("", listOf(TestVimCaret(0)))
    return parsed.evaluate(editor, HeadlessExecutionContext, CommandLineVimLContext).toOutputString()
  }

  // ---- the two regressions ---------------------------------------------------------------------

  /** The largest double below one half rounds to zero, on both sides of it. */
  @Test
  fun `test the largest double below one half`() {
    assertEquals("0.0", evaluate("round(0.49999999999999994)"))
    assertEquals("-0.0", evaluate("round(-0.49999999999999994)"))
  }

  /**
   * An odd integer above 2^52 is its own round. Asserted as a comparison because the value is
   * large enough that `echo` would print it in scientific notation.
   */
  @Test
  fun `test a large odd integer stays itself`() {
    assertEquals("1", evaluate("round(4503599627370497.0) == 4503599627370497.0"))
    assertEquals("1", evaluate("round(-4503599627370497.0) == -4503599627370497.0"))
  }

  // ---- the guards ------------------------------------------------------------------------------

  /** Halfway cases go away from zero, which is what tells C's round from bankers' rounding. */
  @Test
  fun `test halfway cases round away from zero`() {
    assertEquals("1.0", evaluate("round(0.5)"))
    assertEquals("-1.0", evaluate("round(-0.5)"))
    assertEquals("5.0", evaluate("round(4.5)"))
    assertEquals("-5.0", evaluate("round(-4.5)"))
    assertEquals("3.0", evaluate("round(2.5)"))
    assertEquals("-3.0", evaluate("round(-2.5)"))
  }

  @Test
  fun `test ordinary values round to the nearest integer`() {
    assertEquals("1.0", evaluate("round(1.2)"))
    assertEquals("2.0", evaluate("round(1.7)"))
    assertEquals("-1.0", evaluate("round(-1.2)"))
    assertEquals("-2.0", evaluate("round(-1.7)"))
    assertEquals("0.0", evaluate("round(0.0)"))
  }

  /** An exact integer is its own round, including one the old implementation moved. */
  @Test
  fun `test an exact integer stays itself`() {
    assertEquals("42.0", evaluate("round(42.0)"))
    assertEquals("-42.0", evaluate("round(-42.0)"))
  }
}
