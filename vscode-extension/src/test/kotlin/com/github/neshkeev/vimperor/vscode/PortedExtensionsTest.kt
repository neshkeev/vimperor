/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import com.github.neshkeev.vimperor.sign.Signs
import com.maddyhome.idea.vim.api.BufferPosition
import com.maddyhome.idea.vim.state.mode.Mode
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.extension.ExtensionBean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The extensions ported after the first, tested for what they do rather than that they loaded.
 *
 * Each one moved from `src/main/java`, where it was a `VimExtension` on an IntelliJ extension
 * point, to `vim-engine/src/main/kotlin`, where it is a `@VimPlugin` function that both hosts
 * compile. The plugin keeps a two-line adapter so `set <name>` still works in IntelliJ; when the
 * plugin goes, so does the adapter, and the extension stays.
 *
 * `ReplaceWithRegisterTest` covers the first one separately because it is also the file that proves
 * the loader itself.
 */
class PortedExtensionsTest {

  private class Session(text: String, extension: String) {
    val fake = FakeEditor(text)
    val host = VimHost().also { it.start() }

    init {
      KeyHandler.getInstance().fullReset(host.editorFor(fake))
      injector.extensionLoader.enableExtension(
        ExtensionBean(extension, VsCodeExtensions.PLUGIN_ID, "init", ""),
      )
    }

    fun type(text: String) = text.forEach { host.type(fake, it.toString()) }
    fun move(offset: Int) = host.editorFor(fake).primaryCaret().moveToOffset(offset)
    fun script(line: String) =
      injector.vimscriptExecutor.execute(line, host.editorFor(fake), VsCodeExecutionContext, skipHistory = true)

    /**
     * An ex command as a user runs one: typed, then `<CR>`.
     *
     * Not [script], which is the same command by a shorter road and stops short of the buffer. The
     * engine writes an edit into `VsCodeEditor`'s own buffer synchronously and the host flushes it
     * out to the document when the key that caused it has been handled - so a command that edits
     * has to arrive as keys, or the edit is made and never seen.
     */
    fun ex(command: String) {
      type(":$command")
      host.key(fake, "<CR>")
    }

    val content: String get() = fake.document.content
    val caret: Int get() = host.editorFor(fake).primaryCaret().offset

    /** Where the caret is as a line and a column, for assertions that span lines. */
    val caretAt: BufferPosition get() = host.editorFor(fake).primaryCaret().getBufferPosition()
    val mode: Mode get() = host.editorFor(fake).mode
  }

  // ---- vim-paragraph-motion --------------------------------------------------------------------

  /**
   * The whole reason the extension exists: Vim's `}` stops only at a line with *nothing* on it, so
   * a line holding two spaces is not a boundary and the motion sails past it.
   */
  @Test
  fun `test the paragraph motion stops at a line of only whitespace`() {
    val session = Session("one\n  \ntwo\n\nthree\n", "vim-paragraph-motion")

    session.type("}")

    assertEquals(4, session.caret, "on the whitespace-only line, which plain `}` would skip")
  }

  @Test
  fun `test it goes backwards too`() {
    val session = Session("one\n  \ntwo\n", "vim-paragraph-motion")
    session.type("}")
    session.type("}")

    session.type("{")

    assertEquals(4, session.caret)
  }

  /** A count reaches an extension the same way it reaches a built-in, through `v:count1`. */
  @Test
  fun `test a count moves that many paragraphs`() {
    val session = Session("one\n  \ntwo\n  \nthree\n", "vim-paragraph-motion")

    session.type("2}")

    // "one\n" is 0..3, "  \n" is 4..6, "two\n" is 7..10, so the second whitespace-only line starts
    // at 11. IdeaVim's own ParagraphMotionTest fixes the landing point as the *start* of that line.
    assertEquals(11, session.caret, "the start of the second whitespace-only line, not the first")
  }

  /**
   * `d}` takes the whole line, newline included, because `:h exclusive` has **two** rules and this
   * is the second one.
   *
   * This test asserted `"\n  \ntwo\n"` and argued for it from the first rule alone - "an exclusive
   * motion whose end lands in column 1 has that end pulled back to the end of the previous line,
   * and becomes inclusive" - and warned that it was "the kind of thing a later change would fix".
   * The change came, from upstream, and the warning was pointing the wrong way: the rule it cited
   * is real and is not the one that applies here. Vim's own words, in order:
   *
   *  1. "If the motion is exclusive and the end of the motion is in column 1, the end of the motion
   *     is moved to the end of the previous line and the motion becomes inclusive."
   *  2. `*exclusive-linewise*` - "If the motion is exclusive, the end of the motion is in column 1
   *     **and the start of the motion was at or before the first non-blank in the line**, the motion
   *     becomes linewise."
   *
   * The caret is at column 0 of `one`, which is at or before its first non-blank, so the second rule
   * applies on top of the first and the motion is linewise - and a linewise `d` takes the line's
   * newline with it. Vim's own example for that rule says so outright: "If a paragraph begins with
   * some blanks and you do `d}` while standing on the first non-blank, all the lines of the
   * paragraph are deleted, including the blanks."
   *
   * IdeaVim's `ParagraphMotionTest` was changed to this expectation in the same range as the fix.
   */
  @Test
  fun `test it composes with an operator`() {
    val session = Session("one\n  \ntwo\n", "vim-paragraph-motion")

    session.type("d}")

    assertEquals("  \ntwo\n", session.content)
  }

  // ---- textobj-entire --------------------------------------------------------------------------

  @Test
  fun `test ae is the whole buffer`() {
    val session = Session("  one\ntwo  \n", "textobj-entire")

    session.type("dae")

    assertEquals("", session.content)
  }

  /**
   * `ie` is the same minus the surrounding whitespace, which is the half that is not `ggVG`.
   */
  @Test
  fun `test ie leaves the surrounding whitespace behind`() {
    val session = Session("\n\n  one two  \n\n", "textobj-entire")

    session.type("die")

    assertEquals("\n\n    \n\n", session.content, "the leading and trailing blanks stay")
  }

  @Test
  fun `test it composes with an operator other than delete`() {
    val session = Session("one two\n", "textobj-entire")

    session.type("gUie")

    assertEquals("ONE TWO\n", session.content)
  }

  // ---- textobj-line ----------------------------------------------------------------------------

  /**
   * `al` is the line's characters without the newline, which is what makes it different from `dd`:
   * a linewise delete takes the line away, `dal` empties it and leaves it there.
   */
  @Test
  fun `test al is the line without its newline`() {
    val session = Session("one\n  two  \nthree\n", "textobj-line")

    session.type("jdal")

    assertEquals("one\n\nthree\n", session.content)
  }

