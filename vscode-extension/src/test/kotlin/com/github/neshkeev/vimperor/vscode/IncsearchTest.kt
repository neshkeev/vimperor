/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.common.TextRange
import com.maddyhome.idea.vim.state.mode.Mode
import com.maddyhome.idea.vim.state.mode.inVisualMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `'incsearch'` - what is painted while a search is still being typed.
 *
 * This port had written incsearch off, on the grounds that the preview needs the pattern as typed so
 * far and that arrives on the command line rather than through the search group. Both halves were
 * true and the conclusion was wrong: the command line here *is* this host's, so the pattern as typed
 * so far is a string it already has. The reasoning was about IntelliJ's command line, which is a
 * text field with a document listener, and it was never re-examined after this host stopped having
 * one.
 */
class IncsearchTest {

  private class RecordingHighlighter : Highlighter {
    var matches: List<TextRange> = emptyList()
      private set
    var current: TextRange? = null
      private set

    override fun showMatches(editor: VsCodeEditor, ranges: List<TextRange>) { matches = ranges }
    override fun showCurrentMatch(editor: VsCodeEditor, range: TextRange?) { current = range }
    override fun showConfirmation(editor: VsCodeEditor, range: TextRange): () -> Unit = {}
    override fun clear(editor: VsCodeEditor) { matches = emptyList() }
    override fun isShowingAnything(): Boolean = matches.isNotEmpty()

    fun matchedIn(text: String): List<String> = matches.map { text.substring(it.startOffset, it.endOffset) }
    fun currentIn(text: String): String? = current?.let { text.substring(it.startOffset, it.endOffset) }
  }

  private class Session(val text: String, incsearch: Boolean = true) {
    val fake = FakeEditor(text)
    val highlighter = RecordingHighlighter()
    val host = VimHost(highlighter = highlighter).also { it.start() }

    init {
      KeyHandler.getInstance().fullReset(host.editorFor(fake))
      if (incsearch) type(":set incsearch\n".dropLast(1))
      if (incsearch) key("<CR>")
    }

    fun type(text: String) = text.forEach { host.type(fake, it.toString()) }
    fun key(notation: String) = host.key(fake, notation)
    /** Where the view is, so that the match being previewed can be seen to have been scrolled to. */
    val topLine: Int get() = fake.topLine
    val caretOffset: Int get() = host.editorFor(fake).primaryCaret().offset

    val editor: VsCodeEditor get() = host.editorFor(fake)

    /**
     * What a real window sends after the host pushes a selection: the change, reported back.
     *
     * The fake fires no selection events, so a test that needs one says so. `1` is VS Code's
     * `TextEditorSelectionChangeKind.Keyboard` - which a window attached to the preview's own push,
     * a change the host had made.
     */
    fun echoSelection() = host.selectionChanged(fake, 1)

    /** The selection VS Code was left holding, as offsets. */
    val selection: Pair<Int, Int>
      get() = fake.document.offsetAt(fake.selection.anchor) to fake.document.offsetAt(fake.selection.active)
  }

  @Test
  fun `test matches are painted while the pattern is still being typed`() {
    val session = Session("one two one three")
    session.type("/")
    session.type("on")

    assertEquals(listOf("on", "on"), session.highlighter.matchedIn(session.text))
  }

  @Test
  fun `test the match the search would land on is the current one`() {
    val session = Session("one two one three")
    session.type("/")
    session.type("one")

    assertEquals("one", session.highlighter.currentIn(session.text))
    assertEquals(8, session.highlighter.current?.startOffset, "the caret is at 0, so the next match is the second one")
  }

  @Test
  fun `test a backwards search previews the match behind the caret`() {
    // `www` puts the caret on "three", at offset 12, with matches at 0, 8 and 18.
    val session = Session("one two one three one")
    session.type("www")
    session.type("?")
    session.type("one")

    assertEquals(8, session.highlighter.current?.startOffset)
  }

