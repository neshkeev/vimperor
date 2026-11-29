/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.action.engineCommandProvider
import com.maddyhome.idea.vim.api.globalOptions
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.key.KeySource
import com.maddyhome.idea.vim.state.mode.Mode
import com.maddyhome.idea.vim.state.mode.SelectionType
import com.maddyhome.idea.vim.state.mode.selectionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * `'selection'=exclusive` leaves the caret one past the last character of a Visual selection.
 *
 * A text object used to finish with the caret *on* that character, so the character was not
 * selected: `va'` dropped the closing quote and `viw` the last letter. The caret now sits past
 * the object when the selection grows forward.
 *
 * A repeated `iw` is measured from the character before that caret. Otherwise the caret is
 * already on the following space, and the next `iw` extends from the wrong place. The three
 * steps are the word, the space after it, then the next word: `viw` then `iw` then `iw` lands
 * on `Lorem ipsum`, with the caret on the space before `dolor`.
 *
 * Inclusive, the default, still leaves the caret on the last character.
 */
class ExclusiveSelectionTextObjectTest {

  private class Session(text: String, caretAt: String, exclusive: Boolean) {
    val fake = FakeEditor(text)
    val editor: VsCodeEditor

    init {
      val vimInjector = VsCodeInjector()
      injector = vimInjector
      vimInjector.register(VsCodeEditor(fake))
      engineCommandProvider.getCommands().forEach { injector.keyGroup.registerCommandAction(it) }
      VsCodeCommandProvider.getCommands().forEach { injector.keyGroup.registerCommandAction(it) }
      injector.functionService.registerHandlers()

      editor = injector.editorGroup.getEditors().first() as VsCodeEditor
      val offset = text.indexOf(caretAt)
      check(offset >= 0) { "no '$caretAt' in '$text'" }
      editor.primaryCaret().moveToOffsetNative(offset)
      if (exclusive) injector.globalOptions().selection = "exclusive"
      KeyHandler.getInstance().fullReset(editor)
    }

    fun type(keys: String) {
      val handler = KeyHandler.getInstance()
      val state = handler.keyHandlerState
      for (stroke in injector.parser.parseKeys(keys)) {
        handler.handleKey(editor, stroke, KeySource.TYPED, VsCodeExecutionContext, state)
      }
      editor.flush()
    }

    val caret: Int get() = editor.primaryCaret().offset
    val selection: Pair<Int, Int>
      get() = editor.primaryCaret().let { it.selectionStart to it.selectionEnd }

    /** What VS Code was asked to draw, as document offsets. The active end is exclusive. */
    val drawn: Pair<Int, Int>
      get() = fake.document.offsetAt(fake.selection.anchor) to fake.document.offsetAt(fake.selection.active)
  }

  @Test
  fun `test viw with exclusive selection includes the last letter`() {
    val session = Session("Lorem ipsum dolor sit amet, consectetur adipiscing elit", "rem", exclusive = true)

    session.type("viw")

    assertEquals(SelectionType.CHARACTER_WISE, session.editor.mode.selectionType)
    assertEquals(0 to 5, session.selection, "the engine covers Lorem")
    assertEquals(5, session.caret, "the caret sits on the space after the word")
    assertEquals(0 to 5, session.drawn, "the drawn selection includes the last letter")
  }

  @Test
  fun `test viW with exclusive selection includes the last letter`() {
    val session = Session("Lorem ipsum dolor sit amet, consectetur adipiscing elit", "rem", exclusive = true)

    session.type("viW")

    assertEquals(0 to 5, session.selection)
    assertEquals(5, session.caret)
    assertEquals(0 to 5, session.drawn)
  }

  @Test
  fun `test a repeated iw with exclusive selection extends from the real end`() {
    val session = Session("Lorem ipsum dolor sit amet, consectetur adipiscing elit", "rem", exclusive = true)

    session.type("viwiwiw")

    assertEquals(0 to 11, session.selection, "Lorem ipsum, not the space after it")
    assertEquals(11, session.caret, "the caret sits on the space before dolor")
    assertEquals(0 to 11, session.drawn)
  }

  @Test
  fun `test va quote with exclusive selection includes the closing quote`() {
    val text = "more than 'vim'. IdeaVim"
    val session = Session(text, "im'", exclusive = true)

    session.type("va'")

    val start = text.indexOf(" 'vim'")
    val end = start + " 'vim'".length
    assertEquals(start to end, session.selection, "the leading space and both quotes")
    assertEquals(end, session.caret, "the caret sits on the period")
    assertEquals(start to end, session.drawn)
  }

  @Test
  fun `test vi quote with exclusive selection puts the caret on the closing quote`() {
    val text = "more than 'vim'. IdeaVim"
    val session = Session(text, "im'", exclusive = true)

    session.type("vi'")

    val start = text.indexOf("vim")
    val end = start + "vim".length
    assertEquals(start to end, session.selection, "the letters inside the quotes")
    assertEquals(end, session.caret, "the caret sits on the closing quote")
    assertEquals(start to end, session.drawn)
  }

  @Test
  fun `test va double quote at the end of the line with exclusive selection`() {
    val text = "foo \"bar\"\nbaz"
    val session = Session(text, "ar\"", exclusive = true)

    session.type("va\"")

    val start = text.indexOf(" \"bar\"")
    val end = start + " \"bar\"".length
    assertEquals(start to end, session.selection, "the quote, and not the newline")
    assertEquals(end, session.caret, "the caret sits on the newline")
    assertEquals(start to end, session.drawn)
  }

  @Test
  fun `test deleting an exclusive outer quote removes the closing quote`() {
    val session = Session("more than 'vim'. IdeaVim", "im'", exclusive = true)

    session.type("va'd")

    assertEquals("more than. IdeaVim", session.fake.document.content)
    assertEquals(9, session.caret, "the caret sits on the period")
    assertIs<Mode.NORMAL>(session.editor.mode)
  }

  @Test
  fun `test viw with inclusive selection still leaves the caret on the last letter`() {
    val session = Session("Lorem ipsum dolor sit amet, consectetur adipiscing elit", "rem", exclusive = false)

    session.type("viw")

    assertEquals(0 to 5, session.selection, "the engine still covers the last letter")
    assertEquals(4, session.caret, "inclusive leaves the caret on that letter")
    assertEquals(0 to 4, session.drawn, "the cursor is drawn on the last letter")
  }
}