  /** `il` is the same minus the surrounding whitespace, so the indentation survives. */
  @Test
  fun `test il leaves the indentation behind`() {
    val session = Session("one\n  two  \nthree\n", "textobj-line")

    session.type("jdil")

    assertEquals("one\n    \nthree\n", session.content, "the leading and trailing blanks stay")
  }

  @Test
  fun `test il composes with an operator other than delete`() {
    val session = Session("one\n  two  \nthree\n", "textobj-line")

    session.type("jgUil")

    assertEquals("one\n  TWO  \nthree\n", session.content)
  }

  /**
   * Nothing to select on a blank line, and null rather than an empty range is what makes that a
   * no-op instead of a join with the line below.
   */
  @Test
  fun `test al on an empty line does nothing`() {
    val session = Session("one\n\nthree\n", "textobj-line")

    session.type("jdal")

    assertEquals("one\n\nthree\n", session.content)
  }

  /** And `il` says the same about a line that is only whitespace: there is no text on it. */
  @Test
  fun `test il on a whitespace-only line does nothing`() {
    val session = Session("one\n    \nthree\n", "textobj-line")

    session.type("jdil")

    assertEquals("one\n    \nthree\n", session.content)
  }

  // ---- visual-star-search ----------------------------------------------------------------------

  /**
   * `*` on a selection searches for the selection, where Vim's own `*` searches for the word under
   * the caret and ignores the selection entirely.
   */
  @Test
  fun `test star in visual mode searches for the selection`() {
    val session = Session("alpha beta\nsome beta here\n", "visual-star-search")

    session.type("wve*")

    assertEquals(1, session.caretAt.line, "should have landed on the second line")
    assertEquals(5, session.caretAt.column)
  }

  /** `#` is the same search the other way. */
  @Test
  fun `test hash in visual mode searches backwards`() {
    val session = Session("beta one\ntwo beta\n", "visual-star-search")

    session.type("jwve#")

    assertEquals(0, session.caretAt.line, "should have wrapped back to the first line")
    assertEquals(0, session.caretAt.column)
  }

  /** The search leaves Visual mode, the way `*` does from Normal. */
  @Test
  fun `test the search leaves visual mode`() {
    val session = Session("alpha beta\nsome beta here\n", "visual-star-search")

    session.type("wve*")

    assertEquals(Mode.NORMAL(), session.mode)
  }

  /**
   * `\V` is very-nomagic, so a selection full of regex characters searches for itself. Without it
   * `a.c` would match `abc` and this would land on the wrong line.
   */
  @Test
  fun `test the selection is searched for literally`() {
    val session = Session("abc\nxxx\na.c\n", "visual-star-search")

    session.type("jjv\$*")

    assertEquals(2, session.caretAt.line, "the only literal `a.c` is the line it started on")
  }

  /** It sets the search register, so `n` carries on from it. */
  @Test
  fun `test n continues the search afterwards`() {
    val session = Session("beta one\nbeta two\nbeta three\n", "visual-star-search")

    // `ve` selects `beta`, not `vee` - a second `e` would take `one` with it and there is only one
    // line matching the pair.
    session.type("ve*")
    session.type("n")

    assertEquals(2, session.caretAt.line)
  }

  // ---- signature -------------------------------------------------------------------------------

  /**
   * Setting a local mark draws it in the gutter, as a Vim sign in a group of its own. The signs are
   * the observable thing here: what the host is asked to paint is `Signs.placed`, and the decoration
   * that reaches VS Code is a picture of the letter.
   */
  @Test
  fun `test setting a mark places a sign for it`() {
    val session = Session("one\ntwo\nthree\n", "signature")

    session.type("jma")

    val placed = Signs.placed(group = "signature")
    assertEquals(1, placed.size)
    assertEquals(1, placed.single().line, "the mark is on the second line")
    assertEquals("a", Signs.definition(placed.single().name)?.text)
  }

  /** Two marks, two signs, each showing its own letter. */
  @Test
  fun `test each mark gets its own letter`() {
    val session = Session("one\ntwo\nthree\n", "signature")

    session.type("majmb")

    val letters = Signs.placed(group = "signature").mapNotNull { Signs.definition(it.name)?.text }
    assertEquals(listOf("a", "b"), letters.sorted())
  }

  /** Moving a mark moves its sign rather than leaving the old one behind. */
  @Test
  fun `test moving a mark moves its sign`() {
    val session = Session("one\ntwo\nthree\n", "signature")

    session.type("ma")
    session.type("jjma")

    val placed = Signs.placed(group = "signature")
    assertEquals(1, placed.size, "still one sign, not two")
    assertEquals(2, placed.single().line)
  }

  /** `delmarks` takes the sign with the mark. */
  @Test
  fun `test deleting a mark removes its sign`() {
    val session = Session("one\ntwo\nthree\n", "signature")
    session.type("jma")

    session.ex("delmarks a")

    assertEquals(emptyList(), Signs.placed(group = "signature"))
  }

  /**
   * Global marks are left alone. On IntelliJ they are IDE bookmarks with a gutter icon of their
   * own, and two icons for one mark is worse than none.
   */
  @Test
  fun `test an uppercase mark draws nothing`() {
    val session = Session("one\ntwo\nthree\n", "signature")

    session.type("jmA")

    assertEquals(emptyList(), Signs.placed(group = "signature"))
  }

  /**
   * A user's `:sign unplace *` is group-scoped and cannot sweep these away, which is what Vim 8
   * added sign groups for.
   */
  @Test
  fun `test a user's signs and these do not collide`() {
    val session = Session("one\ntwo\nthree\n", "signature")
    session.type("jma")

    session.ex("sign define mine text=>>")
    session.ex("sign place 99 line=1 name=mine file=/test/buffer.txt")
    session.ex("sign unplace *")

    assertEquals(1, Signs.placed(group = "signature").size, "the mark sign survived the user's sweep")
  }

  // ---- CamelCaseMotion -------------------------------------------------------------------------

  /**
   * The whole difference from `w`: an identifier is several words, and `w` treats it as one.
   *
   * The mappings are `<Plug>CamelCaseMotion_w` and friends, bound to `,w` only when
   * `g:camelcasemotion_key` is set - the extension deliberately installs no default keys - so the
   * test drives the `<Plug>` target, which is what a user's own mapping would reach.
   */
  @Test
  fun `test the camel motion stops inside an identifier`() {
    val session = Session("getUserName rest\n", "CamelCaseMotion")

    session.type("d")
    session.host.key(session.fake, "<Plug>CamelCaseMotion_w")

    assertEquals("UserName rest\n", session.content, "`w` would have taken the whole identifier")
  }

  @Test
  fun `test it treats snake case the same way`() {
    val session = Session("get_user_name rest\n", "CamelCaseMotion")

    session.type("d")
    session.host.key(session.fake, "<Plug>CamelCaseMotion_w")

    assertEquals("user_name rest\n", session.content)
  }

