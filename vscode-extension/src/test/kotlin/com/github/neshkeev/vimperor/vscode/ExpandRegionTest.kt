/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.api.globalOptions
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.extension.ExtensionBean
import com.maddyhome.idea.vim.key.KeySource
import com.maddyhome.idea.vim.state.mode.Mode
import com.maddyhome.idea.vim.state.mode.SelectionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `vim-expand-region`: `+` grows the selection through the text objects around the caret, `_` shrinks it.
 *
 * IdeaVim's suite, played here. A `|` in the starting text is the caret.
 */
class ExpandRegionTest {

  private class Session(text: String, enableNow: Boolean = true) {
    val fake = FakeEditor(text)
    val host = VimHost().also { it.start() }

    init {
      KeyHandler.getInstance().fullReset(host.editorFor(fake))
      if (enableNow) enable()
    }

    fun enable(name: String = "expand-region") {
      injector.extensionLoader.enableExtension(
        ExtensionBean(name, VsCodeExtensions.PLUGIN_ID, "init", ""),
      )
    }

    fun move(offset: Int) = host.editorFor(fake).primaryCaret().moveToOffset(offset)

    fun keys(notation: String) {
      val editor = host.editorFor(fake)
      val handler = KeyHandler.getInstance()
      val state = handler.keyHandlerState
      for (stroke in injector.parser.parseKeys(notation)) {
        handler.handleKey(editor, stroke, KeySource.TYPED, VsCodeExecutionContext, state)
      }
      editor.flush()
    }

    fun script(line: String) =
      injector.vimscriptExecutor.execute(line, host.editorFor(fake), VsCodeExecutionContext, skipHistory = true)

    val content: String get() = fake.document.content
    val caret: Int get() = host.editorFor(fake).primaryCaret().offset
    val mode: Mode get() = injector.vimState.mode

    val selected: String
      get() {
        val caret = host.editorFor(fake).primaryCaret()
        val start = caret.selectionStart
        val end = caret.selectionEnd
        if (start < 0 || end < start || end > content.length) return ""
        return content.substring(start, end)
      }
  }

  private fun session(marked: String, enableNow: Boolean = true): Session {
    val caret = marked.indexOf('|')
    check(caret >= 0) { marked }
    return Session(marked.removeRange(caret, caret + 1), enableNow).also { it.move(caret) }
  }

  private fun assertSelection(session: Session, text: String, mode: Mode) {
    assertEquals(text, session.selected)
    assertEquals(mode, session.mode)
  }

