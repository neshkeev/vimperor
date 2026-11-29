/*
 * Copyright 2003-2026 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.extension.textobjuser

import com.maddyhome.idea.vim.api.ExecutionContext
import com.maddyhome.idea.vim.api.ImmutableVimCaret
import com.maddyhome.idea.vim.api.VimEditor
import com.maddyhome.idea.vim.command.TextObjectVisualType
import com.maddyhome.idea.vim.common.TextRange
import com.maddyhome.idea.vim.handler.TextObjectActionHandler
import com.maddyhome.idea.vim.regexp.VimRegex
import com.maddyhome.idea.vim.regexp.match.VimMatchResult
import com.maddyhome.idea.vim.state.mode.SelectionType

/**
 * Computes the [TextRange] of a user-defined text object for the operator/visual machinery.
 */
internal class TextObjUserActionHandler(
  private val patterns: List<String>,
  private val isInner: Boolean,
  private val regionType: SelectionType = SelectionType.CHARACTER_WISE,
) : TextObjectActionHandler() {

  // TextObjectVisualType has no blockwise value, so an operator over a blockwise object falls back to charwise.
  override val visualType: TextObjectVisualType
    get() = if (regionType == SelectionType.LINE_WISE) TextObjectVisualType.LINE_WISE else TextObjectVisualType.CHARACTER_WISE

  override val supportsLinewiseDeletePromotion: Boolean = false

  override fun getRange(
    editor: VimEditor,
    caret: ImmutableVimCaret,
    context: ExecutionContext,
    count: Int,
    rawCount: Int,
  ): TextRange? {
    val caretOffset = caret.offset
    return when (patterns.size) {
      1 -> singlePatternRange(editor, caretOffset)
      2 -> pairPatternRange(editor, caretOffset)
      else -> null
    }
  }

  /**
   * Selects the whole match of a single pattern: the one under the cursor, or else the next one ahead of it.
   */
  private fun singlePatternRange(editor: VimEditor, caretOffset: Int): TextRange? {
    val matches = VimRegex(patterns[0]).findAll(editor)
    val match = matches.firstOrNull { caretOffset in it.range.startOffset until it.range.endOffset }
      ?: matches.firstOrNull { it.range.startOffset >= caretOffset }
      ?: return null
    return TextRange(match.range.startOffset, match.range.endOffset)
  }

  /**
   * Selects text delimited by a [header, footer] pair of patterns. "select-a" ([isInner] `false`) spans the delimiters,
   * from the header start to the footer end; "select-i" spans only the text between them, from the header end to the
   * footer start.
   *
   * The pair around the caret is the header at or before it whose footer still reaches past it, so the caret may sit
   * on the header, the text between, or the footer. A pair that has already ended is behind the caret. The next pair
   * ahead is used instead, and with none ahead nothing is selected.
   */
  private fun pairPatternRange(editor: VimEditor, caretOffset: Int): TextRange? {
    val headers = VimRegex(patterns[0]).findAll(editor)
    val footers = VimRegex(patterns[1]).findAll(editor)
    fun footerFor(header: VimMatchResult.Success) =
      footers.firstOrNull { it.range.startOffset >= header.range.endOffset }

    // `endOffset` is exclusive, so the footer still contains the caret while it is strictly past it.
    val enclosing = headers.lastOrNull { it.range.startOffset <= caretOffset }
      ?.let { header -> footerFor(header)?.let { footer -> header to footer } }
      ?.takeIf { (_, footer) -> footer.range.endOffset > caretOffset }
    val (header, footer) = enclosing
      ?: headers.firstOrNull { it.range.startOffset > caretOffset }
        ?.let { header -> footerFor(header)?.let { footer -> header to footer } }
      ?: return null

    return if (isInner) {
      TextRange(header.range.endOffset, footer.range.startOffset)
    } else {
      TextRange(header.range.startOffset, footer.range.endOffset)
    }
  }
}