  // ---- mini-ai ---------------------------------------------------------------------------------

  /**
   * The difference from Vim's own `ci(`, and the reason people install this: Vim needs the caret
   * already inside the parentheses, and this searches forward for them.
   */
  @Test
  fun `test ci paren works from outside the parentheses`() {
    val session = Session("call(one)\n", "mini-ai")

    session.type("di(")

    assertEquals("call()\n", session.content)
  }

  @Test
  fun `test the around form takes the delimiters with it`() {
    val session = Session("call(one)\n", "mini-ai")

    session.type("da(")

    assertEquals("call\n", session.content)
  }

  @Test
  fun `test it finds quotes the same way`() {
    val session = Session("say \"hello\" now\n", "mini-ai")

    session.type("di\"")

    assertEquals("say \"\" now\n", session.content)
  }

  // ---- abolish -------------------------------------------------------------------------------------

  /**
   * `vim-abolish`, and the half people actually install it for: `crs` on `getUserName` gives
   * `get_user_name`, `crc` gives it back, without retyping the word.
   */
  @Test
  fun `test the coercions recase the word under the caret`() {
    val snake = Session("val getUserName = 1\n", "abolish")
    snake.type("wcrs")
    assertEquals("val get_user_name = 1\n", snake.content, "crs")

    val camel = Session("val get_user_name = 1\n", "abolish")
    camel.type("wcrc")
    assertEquals("val getUserName = 1\n", camel.content, "crc")

    val upper = Session("val getUserName = 1\n", "abolish")
    upper.type("wcru")
    assertEquals("val GET_USER_NAME = 1\n", upper.content, "cru")

    val kebab = Session("val getUserName = 1\n", "abolish")
    kebab.type("wcr-")
    assertEquals("val get-user-name = 1\n", kebab.content, "cr-")
  }

  /**
   * The `<Plug>` half is operator-pending, so a coercion takes a motion. That path goes through
   * `opfunc` and `g@`, which is `executeNormalWithoutMapping` - one of the functions that only
   * followed the extension into the engine because `VimExtensionFacade` moved first.
   */
  @Test
  fun `test a coercion takes a motion through opfunc`() {
    val session = Session("getUserName rest\n", "abolish")

    session.host.key(session.fake, "<Plug>(abolish-coerce-snake)")
    session.type("iw")

    assertEquals("get_user_name rest\n", session.content)
  }

  /**
   * `:Subvert` is the other half: a substitution that carries the case of what it replaced, so one
   * command fixes `child`, `Child` and `CHILD` at once where `:s` would need three.
   *
   * The space after the command name is not optional - abolish parses its arguments as everything
   * past the first space, so `:S/x/y/` is not a command it recognises. That is tpope's own
   * behaviour and the plugin's tests spell it the same way.
   */
  @Test
  fun `test Subvert replaces every case variant at once`() {
    val session = Session("child Child CHILD\n", "abolish")

    session.ex("Subvert /child/adult/g")

    assertEquals("adult Adult ADULT\n", session.content)
  }

  /** `:S` is the short form, and the same handler behind it. */
  @Test
  fun `test S is an alias for Subvert`() {
    val session = Session("child Child\n", "abolish")

    session.ex("S /child/adult/g")

    assertEquals("adult Adult\n", session.content)
  }

  /**
   * Brace alternatives, which is what separates `:S` from a case-insensitive `:s`: one command
   * takes the singular and the plural, in every case, to their own replacements.
   */
  @Test
  fun `test brace alternatives pair up`() {
    val session = Session("box Box BOX boxes Boxes BOXES\n", "abolish")

    session.ex("S /box{,es}/bag{,s}/g")

    assertEquals("bag Bag BAG bags Bags BAGS\n", session.content)
  }

  // ---- targets -----------------------------------------------------------------------------------

  /**
   * `targets.vim`, and the biggest of the ported extensions at 808 lines.
   *
   * The fixture and every expectation below are transcribed from the plugin's own
   * `VimTargetsPairTest`, which took them in turn from targets.vim's golden file `test/test1.ok`.
   * That is deliberate: the point of these is not to re-derive what targets.vim does - 73 tests in
   * `src/test` already pin that down - but to show the same source producing the same answers on
   * this host, where the caret, the document and the selection are VS Code's.
   */
  private fun targets(): Session {
    val session = Session("a ( b ) ( c ) ( ( x ) ) ( e ) ( f ) g\n", "targets")
    session.type("fx")
    return session
  }

  @Test
  fun `test the four pair modifiers`() {
    assertEquals("a ( b ) ( c ) ( () ) ( e ) ( f ) g\n", targets().also { it.type("di(") }.content, "i")
    assertEquals("a ( b ) ( c ) ( (  ) ) ( e ) ( f ) g\n", targets().also { it.type("dI(") }.content, "I")
    assertEquals("a ( b ) ( c ) (  ) ( e ) ( f ) g\n", targets().also { it.type("da(") }.content, "a")
    assertEquals("a ( b ) ( c ) ( ) ( e ) ( f ) g\n", targets().also { it.type("dA(") }.content, "A")
  }

  /** `n` and `l` are the half plain Vim has no spelling for: the *next* pair, and the *last*. */
  @Test
  fun `test the next and last qualifiers`() {
    assertEquals("a ( b ) ( c ) ( ( x ) ) () ( f ) g\n", targets().also { it.type("din(") }.content, "n")
    assertEquals("a ( b ) () ( ( x ) ) ( e ) ( f ) g\n", targets().also { it.type("dil(") }.content, "l")
  }

  @Test
  fun `test a count steps outward`() {
    assertEquals("a ( b ) ( c ) () ( e ) ( f ) g\n", targets().also { it.type("d2i(") }.content)
  }

  /** `b` is "any block", which here resolves to the paren the caret is inside. */
  @Test
  fun `test the any-block trigger`() {
    assertEquals("a ( b ) ( c ) ( () ) ( e ) ( f ) g\n", targets().also { it.type("dib") }.content)
  }

  /**
   * The seeking half, and the reason to install it: Vim's `di(` needs the caret already inside the
   * parentheses, and this looks along the line in both directions.
   */
  @Test
  fun `test it seeks forward and backward along the line`() {
    val forward = Session("a ( bbbbbbbb ) c\n", "targets")
    forward.type("di(")
    assertEquals("a () c\n", forward.content, "the caret starts before the pair")

    val backward = Session("a ( bbbbbbbb ) c\n", "targets")
    backward.type("\$di(")
    assertEquals("a () c\n", backward.content, "and after it")
  }