  @Test
  fun `test the preview follows the pattern as it grows`() {
    val session = Session("alpha alps al")
    session.type("/")
    session.type("al")
    assertEquals(3, session.highlighter.matches.size)
    session.type("p")
    assertEquals(2, session.highlighter.matches.size)
    session.type("h")
    assertEquals(1, session.highlighter.matches.size)
  }

  @Test
  fun `test deleting the whole pattern clears the preview`() {
    val session = Session("one two one")
    session.type("/")
    session.type("one")
    assertTrue(session.highlighter.matches.isNotEmpty())

    session.key("<BS>")
    session.key("<BS>")
    session.key("<BS>")

    assertEquals(emptyList(), session.highlighter.matches)
  }

  /**
   * `\v(a+)+b` against a long run of `a` backtracks without a bound. The preview gives up and the
   * caret stays where the prompt opened.
   */
  @Test
  fun `test incsearch gives up on a pattern that backtracks catastrophically`() {
    val session = Session("a".repeat(24) + "\nab")
    session.type("/")
    session.type("\\v(a+)+b")

    assertEquals(emptyList(), session.highlighter.matches)
    assertEquals(0, session.caretOffset)
  }

  /** A half-typed regex is not a regex. `\(` on its way to `\(foo\)` must not throw or complain. */
  @Test
  fun `test a pattern that is not yet valid paints nothing and says nothing`() {
    val session = Session("one two one")
    session.type("/")
    session.type("\\(on")

    assertEquals(emptyList(), session.highlighter.matches)
  }

  /** `/foo/e` searches for `foo`; the offset is not part of the pattern. */
  @Test
  fun `test a search offset is not part of the previewed pattern`() {
    val session = Session("one two one")
    session.type("/")
    session.type("one/e")

    assertEquals(listOf("one", "one"), session.highlighter.matchedIn(session.text))
  }

  @Test
  fun `test the preview scrolls the match into view`() {
    val session = Session((0 until 40).joinToString("\n") { if (it == 30) "needle" else "line $it" })
    assertEquals(0, session.topLine)

    session.type("/")
    session.type("needle")

    assertTrue(session.topLine > 20, "the view should have followed the match, top line is ${session.topLine}")
  }

  @Test
  fun `test nothing is painted while incsearch is off`() {
    val session = Session("one two one", incsearch = false)
    session.type("/")
    session.type("one")

    assertEquals(emptyList(), session.highlighter.matches)
  }

  /**
   * Cancelling puts back what was on screen before, which with `'nohlsearch'` is nothing. The
   * preview is not a search result and must not outlive the prompt that produced it.
   */
  @Test
  fun `test cancelling the search takes the preview away`() {
    val session = Session("one two one")
    session.type("/")
    session.type("one")
    assertTrue(session.highlighter.matches.isNotEmpty())

    session.key("<Esc>")

    assertEquals(emptyList(), session.highlighter.matches)
    assertNull(session.highlighter.current)
  }

  /** And accepting it leaves the search group's own highlights, not the preview's. */
  @Test
  fun `test accepting the search leaves hlsearch in charge`() {
    val session = Session("one two one")
    session.type(":set hlsearch")
    session.key("<CR>")
    session.type("/")
    session.type("one")
    session.key("<CR>")

    assertEquals(listOf("one", "one"), session.highlighter.matchedIn(session.text))
    assertNull(session.highlighter.current, "the preview's current match belongs to the prompt")
  }

  /**
   * `'incsearch'` previews `:s`, `:g` and `:v` as well, which this file used to say Vim does not do.
   *
   * It does, and has since Vim 8.0, and IdeaVim does too - the parse that finds the pattern inside
   * an ex command was simply in `src/main/java` where only one host could reach it.
   */
  @Test
  fun `test a substitute previews its pattern`() {
    val session = Session("one two one")
    session.type(":")
    session.type("s/one")

    assertEquals(listOf("one", "one"), session.highlighter.matchedIn(session.text))
    assertEquals(0, session.highlighter.current?.startOffset, "a command previews from its range, not the caret")
  }

