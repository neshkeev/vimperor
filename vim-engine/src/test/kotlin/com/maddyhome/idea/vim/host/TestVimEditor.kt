/*
 * Copyright 2003-2026 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.host

import com.maddyhome.idea.vim.api.BufferPosition
import com.maddyhome.idea.vim.api.VimCaret
import com.maddyhome.idea.vim.api.MutableVimEditor
import com.maddyhome.idea.vim.api.VimEditor
import com.maddyhome.idea.vim.api.VimEditorBase
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.impl.state.VimStateMachineImpl
import com.maddyhome.idea.vim.api.LineDeleteShift
import com.maddyhome.idea.vim.api.VimVisualPosition
import com.maddyhome.idea.vim.api.VimVirtualFile
import com.maddyhome.idea.vim.common.TextRange
import com.maddyhome.idea.vim.api.VimScrollingModel
import com.maddyhome.idea.vim.api.VimCaretListener
import com.maddyhome.idea.vim.api.ExecutionContext
import com.maddyhome.idea.vim.common.LiveRange
import com.maddyhome.idea.vim.api.VimFoldRegion
import com.maddyhome.idea.vim.api.VimRangeMarker
import com.maddyhome.idea.vim.api.ImmutableVimCaret
import com.maddyhome.idea.vim.state.mode.Mode
import com.maddyhome.idea.vim.api.VimIndentConfig
import com.maddyhome.idea.vim.common.VimEditorReplaceMask
import com.maddyhome.idea.vim.state.mode.SelectionType
import com.maddyhome.idea.vim.api.VimDocument
import com.maddyhome.idea.vim.common.ChangesListener

/**
 * A real, in-memory [VimEditor] over a fixed string, for the regex tests.
 *
 * These tests used Mockito, which kept them on the JVM and left the regex *matcher* - the largest
 * untested surface phase 0 identified - with no evidence on JS at all. A hand-written fake runs
 * anywhere, and is stricter besides: an unstubbed member throws here, where Mockito quietly returns
 * null or zero.
 *
 * Only what the regex engine actually asks for is implemented. Everything else is [TODO], so a test
 * that starts depending on more of the editor says which member it needs instead of matching against
 * a silent default.
 */