  /**
   * Re-issuing the object in visual mode grows the selection outward, which is why the extension is
   * a class holding the last target it produced rather than a set of free functions.
   */
  @Test
  fun `test re-issuing the object in visual mode grows the selection`() {
    val session = Session("( ( ( x ) ) )\n", "targets")
    session.type("fx")

    session.type("vibibd")

    assertEquals("( () )\n", session.content, "the second `ib` stepped out one level")
  }

  // ---- argtextobj ----------------------------------------------------------------------------------

  /**
   * `argtextobj.vim`: `ia` and `aa` for one argument of a call.
   *
   * The work is in what it does *not* split on - a comma inside a nested call, or inside a string -
   * which is why the fixture is the plugin's own, commas and quotes and all.
   */
  private fun call(): Session {
    val session = Session("function(int arg1,    char* arg2=\"a,b,c(d,e)\")\n", "argtextobj")
    session.type("f*")
    return session
  }

  @Test
  fun `test aa deletes the argument and its separator`() {
    val session = call()

    session.type("daa")

    assertEquals("function(int arg1)\n", session.content)
  }

  @Test
  fun `test ia leaves the separator behind`() {
    val session = call()

    session.type("dia")

    assertEquals("function(int arg1,    )\n", session.content)
  }

  /** The first argument, where the separator to take is the one *after* it. */
  @Test
  fun `test aa on the first argument takes the comma after it`() {
    val session = Session("function(int arg1, int arg2)\n", "argtextobj")
    session.type("fa")

    session.type("daa")

    assertEquals("function(int arg2)\n", session.content)
  }

  /**
   * A count takes that many arguments *along the list*, not outward through the nesting - so `d2ia`
   * from inside the inner call empties the inner call and leaves the outer one alone. Asserted
   * because "count" reads like "one level out" and does not mean that here.
   */
  @Test
  fun `test a count takes more arguments from the same list`() {
    val session = Session("outer(a, inner(b, c), d)\n", "argtextobj")
    session.type("fb")

    session.type("d2ia")

    assertEquals("outer(a, inner(), d)\n", session.content)
  }

  /** And the nesting is what keeps the inner comma out of the outer list's reckoning. */
  @Test
  fun `test a nested call is one argument of the outer list`() {
    val session = Session("outer(a, inner(b, c), d)\n", "argtextobj")
    session.type("fi")

    session.type("dia")

    assertEquals("outer(a, , d)\n", session.content)
  }

  /**
   * `g:argtextobj_pairs` widens what counts as an argument list, and a value it cannot parse has to
   * say so rather than fail silently. The message lives in the *engine* bundle now, having moved
   * out of the plugin's with the extension.
   */
  @Test
  fun `test a bad argtextobj_pairs setting reports itself`() {
    val session = Session("function(a, b)\n", "argtextobj")
    session.script("let g:argtextobj_pairs = 'unbalanced'")

    session.type("dia")

    assertEquals("function(a, b)\n", session.content, "nothing is deleted when the setting is unusable")
  }

  // ---- multiple-cursors ------------------------------------------------------------------------------

  /**
   * `vim-multiple-cursors`: `<C-n>` puts a caret on the next occurrence of the word under the
   * caret, and typing then changes all of them at once.
   *
   * The extension asks the editor for carets it does not have yet, which is the one thing here that
   * is not a text operation. `VimEditor.addCaret` and `removeCaret` have been engine API all along,
   * so what IntelliJ's `CaretModel` was really being asked for was a caret at a *visual* position -
   * a buffer position here, and the two differ only where something is folded.
   */
  @Test
  fun `test ctrl-n selects the word and then the next occurrence`() {
    val session = Session("foo bar foo\n", "multiple-cursors")

    session.host.key(session.fake, "<C-n>")
    assertEquals(1, session.host.editorFor(session.fake).carets().size, "the first selects the word under the caret")

    session.host.key(session.fake, "<C-n>")

    assertEquals(2, session.host.editorFor(session.fake).carets().size, "the second adds a caret on `foo`")
  }

  /** What the carets are for: one edit lands in every place at once. */
  @Test
  fun `test typing changes every occurrence`() {
    val session = Session("foo bar foo\n", "multiple-cursors")

    session.host.key(session.fake, "<C-n>")
    session.host.key(session.fake, "<C-n>")
    session.type("c")
    session.type("X")
    session.host.key(session.fake, "<Esc>")

    assertEquals("X bar X\n", session.content)
  }

  /** `<C-x>` moves the newest caret past this occurrence to the next one instead of adding to it. */
  @Test
  fun `test ctrl-x skips an occurrence`() {
    val session = Session("foo bar foo baz foo\n", "multiple-cursors")

    session.host.key(session.fake, "<C-n>")
    session.host.key(session.fake, "<C-x>")

    assertEquals(1, session.host.editorFor(session.fake).carets().size, "still one caret, moved on")
  }

  /** `<C-p>` takes the last caret back. */
  @Test
  fun `test ctrl-p removes the newest caret`() {
    val session = Session("foo bar foo\n", "multiple-cursors")
    session.host.key(session.fake, "<C-n>")
    session.host.key(session.fake, "<C-n>")
    assertEquals(2, session.host.editorFor(session.fake).carets().size)

    session.host.key(session.fake, "<C-p>")

    assertEquals(1, session.host.editorFor(session.fake).carets().size)
  }

  /**
   * The third `<C-n>`, which used to add nothing.
   *
   * The search continues from the cursor just added, and this host asks the primary one what it is
   * selecting. `VimEditor.addCaret` makes the new caret *not* primary - IntelliJ's `addCaret(pos,
   * true)` does the opposite - so the primary stayed on the first occurrence, the recorded occurrence
   * and the primary's selection disagreed, a fresh search started from the first occurrence, found
   * the second, saw it already selected and reported no more matches. Two cursors however many times
   * the key was pressed.
   *
   * `VimEditor.makePrimaryCaret` is the seam that fixes it. `VimCaret.isPrimary` is read-only, so
   * nothing in the engine could ask before.
   */
  @Test
  fun `test ctrl-n keeps adding cursors past the second`() {
    val session = Session("foo bar foo baz foo\n", "multiple-cursors")

    repeat(3) { session.host.key(session.fake, "<C-n>") }

    assertEquals(3, session.host.editorFor(session.fake).carets().size)
  }

  /** And the edit still lands in all three. */
  @Test
  fun `test typing changes all three occurrences`() {
    val session = Session("foo bar foo baz foo\n", "multiple-cursors")

    repeat(3) { session.host.key(session.fake, "<C-n>") }
    session.type("c")
    session.type("X")
    session.host.key(session.fake, "<Esc>")

    assertEquals("X bar X baz X\n", session.content)
  }

  /** `g<A-n>` - every occurrence at once, rather than one at a time. */
  @Test
  fun `test all occurrences can be selected at once`() {
    val session = Session("foo bar foo baz foo\n", "multiple-cursors")

    session.host.key(session.fake, "<Plug>AllWholeOccurrences")

    assertEquals(3, session.host.editorFor(session.fake).carets().size)
  }