  /** A rangeless `:s` is the current line, so a match on another line is not previewed. */
  @Test
  fun `test a substitute previews only inside its range`() {
    val session = Session("one two\nthree one")
    session.type(":")
    session.type("s/one")

    assertEquals(listOf("one"), session.highlighter.matchedIn(session.text))
    assertEquals(0, session.highlighter.current?.startOffset)
  }

  /** `%` is the whole file, and the preview starts at the range rather than at the caret. */
  @Test
  fun `test a substitute over the whole file previews from the top`() {
    val session = Session("one two\nthree one")
    session.type("G")
    session.type(":")
    session.type("%s/one")

    assertEquals(listOf("one", "one"), session.highlighter.matchedIn(session.text))
    assertEquals(0, session.highlighter.current?.startOffset, "from the range's first line, not the caret's")
  }

  /**
   * A command's preview drops the Visual selection; a search's preview extends it.
   *
   * `v` then `:<C-U>%s/foo` is a command over the whole file that happens to have been started from
   * Visual mode, and Vim removes the selection rather than leaving it looking like the command's
   * range. `v` then `/foo` is the opposite: there the caret move *is* the selection move.
   */
  @Test
  fun `test a substitute preview removes the Visual selection`() {
    val session = Session("one two one")
    session.type("v")
    session.type(":")
    session.key("<C-U>")
    session.type("%s/one")

    assertEquals(false, session.host.editorFor(session.fake).inVisualMode)
    assertEquals(0, session.caretOffset, "the caret is on the previewed match")
  }

  /** A `:` command with no pattern in it is not a preview at all. */
  @Test
  fun `test a colon command with no pattern paints nothing`() {
    val session = Session("one two one")
    session.type(":")
    session.type("write")

    assertEquals(emptyList(), session.highlighter.matches)
  }
  /**
   * The caret follows the preview, which is what makes the *selection* follow it.
   *
   * This was written off once, on the grounds that a host moving the caret would be lying to the
   * engine about where the user is. Vim moves it, and IdeaVim moves it, and fourteen of IdeaVim's
   * fixtures turn on it - because `ve/dolor` extending the Visual selection to the match is the
   * same act as moving the caret there.
   */
  @Test
  fun `test the caret follows the previewed match`() {
    val session = Session("one two one three")
    session.type("/")
    session.type("thr")

    assertEquals(12, session.caretOffset, "the caret should be on the match being previewed")
  }

  @Test
  fun `test each keystroke searches from where the caret started`() {
    val session = Session("on one only one")
    session.type("/")
    session.type("on")
    assertEquals(3, session.caretOffset, "the first match after the caret")
    session.type("l")
    assertEquals(7, session.caretOffset, "onl matches later, and the search still starts from 0")
  }

  @Test
  fun `test a visual selection follows the previewed match`() {
    val session = Session("one two one three")
    session.type("ve")
    session.type("/")
    session.type("thr")

    // Through the match's first character, not up to it: Vim's `'selection'` is inclusive, so the
    // engine covers the character the caret is on. The drawn cursor sits on that character.
    assertEquals(0, session.editor.primaryCaret().selectionStart)
    assertEquals(13, session.editor.primaryCaret().selectionEnd, "through the match's first character")
    assertEquals(0 to 12, session.selection, "the drawn cursor sits on that character")
  }

  /**
   * `:'<,'>s/ -/| -/g` over selected lines, reported from a real window.
   *
   * The preview is meant to drop the Visual selection, but it asked `inVisualMode` - which is false
   * while the prompt is open, because the mode is Command-line with Visual pending. So it moved the
   * caret with the selection still attached, the selection shrank to the first match's line, and
   * `'<,'>` shrank with it: the substitute would have run on that one line.
   */
  @Test
  fun `test a substitute over a Visual range previews without shrinking the range`() {
    val session = Session("a - 1\nb - 2\nc - 3\nd - 4")
    session.type("Vjj")
    session.type(":")
    session.type("s/ -")
    assertEquals(session.selection.first, session.selection.second, "no selection while a command is previewed")

    session.type("/| -/g")
    session.key("<CR>")
    assertEquals("a| - 1\nb| - 2\nc| - 3\nd - 4", session.fake.document.content)
  }

