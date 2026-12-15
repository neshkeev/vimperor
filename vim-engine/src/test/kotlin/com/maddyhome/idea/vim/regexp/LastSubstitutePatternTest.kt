/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.regexp

import com.maddyhome.idea.vim.helper.enumSetOf
import com.maddyhome.idea.vim.regexp.VimRegexTestUtils.END
import com.maddyhome.idea.vim.regexp.VimRegexTestUtils.START
import com.maddyhome.idea.vim.regexp.VimRegexTestUtils.getMatchRanges
import com.maddyhome.idea.vim.regexp.VimRegexTestUtils.mockEditorFromText
import com.maddyhome.idea.vim.regexp.match.VimMatchResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

/**
 * `~` in a pattern is the last substitute string (`:help /~`).
 *
 * The grammar already lexes it. These tests are the atom: it matches that string literally, in
 * each magic mode, and it is E33 when there is nothing to match.
 */
class LastSubstitutePatternTest {

  @Test
  fun `test tilde without a previous substitute is E33`() {
    val ex = assertFailsWith<VimRegexException> { VimRegex("~") }
    assertEquals("E33: No previous substitute regular expression", ex.message)
  }

  @Test
  fun `test tilde with an empty last substitute string is E33`() {
    val ex = assertFailsWith<VimRegexException> { VimRegex("~", lastSubstituteString = "") }
    assertEquals("E33: No previous substitute regular expression", ex.message)
  }

  @Test
  fun `test an escaped tilde matches a tilde with no previous substitute`() {
    assertMatch("""\~""", null, "hello ${START}~${END} world")
  }

  @Test
  fun `test tilde matches the last substitute string literally`() {
    assertMatch("~", "a.b", "aXb ${START}a.b${END} ~")
  }

  @Test
  fun `test tilde keeps its meaning in each magic mode`() {
    val literal = "bar ${START}~${END} baz"
    for (pattern in listOf("""\~""", """\M~""", """\v\~""", """\V~""")) {
      assertMatch(pattern, "bar", literal)
    }
    val substitute = "foo ${START}bar${END} ~"
    for (pattern in listOf("~", """\M\~""", """\v~""", """\V\~""")) {
      assertMatch(pattern, "bar", substitute)
    }
  }

  @Test
  fun `test a quantifier repeats the whole last substitute string`() {
    assertMatch("""\v~{2,}""", "ab", "xabbb x${START}ababab${END}y")
  }

  @Test
  fun `test an uppercase substitute string does not turn on smartcase`() {
    val text = "${START}bar${END} BAR"
    val editor = mockEditorFromText(text)
    val options = enumSetOf(VimRegexOptions.IGNORE_CASE, VimRegexOptions.SMART_CASE, VimRegexOptions.CAN_MATCH_START_LOCATION)
    val match = VimRegex("~", lastSubstituteString = "BAR").findNext(editor, 0, options)
    when (match) {
      is VimMatchResult.Success -> assertEquals(getMatchRanges(text).first(), match.range)
      is VimMatchResult.Failure -> fail("smartcase looks at the pattern, and ~ has no uppercase of its own")
    }
  }

  @Test
  fun `test a collection still matches a literal tilde`() {
    assertMatch("[~]", "bar", "foo bar ${START}~${END} baz")
  }

  private fun assertMatch(pattern: String, lastSubstitute: String?, text: String) {
    val editor = mockEditorFromText(text)
    val match = VimRegex(pattern, lastSubstituteString = lastSubstitute).findNext(editor)
    when (match) {
      is VimMatchResult.Success -> assertEquals(getMatchRanges(text).first(), match.range, pattern)
      is VimMatchResult.Failure -> fail("pattern $pattern did not match")
    }
  }
}