  // ---- surround ------------------------------------------------------------------------------------

  /**
   * `vim-surround`, the last of the 26 that had to ask the user for something before it could act.
   *
   * `ys{motion}{char}` wraps, `cs{from}{to}` changes what wraps, `ds{char}` unwraps. The character
   * arrives through `readKeys`, and for `<`, `t`, `f` and `F` a whole name arrives the same way -
   * one prompt session, however many keys it takes, which is what stops a keystroke going missing
   * at a handover.
   */
  @Test
  fun `test ys wraps a motion`() {
    val session = Session("hello world\n", "surround")

    session.type("ysiw\"")

    assertEquals("\"hello\" world\n", session.content)
  }

  @Test
  fun `test yss wraps the line`() {
    val session = Session("hello world\n", "surround")

    session.type("yss)")

    assertEquals("(hello world)\n", session.content)
  }

  /** `cs` reads two characters, one after the other, in two separate sessions. */
  @Test
  fun `test cs changes what surrounds`() {
    val session = Session("\"hello\" world\n", "surround")

    session.type("cs\"'")

    assertEquals("'hello' world\n", session.content)
  }

  @Test
  fun `test ds removes what surrounds`() {
    val session = Session("\"hello\" world\n", "surround")

    session.type("ds\"")

    assertEquals("hello world\n", session.content)
  }

  /**
   * An opening bracket is the padded form, and deleting it takes the padding with it.
   *
   * `ds(` on `( a )` used to leave the spaces, because a delete has no new pair and the trim
   * lived only on the pair being inserted. vim-surround strips spaces and tabs from both ends.
   * `ds)` is the closing bracket and keeps them, and so does `dsb`, which is that closing alias.
   */
  @Test
  fun `test ds opening bracket trims inner spaces`() {
    assertEquals("fooa", surround("foo( a )", "fads("))
    assertEquals("fooa", surround("foo{ a }", "fads{"))
    assertEquals("fooa", surround("foo[ a ]", "fads["))
    assertEquals("fooa", surround("foo< a >", "fads<"))
    assertEquals("fooa", surround("foo(\ta\t)", "fads("))
  }

  @Test
  fun `test ds closing bracket keeps inner spaces`() {
    assertEquals("foo a ", surround("foo( a )", "fads)"))
    assertEquals("foo a ", surround("foo( a )", "fadsb"))
    assertEquals("foo a ", surround("foo< a >", "fadsa"))
  }

  /**
   * The same trim on a change. `)` asks for it, and so does naming the original pair by its
   * opening bracket: `cs({` on `( a )` is `{ a }`. `cs)}` lands on `}`, which trims, so the
   * padding goes. `cs){` names the closing bracket as the original and `{` as the new pair,
   * and `{` keeps what it finds, then adds a space of its own.
   *
   * A newline at the edge of the text is not padding. `String.trim` would flatten
   * `(\n\n  a\n)` to `(a)`. The line `a` sits on stays.
   */
  @Test
  fun `test cs trims spaces and keeps a blank line`() {
    assertEquals("(a)", surround("( a )", "facs()"))
    assertEquals("{ a }", surround("( a )", "facs({"))
    assertEquals("{a}", surround("( a )", "facs)}"))
    assertEquals("{  a  }", surround("( a )", "facs){"))
    assertEquals("(\n  a\n)", surround("(\n\n  a\n)", "facs()"))
  }

  /**
   * `ds(` on a call whose body is a block. The newline after `(` and the line the `)` sits on
   * already belong to the brackets. What is left in front of `{` is indent, and an opening
   * bracket takes that too, so the block joins the call. The lines inside keep their shape.
   */
  @Test
  fun `test ds opening bracket joins a block and keeps its lines`() {
    val before = "function someFnc() {}\nsomeFnc(\n  {\n    test: \"\"\n  }\n);"
    val after = "function someFnc() {}\nsomeFnc{\n    test: \"\"\n  }\n;"

    assertEquals(after, surround(before, "f{ds("))
  }

  /** The keys start with a motion that lands inside the pair. Each call is its own session. */
  private fun surround(text: String, keys: String): String {
    val session = Session(text, "surround")
    session.type(keys)
    return session.content
  }

  /** `S` in visual mode, which has to leave visual mode *after* the surround rather than before. */
  @Test
  fun `test S wraps a visual selection`() {
    val session = Session("hello world\n", "surround")

    session.type("veS)")

    assertEquals("(hello) world\n", session.content)
  }