  /**
   * VS Code reporting the preview's selection back must not close the prompt.
   *
   * The host read that report as the user dragging a selection: it forced characterwise Visual mode
   * and reset the key handler, which closed the prompt under the next key typed. It is the host's own
   * push coming back, and `syncCaretsFromEditor` already knew so - it just was not asked.
   */
  @Test
  fun `test the preview's own selection coming back does not close the prompt`() {
    val session = Session("one two one three")
    session.type("ve")
    session.type("/")
    session.type("thr")
    session.echoSelection()
    assertTrue(session.editor.mode is Mode.CMD_LINE, "the prompt should still be open, not ${session.editor.mode}")

    session.type("ee")
    assertTrue(session.editor.mode is Mode.CMD_LINE, "and still taking the pattern, not ${session.editor.mode}")
  }

  /**
   * And one the window blames on the *keyboard* must not drag it either.
   *
   * The echo check above only recognises a report of what this host pushed. From a real trace of
   * `V` `:` `s/-`: the preview pushed a collapsed caret at column 8 and the window reported one back
   * at column **7**, attributed to the keyboard - not an echo, so it was adopted, and the engine's
   * caret followed to 7 and was pushed there, which the window can report again. A report carrying a
   * non-empty selection goes further still and reaches `KeyHandler.reset`, which closes the prompt
   * and leaves the next key typed to the editor.
   *
   * There is no user caret to adopt while a prompt is open: the buffer's is the preview's, borrowed
   * to show the match and put back by `restoreCaret`. Vim's command line owns the cursor.
   */
  @Test
  fun `test a caret move blamed on the keyboard cannot drag the preview's caret`() {
    val session = Session("contexts->REQUEST->beans")
    session.type("V")
    session.type(":")
    session.type("s/-")
    assertEquals(8, session.caretOffset, "the preview should be showing the first match")

    // What the window actually sent, one column to the left of what the host pushed.
    session.fake.selection = selectionAt(7)
    val outcome = session.host.selectionChanged(session.fake, 1)

    assertEquals("ignored, a command line is open", outcome)
    assertEquals(8, session.caretOffset, "the caret still belongs to the preview")
    assertTrue(session.editor.mode is Mode.CMD_LINE, "and the prompt is still open, not ${session.editor.mode}")
    assertTrue(injector.commandLine.getActiveCommandLine() != null, "the command line is still taking keys")
  }

  /** The same guard for a report that carries a selection, which is the one that closed the prompt. */
  @Test
  fun `test a selection blamed on the keyboard cannot close the prompt`() {
    val session = Session("contexts->REQUEST->beans")
    session.type("V")
    session.type(":")
    session.type("s/-")

    session.fake.selection = selectionFrom(4, 8)
    val outcome = session.host.selectionChanged(session.fake, 1)

    assertEquals("ignored, a command line is open", outcome)
    assertTrue(session.editor.mode is Mode.CMD_LINE, "the prompt must survive, not become ${session.editor.mode}")
  }

  /** A collapsed selection the window would report at [column] of the first line. */
  private fun selectionAt(column: Int) = Selection(Position(0, column), Position(0, column))

  /** And one that covers [from] until [to], which is what a drag reports. */
  private fun selectionFrom(from: Int, to: Int) = Selection(Position(0, from), Position(0, to))

  /** Cancelling puts the caret back where the prompt opened, the way Vim does. */
  @Test
  fun `test escape puts the caret back`() {
    val session = Session("one two one three")
    session.type("/")
    session.type("thr")
    session.key("<Esc>")

    assertEquals(0, session.caretOffset)
  }
}