  @Test
  fun `test expand from normal mode selects word under caret`() {
    val session = session("one tw|o three")

    session.keys("+")

    assertSelection(session, "two", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test second expand selects inside quotes`() {
    val session = session("""say "one tw|o three" now""")

    session.keys("++")

    assertSelection(session, "one two three", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test second expand picks the smallest enclosing region`() {
    val session = session("""say "x (one tw|o three) y" now""")

    session.keys("++")

    assertSelection(session, "one two three", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test third expand moves to the next larger region`() {
    val session = session("""say "x (one tw|o three) y" now""")

    session.keys("+++")

    assertSelection(session, "x (one two three) y", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test shrink goes back to the previous region`() {
    val session = session("""say "x (one tw|o three) y" now""")

    session.keys("+++_")

    assertSelection(session, "one two three", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand on the largest region keeps the selection`() {
    val session = session("""say "x (one tw|o three) y" now""")

    session.keys("+++++")

    assertSelection(session, """say "x (one two three) y" now""", Mode.VISUAL(SelectionType.LINE_WISE))
  }

  @Test
  fun `test repeated shrink walks back through every region`() {
    val session = session("""say "x (one tw|o three) y" now""")

    session.keys("+++__")

    assertSelection(session, "two", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test shrink on the smallest region leaves visual mode`() {
    val session = session("""say "x (one tw|o three) y" now""")

    session.keys("+_")

    assertEquals(Mode.NORMAL(), session.mode)
    assertEquals("""say "x (one two three) y" now""", session.content)
  }

  @Test
  fun `test expand skips a region identical to the current one`() {
    val session = session("""foo("a|b", c)""")

    session.keys("++")

    assertSelection(session, """"ab", c""", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand uses WORD between word and quotes`() {
    val session = session("""print(user.name, "hello wor|ld")""")

    session.keys("++")

    assertSelection(session, """world")""", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand selects each region from the original caret position`() {
    val session = session("""print(user.name, "hello wor|ld")""")

    session.keys("+++")

    assertSelection(session, "hello world", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand starts over after the caret moved`() {
    val session = session("""say "one tw|o" (three four)""")

    session.keys("+<Esc>f(lv+")

    assertSelection(session, "three", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test shrink starts over after the caret moved`() {
    val session = session("""say "one tw|o" (three four)""")

    session.keys("++<Esc>f(lv_")

    assertEquals(Mode.NORMAL(), session.mode)
  }

  @Test
  fun `test expand skips regions that do not contain the caret`() {
    val session = session("""fo|o "bar baz"""")

    session.keys("++")

    assertSelection(session, """foo "bar baz"""", Mode.VISUAL(SelectionType.LINE_WISE))
  }

  @Test
  fun `test expand works again after shrinking out of visual mode`() {
    val session = session("""say "one tw|o" (three four)""")

    session.keys("++<Esc>f(lv_v+")

    assertSelection(session, "three", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand skips a region that ends right before the caret`() {
    val session = session("""say "ab|"""")

    session.keys("+")

    assertSelection(session, """"ab"""", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand without any region does nothing`() {
    val session = session("|x")

    session.keys("+")

    assertEquals(Mode.NORMAL(), session.mode)
    assertEquals("x", session.content)
    assertEquals(0, session.caret)
  }

  @Test
  fun `test expand walks out through nested parentheses`() {
    val session = session("f(a, g(b, c|d))")

    session.keys("++++")

    assertSelection(session, "a, g(b, cd)", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand uses text objects provided by other extensions`() {
    val session = session("""  foo "one tw|o" bar""")
    session.enable("textobj-line")

    session.keys("++++")

    assertSelection(session, """foo "one two" bar""", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand and shrink can be remapped`() {
    val session = session("say \"one tw|o three\" now\nnext", enableNow = false)
    session.script("nmap K <Plug>(expand_region_expand)")
    session.script("xmap K <Plug>(expand_region_expand)")
    session.script("xmap J <Plug>(expand_region_shrink)")
    session.enable()

    session.keys("KKKJ")

    assertSelection(session, "one two three", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test plus keeps its default meaning when expand is remapped`() {
    val session = session("say \"one tw|o three\" now\nnext", enableNow = false)
    session.script("nmap K <Plug>(expand_region_expand)")
    session.enable()

    session.keys("+")

    assertEquals(Mode.NORMAL(), session.mode)
    assertEquals("say \"one two three\" now\nnext", session.content)
    assertEquals(session.content.indexOf("next"), session.caret)
  }

  @Test
  fun `test text objects can be configured`() {
    val session = session("""say "one tw|o three" now""")
    session.script("let g:expand_region_text_objects = {'iw': 0, 'ip': 0}")

    session.keys("++")

    assertSelection(session, """say "one two three" now""", Mode.VISUAL(SelectionType.LINE_WISE))
  }

  @Test
  fun `test configured text objects can be nested`() {
    val session = session("f(a, g(b, c|d))")
    session.script("let g:expand_region_text_objects = {'iw': 0, 'ib': 1}")

    session.keys("+++")

    assertSelection(session, "a, g(b, cd)", Mode.VISUAL(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand ends in select mode when requested`() {
    val session = session("""say "one tw|o three" now""")
    session.script("let g:expand_region_use_select_mode = 1")

    session.keys("+")

    assertSelection(session, "two", Mode.SELECT(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand and shrink work in select mode`() {
    val session = session("""say "one tw|o three" now""")
    session.script("let g:expand_region_use_select_mode = 1")

    session.keys("+++_")

    assertSelection(session, "one two three", Mode.SELECT(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test selectmode cmd turns on select mode`() {
    val session = session("""say "one tw|o three" now""")
    session.script("set selectmode=cmd")

    session.keys("++")

    assertSelection(session, "one two three", Mode.SELECT(SelectionType.CHARACTER_WISE))
  }

  @Test
  fun `test expand restores the options it changes`() {
    val session = session("""say "one tw|o three" now""")

    session.keys("++")

    assertTrue(injector.globalOptions().wrapscan)
    assertFalse(injector.globalOptions().visualbell)
  }

  /**
   * `let x = { hello : 123 }` with the caret on `hello`. `ve` already selects the word, which is
   * the smallest region, so the first `+` has to take the inside of the braces. Growing out to the
   * paragraph and shrinking back, one `+` takes that inside again. It must not jump to the paragraph.
   */
  @Test
  fun `test growing again from the selection it shrank back to takes the next region`() {
    val session = Session("let x = {\n    hello : 123\n}\n")
    session.keys("jwve")
    assertEquals("hello", session.selected)

    session.keys("+")
    assertEquals("    hello : 123", session.selected)

    session.keys("++__+")

    assertEquals("    hello : 123", session.selected)
    assertEquals(Mode.VISUAL(SelectionType.CHARACTER_WISE), session.mode)
  }

  /**
   * The trace of a held `+`: the input method commits `++` as one composition. Both copies used to
   * grow before the screen drew the first, so the word became the whole paragraph. One press grows
   * once, to the inside of the braces.
   */
  @Test
  fun `test a composed double plus grows once`() {
    val session = Session("let x = {\n    hello : 123\n}\n")
    session.keys("jwve+_")
    assertEquals("hello", session.selected)

    session.host.compositionStarted()
    session.host.typedDuringComposition("+")
    session.host.compositionUpdated("++", 1)
    val decision = session.host.compositionEnded()
    check(decision is ComposedTextDecision.Commit)
    assertEquals("+", decision.text)
    session.host.type(session.fake, decision.text)

    assertEquals("    hello : 123", session.selected)
    assertEquals(Mode.VISUAL(SelectionType.CHARACTER_WISE), session.mode)
  }

  /**
   * `V` on `    hello : 123` already covers the indent and the inside of the braces. The caret sits
   * on the indent, so the smallest region is those spaces. `+` has to take the paragraph, which is
   * the first region that contains the line.
   */
  @Test
  fun `test expand from a visual line takes the region that contains the line`() {
    val session = Session("let x = {\n    hello : 123\n}\n")
    session.keys("jV")
    assertEquals("    hello : 123\n", session.selected)
    assertEquals(Mode.VISUAL(SelectionType.LINE_WISE), session.mode)

    session.keys("+")

    assertEquals(session.content, session.selected)
    assertEquals(Mode.VISUAL(SelectionType.LINE_WISE), session.mode)
  }

  /**
   * `vip` is already the paragraph, and that is the largest region. `+` must leave it selected.
   * Measuring returns to Normal before it knows there is nothing larger, so the selection has to be
   * put back.
   */
  @Test
  fun `test expand keeps a visual selection that nothing contains`() {
    val session = Session("let x = {\n    hello : 123\n}\n")
    session.keys("vip")
    assertEquals(session.content, session.selected)
    assertEquals(Mode.VISUAL(SelectionType.LINE_WISE), session.mode)

    session.keys("+")

    assertEquals(session.content, session.selected)
    assertEquals(Mode.VISUAL(SelectionType.LINE_WISE), session.mode)
  }

  @Test
  fun `test expand walks through every region of the documented example`() {
    val session = session("""print(user.name, "hello wor|ld")""")

    session.keys("++++")
    assertEquals("""user.name, "hello world"""", session.selected)

    session.keys("+")
    assertSelection(session, """print(user.name, "hello world")""", Mode.VISUAL(SelectionType.LINE_WISE))
  }
}