class TestVimEditor(
  text: String,
  private val carets: List<VimCaret>,

  /**
   * The file behind this buffer.
   *
   * A parameter rather than a constant because two editors with the same path are one buffer as far
   * as marks and diffs are concerned - and a test that needs two files, like `:diffthis` in two
   * windows, needs two names.
   */
  private val path: String = "headless://buffer",
) : VimEditorBase(), MutableVimEditor {

  /**
   * The buffer. Mutable because editing changes it, and rebuilt line starts with it - the offsets
   * are what turns an offset into a line and column, so they cannot go stale.
   */
  var text: String = text
    private set

  /** Line start offsets, plus a final entry at the end of the text. */
  private var lineStarts: IntArray = lineStartsOf(text)

  init {
    // So the editor group can list it. Anything that walks the open editors - the mark service on
    // every edit, for one - sees nothing at all otherwise.
    (injector.editorGroup as? HeadlessEditorGroup)?.register(this)
  }

  private fun lineStartsOf(text: String): IntArray = buildList {
    add(0)
    text.forEachIndexed { index, c -> if (c == '\n') add(index + 1) }
  }.toIntArray()

  private fun setText(newText: String) {
    text = newText
    lineStarts = lineStartsOf(newText)
  }

  override fun insertText(caret: VimCaret, atPosition: Int, text: CharSequence) {
    val at = atPosition.coerceIn(0, this.text.length)
    edit(at, at, text.toString())
  }

  override fun replaceString(start: Int, end: Int, newString: String) {
    val from = start.coerceIn(0, text.length)
    val to = end.coerceIn(from, text.length)
    edit(from, to, newString)
  }

  /**
   * The markers a test has taken out on this buffer. See [TestRangeMarker].
   *
   * Live rather than a snapshot: `:global`, `:folddoopen` and `:folddoclosed` collect one marker
   * per line *before* running anything, precisely because the command they run can move the lines
   * underneath them.
   */
  private val markers: MutableList<TestRangeMarker> = mutableListOf()

  internal fun addMarker(marker: TestRangeMarker) {
    markers += marker
  }

  internal fun removeMarker(marker: TestRangeMarker) {
    markers -= marker
  }

  /**
   * Replaces `[from, to)` with [replacement], and moves the markers the way a document would.
   *
   * The rule is IntelliJ's, because the commands that use markers were written against it: an
   * offset at or before the edit stays put, an offset at or after its end shifts by the change in
   * length, and an offset *strictly inside* a deleted span is invalidated. That last one is what
   * lets `:global d` step over a line another `:global d` already took.
   */
  private fun edit(from: Int, to: Int, replacement: String) {
    val old = text.substring(from, to)
    setText(text.substring(0, from) + replacement + text.substring(to))
    val delta = replacement.length - (to - from)
    for (marker in markers) {
      when {
        marker.offset in (from + 1) until to -> marker.invalidate()
        marker.offset >= to -> marker.offset += delta
      }
    }
    if (changeListeners.isNotEmpty()) {
      val change = ChangesListener.Change(old, replacement, from)
      for (listener in changeListeners.toList()) listener.documentChanged(change)
    }
  }

  /** Listeners the change group registers while Insert mode is collecting what a count will repeat. */
  private val changeListeners = mutableListOf<ChangesListener>()

  /**
   * Appends a line, returning the offset of its start. Vim's `addLine` is used for `o` and `O`; a
   * host with a real document would insert into it, and here the buffer is the document.
   */
  override fun addLine(atPosition: Int): Int {
    val insertAt = getLineStartOffset(atPosition)
    edit(insertAt, insertAt, "\n")
    return insertAt
  }

  override fun text(): CharSequence = text

  override fun fileSize(): Long = text.length.toLong()

  // A trailing newline does not open a line, matching how the editor counts them.
  override fun nativeLineCount(): Int =
    if (text.isEmpty()) 0 else lineStarts.size - (if (text.endsWith("\n")) 1 else 0)

  override fun getLineStartOffset(line: Int): Int = when {
    line < 0 -> 0
    line >= lineStarts.size -> text.length
    else -> lineStarts[line]
  }

  override fun getLineEndOffset(line: Int): Int = when {
    line < 0 -> 0
    line + 1 >= lineStarts.size -> text.length
    // The offset of the newline itself, not of the next line.
    else -> lineStarts[line + 1] - 1
  }

  override fun offsetToBufferPosition(offset: Int): BufferPosition {
    if (offset < 0) return BufferPosition(-1, -1)
    if (offset > text.length) return BufferPosition(-1, -1)
    var line = lineStarts.indexOfFirst { it > offset }
    line = if (line < 0) lineStarts.size - 1 else line - 1
    return BufferPosition(line, offset - lineStarts[line])
  }

  override fun bufferPositionToOffset(position: BufferPosition): Int {
    val line = position.line.coerceIn(0, lineStarts.size - 1)
    return (lineStarts[line] + position.column).coerceIn(0, text.length)
  }

  override fun carets(): List<VimCaret> = carets

  override fun nativeCarets(): List<VimCaret> = carets

  override fun currentCaret(): VimCaret = carets.first()

  override fun primaryCaret(): VimCaret = carets.first()

  // ---- Not reached by the regex engine. Each names itself if that ever changes.

  override fun getLineRange(line: Int): Pair<Int, Int> = TODO("TestVimEditor.getLineRange is not implemented yet")
  override fun forEachCaret(action: (VimCaret) -> Unit) {
    inForEachCaret = true
    try {
      carets.forEach(action)
    } finally {
      inForEachCaret = false
    }
  }

  override fun forEachNativeCaret(action: (VimCaret) -> Unit, reverse: Boolean) =
    forEachCaret(action)

  /**
   * Whether a per-caret walk is in progress. IntelliJ forbids nesting them, and the engine asks
   * before starting one; with a single caret there is nothing to nest.
   */
  override fun isInForEachCaretScope(): Boolean = inForEachCaret

  private var inForEachCaret = false

  /** Writable. A read-only buffer is a real editor state, but not one these tests exercise. */
  override fun isWritable(): Boolean = true

  override fun isDocumentWritable(): Boolean = true

  /** False - a one-line editor is IntelliJ's inline input field, not a buffer. */
  override fun isOneLineMode(): Boolean = false

  /**
   * The range, unchanged. The engine's own comment calls this "a function for refactoring, get rid
   * of it": it exists so a host can widen a delete to swallow a trailing newline. A buffer that is
   * plain text has nothing to adjust, so it hands back what it was given.
   */
  override fun search(
    pair: Pair<Int, Int>,
    editor: VimEditor,
    shiftType: LineDeleteShift,
  ): Pair<Pair<Int, Int>, LineDeleteShift> = pair to shiftType

  /**
   * Visual position equals buffer position here. They differ in a real editor when lines are folded
   * or soft-wrapped, and nothing is displayed to fold or wrap.
   */
  override fun offsetToVisualPosition(offset: Int): VimVisualPosition {
    val position = offsetToBufferPosition(offset)
    return VimVisualPosition(position.line, position.column)
  }

  override fun visualPositionToOffset(position: VimVisualPosition): Int =
    bufferPositionToOffset(BufferPosition(position.line, position.column))

  override fun visualPositionToBufferPosition(position: VimVisualPosition): BufferPosition =
    BufferPosition(position.line, position.column)

  override fun bufferPositionToVisualPosition(position: BufferPosition): VimVisualPosition =
    VimVisualPosition(position.line, position.column)

  /**
   * A file, because marks require one.
   *
   * `VimMarkServiceBase.createMark` returns null outright when `getVirtualFile()` is null, so a
   * buffer with no file has no marks at all - not `'[`, not `']`, not a single lowercase mark, and
   * silently rather than with an error. Its `path` has to agree with [getPath], since marks are
   * stored under the file's path and read back under the editor's.
   *
   * This is the constraint a VS Code host meets first: whatever it uses for buffer identity has to
   * arrive here, and an untitled buffer with no URI would lose marks.
   */
  override fun getVirtualFile(): VimVirtualFile = TestVirtualFile(path)
  override fun deleteString(range: TextRange) {
    replaceString(range.startOffset, range.endOffset, "")
  }

  override fun getScrollingModel(): VimScrollingModel = TODO("TestVimEditor.getScrollingModel is not implemented yet")
  override fun removeCaret(caret: VimCaret): Unit = TODO("TestVimEditor.removeCaret is not implemented yet")
  override fun addCaret(offset: Int): VimCaret? = TODO("TestVimEditor.addCaret is not implemented yet")
  override fun makePrimaryCaret(caret: VimCaret): VimCaret =
    TODO("TestVimEditor.makePrimaryCaret is not implemented yet")
  /**
   * Nothing to remove: a headless editor is built with the carets it is given and never grows one.
   *
   * A `TODO` until `:print` reached it - every command that prints a range drops the secondary
   * carets first, so none of them could run here at all.
   */
  override fun removeSecondaryCarets() {}
  override fun vimSetSystemBlockSelectionSilently(start: BufferPosition, end: BufferPosition): Unit = TODO("TestVimEditor.vimSetSystemBlockSelectionSilently is not implemented yet")
  override fun addCaretListener(listener: VimCaretListener): Unit = TODO("TestVimEditor.addCaretListener is not implemented yet")
  override fun removeCaretListener(listener: VimCaretListener): Unit = TODO("TestVimEditor.removeCaretListener is not implemented yet")
  override fun isDisposed(): Boolean = false

  override fun removeSelection(): Unit = TODO("TestVimEditor.removeSelection is not implemented yet")
  /**
   * A stable name, because local marks are keyed by it.
   *
   * `VimMarkServiceBase.getLocalMark` returns null outright when the editor has no path, so a
   * buffer without one silently has no marks - `'[`, `']` and every lowercase mark included. That
   * is real engine behaviour rather than a gap in this fake, and it is worth knowing before a host
   * hands the engine a scratch buffer: whatever a VS Code host uses for identity, a URI most
   * likely, has to arrive here.
   */
  override fun getPath(): String = path
  override fun extractProtocol(): String? = TODO("TestVimEditor.extractProtocol is not implemented yet")
  /**
   * Leaving Insert mode. A headless editor has no insert state of its own, so this is the engine's
   * `processEscape`, which steps the caret back and records the `^` mark.
   */
  override fun exitInsertMode(context: ExecutionContext) {
    injector.changeGroup.processEscape(this, context)
  }
  override fun exitSelectModeNative(adjustCaret: Boolean): Unit = TODO("TestVimEditor.exitSelectModeNative is not implemented yet")
  /** No live templates without an IDE that has them. */
  override fun isTemplateActive(): Boolean = false

  override fun startGuardedBlockChecking() {}

  override fun stopGuardedBlockChecking() {}

  override fun hasUnsavedChanges(): Boolean = false

  override fun getLastVisualLineColumnNumber(line: Int): Int = TODO("TestVimEditor.getLastVisualLineColumnNumber is not implemented yet")
  /**
   * A range that stays where it was taken. Insert mode records one at the caret on the way in, and
   * the offset it wants is that starting point, which an edit does not move.
   */
  override fun createLiveMarker(start: Int, end: Int): LiveRange = object : LiveRange {
    override val startOffset: Int = start
    override val endOffset: Int = end
  }
  /**
   * Spaces, because a host with no `'expandtab'` has nothing to consult about tabs.
   *
   * Every indenting command in the engine builds its indent through here, so this being a `TODO`
   * meant none of them could be tested headlessly at all - `:left`, `:right` and `:center` are the
   * ones that found it.
   */
  override fun createIndentBySize(size: Int): String = " ".repeat(size.coerceAtLeast(0))
  /**
   * The folds a test has asked for, which is the only way a headless buffer has any.
   *
   * Nothing here folds by itself - there is no display to fold - so a fold is something a test
   * states. `:folddoopen` and `:folddoclosed` are the commands that need it, and without this they
   * would only ever be tested against a buffer where every line is open, which tests one of the
   * two.
   */
  val collapsedFolds: MutableList<TestFoldRegion> = mutableListOf()

  /** Collapses the lines [first]..[last], counting from zero. */
  fun collapseLines(first: Int, last: Int) {
    collapsedFolds += TestFoldRegion(getLineStartOffset(first), getLineEndOffset(last))
  }

  override fun getCollapsedFoldRegionAtOffset(offset: Int): VimFoldRegion? =
    collapsedFolds.firstOrNull { !it.isExpanded && offset >= it.startOffset && offset <= it.endOffset }

  override fun getFoldRegionsAtOffset(offset: Int): List<VimFoldRegion> =
    collapsedFolds.filter { offset >= it.startOffset && offset <= it.endOffset }

  override fun getFoldRegionAtLine(line: Int): VimFoldRegion? = TODO("TestVimEditor.getFoldRegionAtLine is not implemented yet")
  /** Nothing is folded, because nothing is displayed. */
  override fun getCollapsedFoldRegionAtVisualStartLine(line: Int): VimFoldRegion? = null

  override fun getAllFoldRegions(): List<VimFoldRegion> = emptyList()

  override fun applyFoldLevel(foldLevel: Int): Unit = TODO("TestVimEditor.applyFoldLevel is not implemented yet")
  override fun getMaxFoldDepth(): Int = TODO("TestVimEditor.getMaxFoldDepth is not implemented yet")
  override fun createFoldRegion(startOffset: Int, endOffset: Int, collapse: Boolean): VimFoldRegion? = TODO("TestVimEditor.createFoldRegion is not implemented yet")
  override fun deleteFoldRegionAtOffset(offset: Int): Boolean = TODO("TestVimEditor.deleteFoldRegionAtOffset is not implemented yet")
  override fun deleteFoldRegionsRecursivelyAtOffset(offset: Int): Boolean = TODO("TestVimEditor.deleteFoldRegionsRecursivelyAtOffset is not implemented yet")
  /**
   * The caret itself. IntelliJ replaces caret objects as the document changes, so the engine asks
   * for the current version of one it is holding; this caret is mutable and never replaced.
   */
  override fun <T : ImmutableVimCaret> findLastVersionOfCaret(caret: T): T = caret

  /**
   * The mode lives in the state machine, and `VimEditorBase` is what reads and writes it there.
   *
   * An editor that kept the mode in a field of its own would set it successfully and change
   * nothing: `KeyHandler` asks the state machine, so `i` would appear to work and the next key
   * would still be read as a normal-mode command.
   */
  override fun updateMode(mode: Mode) {
    (injector.vimState as VimStateMachineImpl).mode = mode
  }

  override fun updateIsReplaceCharacter(isReplaceCharacter: Boolean) {
    (injector.vimState as VimStateMachineImpl).isReplaceCharacter = isReplaceCharacter
  }

  override val lfMakesNewLine: Boolean get() = TODO("TestVimEditor.lfMakesNewLine is not implemented yet")
  /** Where to go after a change finishes - insert after `cw`, normal after `x`. */
  override var vimChangeActionSwitchMode: Mode? = null

  override val indentConfig: VimIndentConfig get() = TODO("TestVimEditor.indentConfig is not implemented yet")
  /**
   * Stored, not computed. Leaving Replace clears it, and a setter that throws means that mode can
   * never be left.
   */
  override var replaceMask: VimEditorReplaceMask? = null
  /**
   * One project, one id. The jump list is keyed by it, because IntelliJ keeps a separate jump list
   * per project window.
   */
  override val projectId: String get() = "headless"

  override var vimLastSelectionType: SelectionType?
    get() = TODO("TestVimEditor.vimLastSelectionType is not implemented yet")
    set(_) = TODO("TestVimEditor.vimLastSelectionType is not implemented yet")
  override var insertMode: Boolean = false

  /**
   * A document with no guards. Listeners are told about each edit, which is how an insert count
   * learns the characters to repeat: the change group registers one for the length of Insert mode.
   *
   * It exists because the put machinery asks a document whether an offset is guarded - notebook
   * cells have such a guard and a plain buffer does not - and that one question was enough to make
   * `:put`, `:copy`, `:move`, `:read` and `:append` all report "Not implemented yet :(" here while
   * working perfectly well in both real hosts.
   */
  override val document: VimDocument = object : VimDocument {
    override fun addChangeListener(listener: ChangesListener) {
      changeListeners += listener
    }

    override fun removeChangeListener(listener: ChangesListener) {
      changeListeners -= listener
    }
    override fun getOffsetGuard(offset: Int): LiveRange? = null
    override fun getRangeGuard(start: Int, end: Int): LiveRange? = null
  }
}

/** The one buffer a headless test has, named so that marks can be keyed by it. */
internal data class TestVirtualFile(override val path: String) : VimVirtualFile {
  override val protocol: String = "headless"
  override val extension: String? = null
}

/** A fold a test asked for. See [TestVimEditor.collapsedFolds]. */
class TestFoldRegion(override val startOffset: Int, override val endOffset: Int) : VimFoldRegion {
  override var isExpanded: Boolean = false
}

/**
 * A marker that follows edits, which is the whole point of a marker.
 *
 * The headless host had none - `createRangeMarker` was a `TODO` reading "nothing here needs that
 * yet" - and that was true right up until `:folddoopen` was written. It was never only about the
 * fold commands: `:global` collects one of these per matching line before it runs anything, so
 * every `:g/pattern/command` in the engine's own test suite was reaching a `TODO` too.
 */
class TestRangeMarker(private val editor: TestVimEditor, internal var offset: Int) : VimRangeMarker {
  private var valid = true

  override val startOffset: Int get() = offset
  override val endOffset: Int get() = offset
  override val isValid: Boolean get() = valid

  internal fun invalidate() {
    valid = false
  }

  override fun dispose() {
    editor.removeMarker(this)
  }
}
