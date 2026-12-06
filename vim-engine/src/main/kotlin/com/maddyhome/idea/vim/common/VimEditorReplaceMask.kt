/*
 * Copyright 2003-2024 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.common

import com.maddyhome.idea.vim.api.VimEditor
import com.maddyhome.idea.vim.api.getLineEndForOffset
import com.maddyhome.idea.vim.api.injector

sealed interface ReplaceModeEdit {
  data class Overwrote(val original: Char) : ReplaceModeEdit

  data object Inserted : ReplaceModeEdit
}

/**
 * Vim's replace stack, keyed by the offset of the typed character rather than by insertion order.
 *
 * Each edit's position is a live marker, so it follows the character when other text moves it, a
 * second caret inserting in front of this one for instance. The marker cannot be a hash key. Its
 * hash is its offsets, and those change while the entry is stored, so `remove` looks in the new
 * bucket and misses. Backspace then restores nothing. The edits are a list, looked up by the
 * marker's current offset.
 */
class VimEditorReplaceMask(private val editor: VimEditor) {
  private class RecordedEdit(val position: LiveRange, val edit: ReplaceModeEdit)

  private val edits = mutableListOf<RecordedEdit>()

  /**
   * Markers that have left the stack and are still being moved on every edit.
   *
   * A host drops a mask's markers when the mask is cleared, and only then. A marker taken off
   * [edits], because backspace found it or a later character was recorded at the same offset, has
   * to stay reachable until that happens, or it is work added to every keystroke afterwards.
   */
  private val spent = mutableListOf<LiveRange>()

  fun recordTypedCharacterAtCaret() {
    for (caret in editor.carets()) {
      val offset = caret.offset
      if (offset < editor.getLineEndForOffset(offset)) {
        record(offset, ReplaceModeEdit.Overwrote(editor.charAt(offset)))
      } else {
        record(offset, ReplaceModeEdit.Inserted)
      }
    }
  }

  fun recordLineBreakAtCaret() {
    for (caret in editor.carets()) {
      recordAutoIndentAndLineBreakBefore(caret.offset)
    }
  }

  private fun recordAutoIndentAndLineBreakBefore(caretOffset: Int) {
    var offset = caretOffset - 1
    while (offset >= 0 && isAutoIndentWhitespace(offset)) {
      record(offset, ReplaceModeEdit.Inserted)
      offset--
    }
    if (offset >= 0 && editor.charAt(offset) == '\n') {
      record(offset, ReplaceModeEdit.Inserted)
    }
  }

  private fun isAutoIndentWhitespace(offset: Int): Boolean {
    val char = editor.charAt(offset)
    return char != '\n' && char.isWhitespace()
  }

  /**
   * Record an overwrite, and an insert, at an offset the caller already knows.
   *
   * The usual path records as it types; these two are for text that is already in the document and
   * has to be *turned into* a replacement afterwards - an external paste. See
   * `replaceTextPastedInReplaceMode`.
   */
  fun recordOverwriteAt(offset: Int, original: Char) {
    record(offset, ReplaceModeEdit.Overwrote(original))
  }

  fun recordInsertAt(offset: Int) {
    record(offset, ReplaceModeEdit.Inserted)
  }

  /**
   * The edit recorded at [offset], removed.
   *
   * The newest one, when more than one marker now sits there. Scanning the list is the lookup:
   * building a fresh marker to use as a key would be a marker the host then moves forever, and a
   * hash of the stored marker is wrong the moment the marker moves.
   */
  fun popEditAt(offset: Int): ReplaceModeEdit? {
    val index = edits.indexOfLast { it.position.startOffset == offset }
    if (index < 0) return null
    val recorded = edits.removeAt(index)
    spent += recorded.position
    return recorded.edit
  }

  /** The markers this mask is keeping alive, so that a host can stop tracking them with it. */
  val markers: Collection<LiveRange> get() = edits.map { it.position } + spent

  private fun record(offset: Int, edit: ReplaceModeEdit) {
    val previous = edits.filter { it.position.startOffset == offset }
    if (previous.isNotEmpty()) {
      spent += previous.map { it.position }
      edits.removeAll { it.position.startOffset == offset }
    }
    edits += RecordedEdit(editor.createLiveMarker(offset, offset), edit)
  }
}

fun forgetAllReplaceMasks() {
  injector.editorGroup.getEditors().forEach { it.replaceMask = null }
}