  /**
   * `S` in a visual block surrounds every line, not only the primary caret.
   *
   * A downward block's primary is the last line. The lines are wrapped from the bottom up, and the
   * caret is left on the first character of the top line's surround.
   */
  @Test
  fun `test S wraps every line of a visual block`() {
    val session = Session("foo\nbar\nbaz\n", "surround")

    session.host.key(session.fake, "<C-V>")
    session.type("jjllS\"")

    assertEquals("\"foo\"\n\"bar\"\n\"baz\"\n", session.content)
    assertEquals(0, session.caret, "on the first quote")
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /** The same, over the columns the block covers rather than the whole line. */
  @Test
  fun `test S wraps the block's columns on each line`() {
    val session = Session("afoo b\nabar b\nabaz b\n", "surround")
    session.type("l")

    session.host.key(session.fake, "<C-V>")
    session.type("jjllS)")

    assertEquals("a(foo) b\na(bar) b\na(baz) b\n", session.content)
    assertEquals(1, session.caret, "on the opening parenthesis")
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /**
   * `u` after a block `S` restores the text and one caret.
   *
   * The edit is written while the editor still shows the block, so VS Code's undo puts those
   * selections back. Normal mode then kept a caret on every line, and `<Esc>` left them there.
   */
  @Test
  fun `test undo of a block surround leaves one caret`() {
    val fake = FakeEditor("foo\nbar\nbaz\n")
    val host = VimHost(runCommand = { command, _, onDone ->
      if (command == VsCodeCommands.UNDO) fake.undo()
      onDone(true)
    }).also { it.start() }
    KeyHandler.getInstance().fullReset(host.editorFor(fake))
    UndoStops.reset()
    injector.extensionLoader.enableExtension(
      ExtensionBean("surround", VsCodeExtensions.PLUGIN_ID, "init", ""),
    )

    host.key(fake, "<C-V>")
    "jjllS\"".forEach { host.type(fake, it.toString()) }
    host.type(fake, "u")

    val editor = host.editorFor(fake)
    assertEquals("foo\nbar\nbaz\n", fake.document.content)
    assertEquals(1, editor.carets().size, "undo must not leave a caret on every line of the block")
    assertEquals(0, editor.primaryCaret().offset, "on the first line of the change")
    assertEquals(Mode.NORMAL(), editor.mode)
    assertEquals(1, fake.selections.size)
  }

  /**
   * `:normal yss"` delivers the surround character as the next key of the command.
   *
   * `readKeys` takes it from that key, so `:normal` does not have to push its keys onto the key
   * stack the way a blocking `getChar` did.
   */
  @Test
  fun `test normal command surrounds each line of a range`() {
    val session = Session("foo\nbar\nbaz\n", "surround")

    session.ex("1,3normal yss\"")

    assertEquals("\"foo\"\n\"bar\"\n\"baz\"\n", session.content)
    assertEquals(12, session.caret, "on the last line's quote")
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /** `VG` then `:normal yss"` is the same command over the visual range. */
  @Test
  fun `test normal command surrounds each line of a visual selection`() {
    val session = Session("foo\nbar\nbaz\n", "surround")
    session.type("VG")

    session.ex("normal yss\"")

    assertEquals("\"foo\"\n\"bar\"\n\"baz\"\n", session.content)
    assertEquals(12, session.caret, "on the last line's quote")
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /**
   * A tag name, which is where the one-session rule earns its keep: `<`, `e`, `m` and `>` all reach
   * the same prompt. Reading the `<` and then opening a second prompt for the name loses a
   * keystroke - measured on the IntelliJ host, where `ysiw<em>` arrived as `<m>`.
   */
  @Test
  fun `test a tag name arrives whole`() {
    val session = Session("hello world\n", "surround")

    session.type("ysiw<em>")

    assertEquals("<em>hello</em> world\n", session.content)
  }

  /**
   * A tag is finished with Enter as well as with `>`.
   *
   * Enter's character is a newline, and the attributes are everything up to an optional `>`. Left
   * on the name it is wrapped into the tag, `<em\n>`, so the text has to be this and not merely
   * "a tag was inserted".
   */
  @Test
  fun `test a tag name is finished with enter`() {
    val session = Session("Hello World!", "surround")
    session.type("w")

    session.type("ysiwtem")
    session.host.key(session.fake, "<CR>")

    assertEquals("Hello <em>World</em>!", session.content)
  }

  /** The same, with attributes: everything after the name, up to Enter. */
  @Test
  fun `test a tag with attributes is finished with enter`() {
    val session = Session("Hello World!", "surround")
    session.type("w")

    session.type("ysiwtspan class=\"important\"")
    session.host.key(session.fake, "<CR>")

    assertEquals("Hello <span class=\"important\">World</span>!", session.content)
  }

  /** Visual `S` with a tag finished by Enter leaves visual mode once the surround has happened. */
  @Test
  fun `test a visual tag surround is finished with enter`() {
    val session = Session("<div><p>content</p></div>", "surround")
    session.type("fc")

    session.type("vt<Sti")
    session.host.key(session.fake, "<CR>")

    assertEquals("<div><p><i>content</i></p></div>", session.content)
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /**
   * Esc in the tag prompt leaves visual mode and does not move the caret.
   *
   * The caret stays on the active end of `vt<`, the `t` of `content`, rather than jumping back to
   * the selection start. That jump is what a surround that happened does, and a cancelled one must
   * not.
   */
  @Test
  fun `test escape in a visual tag prompt leaves the caret where the selection ended`() {
    val text = "<div><p>content</p></div>"
    val session = Session(text, "surround")
    session.type("fc")

    session.type("vt<Sti")
    session.host.key(session.fake, "<Esc>")

    assertEquals(text, session.content)
    assertEquals(Mode.NORMAL(), session.mode)
    assertEquals(text.indexOf("</p>") - 1, session.caret, "on the t of content, not the selection start")
  }

  /**
   * `t` then Enter, with no name, is not a pair.
   *
   * The prompt did finish, so this is not the Esc path. Visual mode is still left, nothing is
   * wrapped, and the caret is not pulled back to the selection start.
   */
  @Test
  fun `test a visual tag with no name is not a surround`() {
    val text = "<div><p>content</p></div>"
    val session = Session(text, "surround")
    session.type("fc")

    session.type("vt<St")
    session.host.key(session.fake, "<CR>")

    assertEquals(text, session.content)
    assertEquals(Mode.NORMAL(), session.mode)
    assertEquals(text.indexOf("</p>") - 1, session.caret, "on the t of content, not the selection start")
  }

  /** Esc before any surround character, while the selection is still up, leaves visual mode too. */
  @Test
  fun `test escape before the surround character leaves visual mode`() {
    val text = "<div><p>content</p></div>"
    val session = Session(text, "surround")
    session.type("fcvt<S")

    session.host.key(session.fake, "<Esc>")

    assertEquals(text, session.content)
    assertEquals(Mode.NORMAL(), session.mode)
    assertEquals(text.indexOf("</p>") - 1, session.caret, "on the t of content, not the selection start")
  }

  /** `f` takes a function name, up to Enter - which vim-surround has always wanted. */
  @Test
  fun `test f wraps in a function call`() {
    val session = Session("foo = bar\n", "surround")
    session.type("ww")

    session.type("ysiwfbaz")
    session.host.key(session.fake, "<CR>")

    assertEquals("foo = baz(bar)\n", session.content)
  }

  /** `<Esc>` at the prompt abandons it, and the key after it is the user's again. */
  @Test
  fun `test escape cancels a surround in progress`() {
    val session = Session("hello world\n", "surround")

    session.type("ysiw")
    session.host.key(session.fake, "<Esc>")
    session.type("x")

    assertEquals("ello world\n", session.content, "`x` deleted a character rather than being eaten")
  }

  /**
   * The same, once the tag prompt is open. `ysiw<` is not visual, so cancelling it must not do
   * anything but close the prompt: the next key is still the user's.
   */
  @Test
  fun `test escape during a tag name cancels a surround in progress`() {
    val session = Session("hello world\n", "surround")

    session.type("ysiw<")
    session.host.key(session.fake, "<Esc>")
    session.type("x")

    assertEquals("ello world\n", session.content, "`x` deleted a character rather than being eaten")
  }

  // ---- sneak ---------------------------------------------------------------------------------------

  /**
   * `vim-sneak`: `s{char}{char}` jumps to the next occurrence of two characters.
   *
   * The first extension here whose input does *not* arrive in the keystroke that asked for it. `s`
   * used to block on `injector.keyGroup.getChar` until a key came, which is a thing this host
   * cannot do at all - it answered `null` and the extension silently did nothing. The two
   * characters now come through the engine's modal input, so `s` returns and the jump happens two
   * keystrokes later. That is what these tests are really checking: that the keys find their way to
   * the interceptor and back.
   */
  @Test
  fun `test s jumps to the next pair of characters`() {
    val session = Session("some text text\n", "sneak")
    session.type("lll")

    session.type("sxt")

    assertEquals(7, session.caret, "the `xt` of the first `text`")
  }

  @Test
  fun `test S jumps backwards`() {
    val session = Session("some text text\n", "sneak")
    session.type("\$")

    session.type("Ste")

    assertEquals(10, session.caret, "the `te` of the second `text`, behind the caret")
  }

  /** `;` repeats the last sneak, which is why the pair is remembered rather than just used. */
  @Test
  fun `test semicolon repeats the last sneak`() {
    val session = Session("some text text\n", "sneak")
    session.type("lll")

    session.type("sxt")
    session.type(";")

    assertEquals(12, session.caret, "on to the second `xt`")
  }

  /** `,` repeats it the other way. */
  @Test
  fun `test comma repeats it in reverse`() {
    val session = Session("some text text\n", "sneak")
    session.type("lll")

    session.type("sxt")
    session.type(";")
    session.type(",")

    assertEquals(7, session.caret, "back to the first one")
  }

  /** Nothing found leaves the caret where it was, rather than moving it somewhere arbitrary. */
  @Test
  fun `test a pair that is not there does not move the caret`() {
    val session = Session("some text text\n", "sneak")
    session.type("lll")

    session.type("sqq")

    assertEquals(3, session.caret)
  }

  /** `<Esc>` at the prompt abandons the sneak, and the keys after it are the user's again. */
  @Test
  fun `test escape cancels a sneak in progress`() {
    val session = Session("some text text\n", "sneak")
    session.type("lll")

    session.type("s")
    session.host.key(session.fake, "<Esc>")
    session.type("x")

    assertEquals("som text text\n", session.content, "`x` deleted a character rather than being eaten")
  }

  @Test
  fun `test the pair it found is highlighted`() {
    val session = Session("some text text\n", "sneak")
    session.type("lll")

    session.type("sxt")

    assertEquals(1, session.fake.decorations.values.count { it.isNotEmpty() })
  }

  // ---- exchange ------------------------------------------------------------------------------------

  /**
   * `vim-exchange`: `cx{motion}` marks a region, `cx` over a second one swaps the two.
   *
   * The fixtures are the plugin's own `VimExchangeExtensionTest`. What this adds is that the mark
   * survives on a host where it is a decoration rather than an IntelliJ `RangeHighlighter`, and
   * that the state finds its way from one `cx` to the next without the editor user data IdeaVim
   * kept it in.
   */
  @Test
  fun `test cx swaps two words`() {
    val session = Session("The quick brown fox catch over\n", "exchange")
    session.type("ww")

    session.type("cxe")
    session.type("w")
    session.type("cxe")

    assertEquals("The quick fox brown catch over\n", session.content)
  }

  @Test
  fun `test it works right to left as well`() {
    val session = Session("The quick brown fox catch over\n", "exchange")
    session.type("www")

    session.type("cxe")
    session.type("b")
    session.type("cxe")

    assertEquals("The quick fox brown catch over\n", session.content)
  }

  /** `cxx` is the linewise form, and `.` repeats the second half of an exchange. */
  @Test
  fun `test cxx swaps two lines`() {
    val session = Session("one\ntwo\nthree\n", "exchange")

    session.type("cxx")
    session.type("j")
    session.type("cxx")

    assertEquals("two\none\nthree\n", session.content)
  }

  /** `X` in visual mode, which is the same operator over a selection. */
  @Test
  fun `test X exchanges a visual selection`() {
    val session = Session("The quick brown fox catch over\n", "exchange")
    session.type("ww")

    session.type("veX")
    session.type("w")
    session.type("veX")

    assertEquals("The quick fox brown catch over\n", session.content)
  }

  /**
   * The first `cx` marks and lights the region; the second swaps and takes the light off. That the
   * highlight goes is the half a leak would show up in, since nothing else removes it.
   */
  @Test
  fun `test the marked region is highlighted until the exchange happens`() {
    val session = Session("The quick brown fox catch over\n", "exchange")
    session.type("ww")

    session.type("cxe")
    assertEquals(1, session.fake.decorations.values.count { it.isNotEmpty() }, "the mark is showing")

    session.type("w")
    session.type("cxe")
    assertEquals(0, session.fake.decorations.values.count { it.isNotEmpty() }, "and gone once it happened")
  }

  /** `cxc` forgets a mark, which is the other way a pending exchange ends. */
  @Test
  fun `test cxc clears a pending exchange`() {
    val session = Session("The quick brown fox catch over\n", "exchange")
    session.type("ww")
    session.type("cxe")

    session.type("cxc")

    assertEquals(0, session.fake.decorations.values.count { it.isNotEmpty() })
    assertEquals("The quick brown fox catch over\n", session.content, "and the buffer is untouched")
  }

  // ---- textobj-indent ------------------------------------------------------------------------------

  /**
   * `vim-indent-object`, and the reason it exists: in a language whose blocks *are* indentation,
   * `dii` deletes the block without a parser knowing what a block is.
   *
   * The fixtures are the plugin's own `VimIndentObjectTest`, which is where the expectations come
   * from - what this file adds is that they hold on a host with VS Code's document and carets.
   */
  private fun indented(): Session {
    val session = Session("one\n  two\n  three\nfour\n", "textobj-indent")
    session.type("2G")
    return session
  }

  @Test
  fun `test ii is the indented block alone`() {
    val session = indented()

    session.type("dii")

    assertEquals("one\nfour\n", session.content)
  }

  /** `ai` takes the line that opened the block with it, which is what makes it "an" indent. */
  @Test
  fun `test ai takes the line above too`() {
    val session = indented()

    session.type("dai")

    assertEquals("four\n", session.content)
  }

  /** `aI` takes the line below as well, so a whole `if`/`end` pair goes at once. */
  @Test
  fun `test aI takes the lines above and below`() {
    val session = indented()

    session.type("daI")

    assertEquals("", session.content)
  }

  /** With no indentation anywhere, the block is the file - `dii` on flat text empties it. */
  @Test
  fun `test a file with no indentation is one block`() {
    val session = Session("one\ntwo\nthree\n", "textobj-indent")

    session.type("dii")

    assertEquals("", session.content)
  }

  // ---- textobj-user ----------------------------------------------------------------------------

  /**
   * Unlike every other extension here, this one installs no keys. It installs two Vimscript
   * functions, and the user's own `.vimrc` calls them to declare a text object - which is why the
   * tests are scripts rather than keystrokes.
   */
  @Test
  fun `test a vimrc can declare a text object of its own`() {
    val session = Session("due 2026-09-05 ok\n", "textobj-user")

    session.script(
      "call textobj#user#plugin('date', {'-': " +
        "{'pattern': '\\d\\{4}-\\d\\{2}-\\d\\{2}', 'select': ['ad', 'id']}})",
    )
    session.type("dad")

    assertEquals("due  ok\n", session.content)
  }

  /** Both keys the spec lists reach the same object; `select` is one pattern, so `i` and `a` agree. */
  @Test
  fun `test every key in the spec is mapped`() {
    val session = Session("due 2026-09-05 ok\n", "textobj-user")

    session.script(
      "call textobj#user#plugin('date', {'-': " +
        "{'pattern': '\\d\\{4}-\\d\\{2}-\\d\\{2}', 'select': ['ad', 'id']}})",
    )
    session.type("did")

    assertEquals("due  ok\n", session.content)
  }

  /**
   * A `[header, footer]` pair, which is the half `select` alone cannot express: `select-a` spans the
   * delimiters and `select-i` only what is between them.
   */
  @Test
  fun `test a header and footer pair gives an inner and an outer object`() {
    val session = Session("x BEGIN body END y\n", "textobj-user")
    val spec = "{'pattern': ['BEGIN', 'END'], 'select-a': 'ab', 'select-i': 'ib'}"

    session.script("call textobj#user#plugin('blk', {'-': $spec})")
    session.type("dib")

    assertEquals("x BEGINEND y\n", session.content)
  }

  @Test
  fun `test the outer form takes the delimiters with it`() {
    val session = Session("x BEGIN body END y\n", "textobj-user")
    val spec = "{'pattern': ['BEGIN', 'END'], 'select-a': 'ab', 'select-i': 'ib'}"

    session.script("call textobj#user#plugin('blk', {'-': $spec})")
    session.type("dab")

    assertEquals("x  y\n", session.content)
  }

  /**
   * The caret may sit on the closing delimiter. That pair still contains the caret, so the outer
   * object takes the delimiters with it.
   */
  @Test
  fun `test a pair is taken when the caret sits on its footer`() {
    val text = "prefix <<inner>> suffix\n"
    val session = Session(text, "textobj-user")
    val spec = "{'pattern': ['<<', '>>'], 'select-a': 'aA', 'select-i': 'iA'}"

    session.script("call textobj#user#plugin('braces', {'angle': $spec})")
    session.move(text.indexOf(">>") + 1)
    session.type("daA")

    assertEquals("prefix  suffix\n", session.content)
    assertEquals("prefix ".length, session.caret)
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /**
   * A header at or before the caret used to win even when its footer had already ended, so `daA`
   * on `<<first>> mid|dle <<second>>` deleted `<<first>>`. The pair ahead is the one that contains
   * the caret.
   */
  @Test
  fun `test a pair that has already ended is left for the one ahead`() {
    val text = "<<first>> middle <<second>> end\n"
    val session = Session(text, "textobj-user")
    val spec = "{'pattern': ['<<', '>>'], 'select-a': 'aA', 'select-i': 'iA'}"

    session.script("call textobj#user#plugin('braces', {'angle': $spec})")
    session.move(text.indexOf("dle"))
    session.type("daA")

    assertEquals("<<first>> middle  end\n", session.content)
    assertEquals("<<first>> middle ".length, session.caret)
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /**
   * The only pair is already finished. There is nothing ahead of the caret, so the operator
   * selects nothing.
   */
  @Test
  fun `test a finished pair with nothing ahead is not selected`() {
    val text = "<<first>> middle\n"
    val session = Session(text, "textobj-user")
    val spec = "{'pattern': ['<<', '>>'], 'select-a': 'aA', 'select-i': 'iA'}"

    session.script("call textobj#user#plugin('braces', {'angle': $spec})")
    session.move(text.indexOf("dle"))
    session.type("daA")

    assertEquals(text, session.content)
    assertEquals(text.indexOf("dle"), session.caret)
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /**
   * `endOffset` is exclusive. The character just after the footer is not part of the pair, and a
   * comparison that used `>=` would still delete it.
   */
  @Test
  fun `test a pair the caret has just left is not selected`() {
    val text = "<<first>> middle\n"
    val session = Session(text, "textobj-user")
    val spec = "{'pattern': ['<<', '>>'], 'select-a': 'aA', 'select-i': 'iA'}"

    session.script("call textobj#user#plugin('braces', {'angle': $spec})")
    val justAfter = text.indexOf(">>") + 2
    session.move(justAfter)
    session.type("daA")

    assertEquals(text, session.content)
    assertEquals(justAfter, session.caret)
    assertEquals(Mode.NORMAL(), session.mode)
  }

  /** `move-n` is a motion rather than a text object, so it is mapped in normal mode as well. */
  @Test
  fun `test a move spec gives a motion`() {
    val session = Session("aa 2026-09-05 bb 2027-01-01\n", "textobj-user")

    session.script(
      "call textobj#user#plugin('date', {'-': " +
        "{'pattern': '\\d\\{4}-\\d\\{2}-\\d\\{2}', 'move-n': ']d'}})",
    )
    session.type("]d")

    assertEquals(3, session.caret, "the start of the first date ahead of the caret")
  }

  /**
   * `textobj#user#map` adds keys to an object that already exists, by mapping them onto the same
   * `<Plug>` name - which is the reason the interface names exist at all.
   */
  @Test
  fun `test map adds another key to an object already declared`() {
    val session = Session("due 2026-09-05 ok\n", "textobj-user")

    session.script(
      "call textobj#user#plugin('date', {'-': " +
        "{'pattern': '\\d\\{4}-\\d\\{2}-\\d\\{2}', 'select': ['ad']}})",
    )
    session.script("call textobj#user#map('date', {'-': {'select': ['aD']}})")
    session.type("daD")

    assertEquals("due  ok\n", session.content)
  }

  /**
   * Disabling has to take the two functions with it, and the loader cannot do that by owner.
   *
   * The engine tracks mappings and listeners by owner and function handlers by name, so the whole
   * of `disableExtension` used to miss these: `textobj#user#plugin` stayed callable after
   * `textobj-user` was turned off. `VsCodeExtensions.TEARDOWN` is where an extension names what the
   * owner does not cover; IntelliJ reaches the same function through `VimExtension.dispose`.
   */
  @Test
  fun `test disabling it unregisters the functions too`() {
    Session("x\n", "textobj-user")
    assertTrue(injector.functionService.getBuiltInFunction("textobj#user#plugin") != null)

    injector.extensionLoader.disableExtension("textobj-user")

    assertTrue(
      injector.functionService.getBuiltInFunction("textobj#user#plugin") == null,
      "the function the extension registered should be gone with it",
    )
  }

  @Test
  fun `test yanking the whole buffer puts it in the register`() {
    val session = Session("one\ntwo\n", "textobj-entire")

    session.type("yae")
    session.type("Gp")

    assertEquals("one\ntwo\none\ntwo\n", session.content)
  }
}
