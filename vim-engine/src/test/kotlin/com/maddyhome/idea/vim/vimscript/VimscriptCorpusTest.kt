/*
 * Copyright 2003-2026 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.vimscript

import com.maddyhome.idea.vim.parser.VimCharStream
import com.maddyhome.idea.vim.parser.generated.VimscriptLexer
import com.maddyhome.idea.vim.parser.generated.VimscriptParser
import org.antlr.v4.kotlinruntime.CommonTokenStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Parses 1,865 commands taken from IdeaVim's own test suite and compares each parse tree against
 * what the **Java** ANTLR parser produced for it.
 *
 * That parser was deleted when the grammars moved to antlr-kotlin, so `corpus/vimscript-golden.txt`
 * is the only surviving record of its behaviour, and this is the only check that the migration did
 * not change how Vimscript parses. Phase 0 ran this comparison on the JVM only and left extending
 * it to JS as caveat 7; running it here closes that, and it is the broadest behavioural evidence
 * the JS target has.
 *
 * The two targets share the generated parser source, so this is not looking for grammar
 * divergence - it is looking for the places where Kotlin/JS and Kotlin/JVM can still differ
 * underneath it: the ANTLR runtime's platform code, character handling, and the ATN interpreter's
 * arithmetic.
 */
class VimscriptCorpusTest {

  private fun parseTree(input: String): String {
    val lexer = VimscriptLexer(VimCharStream(input + "\n"))
    val parser = VimscriptParser(CommonTokenStream(lexer))
    return parser.script().toStringTree(parser)
  }

  private companion object {
    private const val WITHOUT_BARS = "(commandArgumentWithoutBars"
    private const val WITH_BARS = "(commandArgumentWithBars"
    private const val RENAMED_COUNT = 901

    // The name rules, before and after VIM-4387 made them unambiguous. The old
    // `anyCaseNameWithDigitsAndUnderscores` nested itself inside its own repetition, so a name
    // like `a_b_c_d` grew a tree of `anyCaseNameWithDigitsAndUnderscores` nodes; the new rule is
    // a single loop over `anyCaseWord`s. The tokens are untouched - only the nesting moved, so
    // splicing these three wrappers out of both trees makes them comparable again.
    private val NAME_RULES = setOf(
      "anyCaseNameWithDigitsAndUnderscores",
      "anyCaseNameWithDigitsAndUnderscoresExceptKeywords",
      "anyCaseWord",
    )

    /**
     * Drops the `NAME_RULES` nodes from a `toStringTree` rendering, splicing their children into
     * the parent, so a name's tree compares on its tokens rather than on how the rule nested them.
     * Everything else is copied verbatim, including leaf text that itself contains spaces.
     */
    private fun unwrapNameRules(tree: String): String {
      val out = StringBuilder()
      // One entry per open parenthesis: whether that node is a name rule being spliced.
      val spliced = ArrayDeque<Boolean>()
      var i = 0
      while (i < tree.length) {
        when (tree[i]) {
          '(' -> {
            var end = i + 1
            while (end < tree.length && tree[end] != ' ' && tree[end] != ')') end++
            val label = tree.substring(i + 1, end)
            if (label in NAME_RULES) {
              spliced.addLast(true)
              // Skip the label and the single space that follows it, if there is one.
              i = if (end < tree.length && tree[end] == ' ') end + 1 else end
            } else {
              spliced.addLast(false)
              out.append('(')
              i++
            }
          }
          ')' -> {
            if (spliced.removeLast()) {
              // A spliced node closes without a parenthesis: its children were emitted in place.
            } else {
              out.append(')')
            }
            i++
          }
          else -> {
            out.append(tree[i])
            i++
          }
        }
      }
      return out.toString()
    }
  }

  @Test
  fun `test every corpus command parses the way the Java parser parsed it`() {
    assertTrue(VIMSCRIPT_CORPUS.size > 1800, "expected the full corpus, got ${VIMSCRIPT_CORPUS.size}")

    val divergences = mutableListOf<String>()
    val relabelled = mutableListOf<String>()
    val renamed = mutableListOf<String>()
    for ((input, expected) in VIMSCRIPT_CORPUS) {
      val actual = try {
        parseTree(input)
      } catch (e: Throwable) {
        "threw ${e::class.simpleName}: ${e.message}"
      }
      if (actual == expected) continue
      // One deliberate difference, and only one: `|` as a command separator moved `:normal`,
      // `:lockvar`, `:sort`, `:help`, `:command` and `:read` into the grammar alternative whose
      // argument may hold a bar, so their trees now say `commandArgumentWithBars` where the Java
      // parser said `commandArgumentWithoutBars`. The *tokens* are untouched, which is what this
      // comparison is for, so a relabelling is allowed and anything else is not.
      if (actual == expected.replace(WITHOUT_BARS, WITH_BARS)) {
        relabelled.add(input)
        continue
      }
      // The second deliberate difference: VIM-4387 rewrote the name rules so they no longer nest,
      // which changes the shape of every name in the corpus without changing a token. Unwrapping
      // the name rules from both trees recovers the comparison the golden file was recorded for.
      if (unwrapNameRules(actual) == unwrapNameRules(expected.replace(WITHOUT_BARS, WITH_BARS))) {
        renamed.add(input)
        continue
      }
      divergences.add("input: $input\n  java:   $expected\n  kotlin: $actual")
    }
    assertEquals(emptyList(), divergences.take(20), "${divergences.size} commands parse differently")
    // Counted, so that a later grammar change cannot quietly move more commands across and have it
    // read as the same allowance. The number is a fact about the corpus, not a target.
    assertEquals(
      26,
      relabelled.size,
      "the bar change relabels 26 corpus commands; these are the ones it covers:\n" +
        relabelled.joinToString("\n"),
    )
    assertEquals(
      RENAMED_COUNT,
      renamed.size,
      "the name-rule rewrite restructures $RENAMED_COUNT corpus commands; these are the ones it covers:\n" +
        renamed.joinToString("\n"),
    )
  }
}
