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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The running host, and the keys that arrive while it is waiting on VS Code.
 *
 * Undo is where the asynchronous half of this port stops being avoidable. Text edits could be
 * buffered because the engine writes and reads its own copy; `undo` cannot, because VS Code is the
 * one holding the history and the command that unwinds it resolves a promise. What a host can do is
 * refuse to pretend the next keystroke is independent of it, which is what these tests are about.
 */
class VimHostTest {

  /** A VS Code whose commands complete when a test says so, rather than immediately. */
  private class DeferredCommands {
    val dispatched: MutableList<String> = mutableListOf()
    private val callbacks: MutableList<(Boolean) -> Unit> = mutableListOf()

    /** Set to make VS Code reject every command, the way it does for one that does not exist. */
    var rejectEverything: Boolean = false

    /** What each command was given, for the one or two that take an argument. */
    val arguments: MutableList<Array<Any?>> = mutableListOf()

    /**
     * Runs as the command is asked for, before the keystroke flushes.
     *
     * That is when VS Code has moved the caret and has not yet answered the promise: the flush is
     * still to come, and it is the thing that can put the caret back. See
     * [test a mapped Ctrl-o leaves the caret where Go Back put it].
     */
    var onDispatch: ((String) -> Unit)? = null

    fun run(command: String, args: Array<Any?>, onDone: (Boolean) -> Unit) {
      dispatched += command
      arguments += args
      onDispatch?.invoke(command)
      callbacks += onDone
    }

    /** Run for every command as it lands, for a test that does not want to spell each one out. */
    var performOnComplete: ((String) -> Unit)? = null

    /** Lets the commands land, in the order they were asked for. */
    fun complete(perform: (String) -> Unit) {
      val commands = dispatched.toList()
      val waiting = callbacks.toList()
      dispatched.clear()
      arguments.clear()
      callbacks.clear()
      commands.forEach { performOnComplete?.invoke(it); perform(it) }
      waiting.forEach { it(!rejectEverything) }
    }
  }

  private class Session(text: String) {
    val fake = FakeEditor(text)
    val commands = DeferredCommands()
    val host = VimHost(runCommand = commands::run).also { it.start() }

    fun type(text: String) = text.forEach { host.type(fake, it.toString()) }
    fun key(notation: String) = host.key(fake, notation)
    val content: String get() = fake.document.content
  }

  @Test
  fun `test typing through the host reaches the document`() {
    val session = Session("")
    session.type("i")
    session.type("hello")
    session.key("<Esc>")

    assertEquals("hello", session.content)
  }

  @Test
  fun `test u asks VS Code to undo`() {
    val session = Session("abc")
    session.type("x")
    assertEquals("bc", session.content)

    session.type("u")

    assertEquals(listOf("undo"), session.commands.dispatched, "u should dispatch VS Code's undo")
  }

  @Test
  fun `test a count on u dispatches once per undo`() {
    val session = Session("abcdef")
    session.type("xxx")
    session.type("3")
    session.type("u")

    assertEquals(listOf("undo", "undo", "undo"), session.commands.dispatched)
  }

  /**
   * `u` undoes a Vim command, not a keystroke.
   *
   * This host writes to VS Code once per keystroke, and VS Code's default is an undo stop before
   * and after every edit an extension makes - so `ciwfoo<Esc>u` put back `fo`. The engine says
   * where an undoable unit begins, through `VimKeyBasedUndoService`; this host answered all three
   * of those with nothing. See [UndoStops]. 128 of IdeaVim's replayed fixtures said so.
   */
  @Test
  fun `test u undoes a whole change, not one keystroke of it`() {
    val session = Session("one two three")
    session.commands.performOnComplete = { session.fake.undo() }
    session.type("ciwfoo")
    session.key("<Esc>")
    assertEquals("foo two three", session.content)

    session.type("u")
    session.commands.complete { }

    assertEquals("one two three", session.content)
  }

  /** And an insert of its own is one unit too, however many characters were typed. */
  @Test
  fun `test u undoes a whole insert`() {
    val session = Session("")
    session.commands.performOnComplete = { session.fake.undo() }
    session.type("ihello world")
    session.key("<Esc>")
    assertEquals("hello world", session.content)

    session.type("u")
    session.commands.complete { }

    assertEquals("", session.content)
  }

  /** Two commands are two units: `u` walks back one at a time, not all the way. */
  @Test
  fun `test each command is its own undo step`() {
    val session = Session("abc")
    session.commands.performOnComplete = { session.fake.undo() }
    session.type("xx")
    assertEquals("c", session.content)

    session.type("u")
    session.commands.complete { }
    assertEquals("bc", session.content)

    session.type("u")
    session.commands.complete { }
    assertEquals("abc", session.content)
  }

  /**
   * `nmap <C-o> <Action>(Back)` walks the places the caret has been, and the flush at the end of
   * the key must not put it back where the key was pressed.
   */
  @Test
  fun `test a mapped Ctrl-o leaves the caret where it jumped`() {
    val session = Session("alpha\nbeta\ngamma")
    click(session.host, session.fake, 2, 0)
    click(session.host, session.fake, 0, 0)
    session.type(":nmap <C-o> <Action>(Back)")
    session.key("<CR>")
    session.commands.complete { }

    session.key("<C-O>")

    assertEquals(emptyList(), session.commands.dispatched, "Back is not VS Code's ten-line history")
    assertEquals(2, session.fake.selection.active.line)
    session.type("x")
    assertEquals("alpha\nbeta\namma", session.content, "the next key has to land where the jump left the caret")
  }

  /**
   * Two clicks four lines apart. VS Code's Go Back keeps neither as its own stop, so the second
   * `<C-o>` used to do nothing.
   */
  @Test
  fun `test a mapped Ctrl-o visits every click on the same file`() {
    val session = Session("one\ntwo\nthree\nfour\nfive\nsix\nseven\neight\nnine\nten\neleven")
    click(session.host, session.fake, 4, 2)
    click(session.host, session.fake, 0, 1)
    click(session.host, session.fake, 10, 3)
    session.type(":nmap <C-o> <Action>(Back)")
    session.key("<CR>")

    session.key("<C-O>")
    assertEquals(0 to 1, session.fake.selection.active.line to session.fake.selection.active.character)

    session.key("<C-O>")
    assertEquals(4 to 2, session.fake.selection.active.line to session.fake.selection.active.character)
  }

  /**
   * `#` then `<C-o>`. The search is a jump, and the window has to follow the caret back.
   *
   * The click before the search is an older place. Without the jump being stored, `<C-o>` returns
   * there and the window stays on the match, which is the caret the user cannot see.
   */
  @Test
  fun `test a mapped Ctrl-o after hash returns to where the search started`() {
    val lines = MutableList(50) { "" }
    lines[5] = "word"
    lines[40] = "word"
    val session = Session(lines.joinToString("\n"))
    session.fake.viewportHeight = 10
    session.fake.topLine = 35
    activeEditor = session.fake
    session.type(":nmap <C-o> <Action>(Back)")
    session.key("<CR>")
    click(session.host, session.fake, 0, 0)
    click(session.host, session.fake, 40, 2)

    session.key("#")

    assertEquals(5, session.fake.selection.active.line, "hash finds the earlier word")
    val onTheMatch = session.fake.visibleRanges.single()
    assertTrue(5 in onTheMatch.start.line..onTheMatch.end.line)

    session.key("<C-O>")

    assertEquals(40, session.fake.selection.active.line)
    assertEquals(2, session.fake.selection.active.character)
    val back = session.fake.visibleRanges.single()
    assertTrue(
      40 in back.start.line..back.end.line,
      "the window stayed on the match, ${back.start.line}..${back.end.line}",
    )
  }

  /**
   * A jump of a few lines lands inside the window, on a row the sticky header covers.
   *
   * Centring the previous place leaves the next one four lines higher and still on screen, so
   * nothing scrolls, and the caret is not readable until `zz`. `<C-i>` walks the same places
   * forward and owes the caret the same.
   */
  @Test
  fun `test a mapped Ctrl-o scrolls a caret out from under the top of the window`() {
    val session = Session(List(80) { "x" }.joinToString("\n"))
    session.fake.viewportHeight = 12
    activeEditor = session.fake
    session.type(":nmap <C-o> <Action>(Back)")
    session.key("<CR>")
    session.type(":nmap <C-i> <Action>(Forward)")
    session.key("<CR>")
    click(session.host, session.fake, 36, 0)
    click(session.host, session.fake, 40, 0)
    click(session.host, session.fake, 70, 0)

    session.key("<C-O>")
    assertEquals(40, session.fake.selection.active.line)

    session.key("<C-O>")
    assertEquals(36, session.fake.selection.active.line)
    val top = session.fake.visibleRanges.single().start.line
    assertTrue(36 - top >= 5, "the caret was ${36 - top} rows from the top, under the header")

    session.key("<C-I>")
    assertEquals(40, session.fake.selection.active.line)
    val forwardTop = session.fake.visibleRanges.single().start.line
    assertTrue(40 - forwardTop >= 5, "forward left the caret ${40 - forwardTop} rows from the top")
  }

  /** A click in another file is a place `<C-o>` can return to, at that column. */
  @Test
  fun `test a mapped Ctrl-o lands in another open file where the caret was`() {
    val here = FakeEditor("alpha\nbeta\ngamma", path = "/test/here.txt")
    val there = FakeEditor("one\ntwo\nthree\nfour", path = "/test/there.txt")
    val commands = DeferredCommands()
    val host = VimHost(runCommand = commands::run).also { it.start() }
    KeyHandler.getInstance().fullReset(host.editorFor(here))
    host.activeEditorChanged(there)
    click(host, there, 1, 1)
    host.activeEditorChanged(here)
    click(host, here, 0, 0)
    activeEditor = here
    mapBack(host, here, commands)

    host.key(here, "<C-O>")

    assertEquals(1, there.selection.active.line)
    assertEquals(1, there.selection.active.character)
    host.type(there, "x")
    assertEquals("one\nto\nthree\nfour", there.document.content)
    assertEquals("alpha\nbeta\ngamma", here.document.content)
  }

  /** A click in a file that was then closed is still a place `<C-o>` opens. */
  @Test
  fun `test a mapped Ctrl-o reopens a closed file where the caret was`() {
    val here = FakeEditor("alpha\nbeta\ngamma", path = "/test/here.txt")
    val there = FakeEditor("one\ntwo\nthree\nfour", path = "/test/there.txt")
    val commands = DeferredCommands()
    val host = VimHost(runCommand = commands::run).also { it.start() }
    KeyHandler.getInstance().fullReset(host.editorFor(here))
    host.activeEditorChanged(there)
    click(host, there, 1, 1)
    host.activeEditorChanged(here)
    click(host, here, 0, 0)
    there.document.isClosed = true
    host.forgetDocument(there.document)
    mapBack(host, here, commands)

    host.key(here, "<C-O>")

    assertEquals(VsCodeCommands.OPEN, commands.dispatched.single())
    val args = commands.arguments.single()
    assertEquals("file:///test/there.txt", (args[0] as Uri).toString())
    val selection = args[1].asDynamic().selection
    assertEquals(2, selection.startLineNumber)
    assertEquals(2, selection.startColumn)
  }

  /** The stub's `window.activeTextEditor`, which is what a keystroke and a reveal both consult. */
  private var activeEditor: TextEditor?
    get() = js("require('vscode').window").activeTextEditor as TextEditor?
    set(value) {
      js("require('vscode').window").activeTextEditor = value
    }

  private fun click(host: VimHost, editor: FakeEditor, line: Int, character: Int) {
    host.editorFor(editor)
    val at = Position(line, character)
    editor.selections = arrayOf(Selection(at, at))
    host.selectionChanged(editor, TextEditorSelectionChangeKind.Mouse)
  }

  private fun mapBack(host: VimHost, editor: FakeEditor, commands: DeferredCommands) {
    host.type(editor, ":nmap <C-o> <Action>(Back)")
    host.key(editor, "<CR>")
    commands.complete { }
  }

  @Test
  fun `test keys pressed while undo is in flight wait for it`() {
    // The race this exists to stop: `u` dispatches, VS Code has not undone yet, and `x` computes
    // against the text that is about to be replaced. Its edit would land first and the undo would
    // then wipe it out - or worse, undo the wrong thing.
    val session = Session("one two")
    session.type("dw")
    assertEquals("two", session.content)

    session.type("u")
    assertTrue(session.host.isWaitingOnHost, "the host should be waiting for VS Code's undo")

    session.type("x")
    assertEquals("two", session.content, "x must not run before the undo lands")

    session.commands.complete { session.fake.undo() }

    // Undo restored "one two", and only then did the waiting `x` run - on the text that was
    // actually there. Running it first would have deleted from "two" and the undo would then have
    // put back "two" wholesale, losing the keystroke and leaving different text.
    assertEquals("ne two", session.content)
    assertFalse(session.host.isWaitingOnHost)
  }

  @Test
  fun `test the buffer is re-read after VS Code changes the document`() {
    // Undo happens outside the buffer entirely, so an editor that kept reading its own copy would
    // compute every later command against text that no longer exists.
    val session = Session("one two")
    session.type("dw")
    assertEquals("two", session.content)

    session.type("u")
    session.commands.complete { session.fake.undo() }

    session.type("x")
    assertEquals("ne two", session.content, "x should apply to the restored text")
  }

  @Test
  fun `test an edit made outside Vim is picked up before the next command`() {
    val session = Session("abc")
    session.fake.document.content = "typed by the user"

    session.type("x")

    assertEquals("yped by the user", session.content)
  }

  @Test
  fun `test one document keeps one editor across VS Code editor objects`() {
    // VS Code hands out a new `TextEditor` for the same document when it is moved to a split. Two
    // Vim editors for one buffer would mean two modes and two sets of carets.
    val session = Session("abc")
    val first = session.host.editorFor(session.fake)
    val again = session.host.editorFor(session.fake)

    assertTrue(first === again, "the same VS Code editor should map to the same Vim editor")
  }

  @Test
  fun `test the mode is reported for the status bar`() {
    val session = Session("abc")
    assertEquals("NORMAL", session.host.modeName())

    session.type("i")
    assertEquals("INSERT", session.host.modeName())

    session.key("<Esc>")
    assertEquals("NORMAL", session.host.modeName())
  }

  // ---- The rest of what only VS Code can do: folds, definitions, windows, tabs.
  //
  // These reach the same runner undo does, and the point of each test is *which* command goes out.
  // Nothing here can check what VS Code then did with it - `executeCommand` reports nothing useful
  // and there is no real editor behind the stub - so the name is the contract.

  @Test
  fun `test zo asks VS Code to unfold`() {
    val session = Session("one\ntwo")
    session.type("zo")
    assertEquals(listOf("editor.unfold"), session.commands.dispatched)
  }

  @Test
  fun `test za asks VS Code to toggle the fold`() {
    val session = Session("one\ntwo")
    session.type("za")
    assertEquals(listOf("editor.toggleFold"), session.commands.dispatched)
  }

  @Test
  fun `test zR unfolds everything`() {
    val session = Session("one\ntwo")
    session.type("zR")
    assertEquals(listOf("editor.unfoldAll"), session.commands.dispatched)
  }

  @Test
  fun `test gd asks VS Code to reveal the definition`() {
    val session = Session("one two")
    session.type("gd")
    // The engine used to write `GotoDeclaration` into the action itself, which is IntelliJ's name
    // for it. It asks the host now, the way it already did for the folds.
    assertEquals(listOf("editor.action.revealDefinition"), session.commands.dispatched)
  }

  @Test
  fun `test C-W s splits the editor group downwards`() {
    val session = Session("one two")
    session.key("<C-W>")
    session.type("s")
    assertEquals(listOf("workbench.action.splitEditorDown"), session.commands.dispatched)
  }

  @Test
  fun `test C-W l moves to the group on the right`() {
    val session = Session("one two")
    session.key("<C-W>")
    session.type("l")
    assertEquals(listOf("workbench.action.focusRightGroup"), session.commands.dispatched)
  }

  @Test
  fun `test C-W k moves to the group above`() {
    val session = Session("one two")
    session.key("<C-W>")
    session.type("k")
    assertEquals(listOf("workbench.action.focusAboveGroup"), session.commands.dispatched)
  }

  @Test
  fun `test C-W o closes the other groups`() {
    val session = Session("one two")
    session.key("<C-W>")
    session.type("o")
    assertEquals(listOf("workbench.action.closeEditorsInOtherGroups"), session.commands.dispatched)
  }

  @Test
  fun `test gt goes to the next editor`() {
    val session = Session("one two")
    session.type("gt")
    assertEquals(listOf("workbench.action.nextEditor"), session.commands.dispatched)
  }

  @Test
  fun `test a count on gT steps back that many editors`() {
    val session = Session("one two")
    session.type("3gT")
    assertEquals(List(3) { "workbench.action.previousEditor" }, session.commands.dispatched)
  }

  // Waiting, and not waiting. The difference is whether the command can change the text.

  @Test
  fun `test changing tab does not hold the keyboard`() {
    val session = Session("one two")
    session.type("gt")
    assertFalse(session.host.isWaitingOnHost, "changing editor does not touch the buffer")
    session.type("x")
    assertEquals("ne two", session.content, "the key ran rather than queueing behind the command")
  }

  @Test
  fun `test folding does hold the keyboard`() {
    val session = Session("one two")
    session.type("zo")
    assertTrue(session.host.isWaitingOnHost, "a fold changes what visibleRanges says, so it waits")
  }

  /**
   * The hazard the rejection branch exists for.
   *
   * A VS Code command that does not exist rejects its promise rather than resolving it. A runner
   * that only listened for success would leave the count above zero and queue every later keystroke
   * behind a command that is never coming back - one typo in an `<Action>` mapping, and the
   * keyboard is gone until the window is reloaded.
   */
  @Test
  fun `test a command that VS Code rejects does not take the keyboard with it`() {
    val session = Session("one two")
    session.commands.rejectEverything = true
    session.type("zo")
    assertTrue(session.host.isWaitingOnHost)

    session.commands.complete { }
    assertFalse(session.host.isWaitingOnHost, "a rejected command has to release the queue too")

    session.type("x")
    assertEquals("ne two", session.content)
  }

  // ---- `:w`, `:q` and the rest of what lives behind a colon.
  //
  // These were the largest hole in the port and nothing had found them, because the inventory that
  // finds holes presses keys and every one of these is a name typed at a command line.

  @Test
  fun `test colon w asks VS Code to save`() {
    val session = Session("one two")
    session.type(":w")
    session.key("<CR>")
    assertEquals(listOf("workbench.action.files.save"), session.commands.dispatched)
  }

  // ---- `:command`, the last thing behind a colon that was not built.
  //
  // Reached by the ex sweep and fixed the way the digraph table was: the alias map and the
  // substitution that expands one are engine work, and the host only had to say so.

  @Test
  fun `test a command defined with colon command can then be run`() {
    val session = Session("one two")
    session.type(":command Save w")
    session.key("<CR>")
    session.type(":Save")
    session.key("<CR>")

    assertEquals(listOf("workbench.action.files.save"), session.commands.dispatched)
  }

  @Test
  fun `test colon comclear forgets the commands that were defined`() {
    val session = Session("one two")
    session.type(":command Save w")
    session.key("<CR>")
    session.type(":comclear")
    session.key("<CR>")
    session.type(":Save")
    session.key("<CR>")

    assertEquals(
      emptyList(),
      session.commands.dispatched,
      "the alias is gone, so `:Save` is an unknown command rather than a save",
    )
  }

  @Test
  fun `test colon q closes the editor`() {
    val session = Session("one two")
    session.type(":q")
    session.key("<CR>")
    assertEquals(listOf("workbench.action.closeActiveEditor"), session.commands.dispatched)
  }

  @Test
  fun `test colon wq saves and then closes`() {
    val session = Session("one two")
    session.type(":wq")
    session.key("<CR>")
    assertEquals(
      listOf("workbench.action.files.save", "workbench.action.closeActiveEditor"),
      session.commands.dispatched,
    )
  }

  @Test
  fun `test ZZ is colon wq by another name`() {
    val session = Session("one two")
    session.type("ZZ")
    assertEquals(
      listOf("workbench.action.files.save", "workbench.action.closeActiveEditor"),
      session.commands.dispatched,
    )
  }

  @Test
  fun `test ZQ closes without saving`() {
    val session = Session("one two")
    session.type("ZQ")
    assertEquals(listOf("workbench.action.closeActiveEditor"), session.commands.dispatched)
  }

  @Test
  fun `test colon bnext goes to the next editor`() {
    val session = Session("one two")
    session.type(":bn")
    session.key("<CR>")
    assertEquals(listOf("workbench.action.nextEditor"), session.commands.dispatched)
  }

  // ---- Which editor a key belongs to, when VS Code answers something a keystroke cannot use.
  //
  // Two ways it does that, and they pull in opposite directions. `window.activeTextEditor` flickers
  // to null and back whenever focus leaves the editor area, and is null at startup before a
  // restored editor has been focused - `Extension.kt` used to read it alone, and a key arriving in
  // one of those windows was handed to `default:type`, which inserts it. And it answers the Output
  // panel, which is a text editor, and which this host adopted as a buffer: the caret jumped there
  // and the keys went with it. `editorForKeystroke` is what is read instead. The handlers are
  // checked in the stub host, which is the only place `Extension.kt` runs; these are the invariants
  // it owes them.

  @Test
  fun `test the editor a key goes to survives VS Code answering null for the active one`() {
    val session = Session("one two")
    session.host.activeEditorChanged(session.fake)
    session.host.activeEditorChanged(null)

    assertEquals(
      session.fake,
      session.host.editorForKeystroke(null),
      "focus leaving the editor area and coming back must not lose where the keys go",
    )
  }

  @Test
  fun `test a key has somewhere to go as soon as one has been handled`() {
    val session = Session("one two")
    assertNull(session.host.editorForKeystroke(null), "nothing has been typed into yet")

    session.type("x")

    assertEquals(session.fake, session.host.editorForKeystroke(null))
  }

  /**
   * A key must not reach a buffer VS Code has closed, so the note goes with the document - and only
   * on a real close, which is the distinction `forgetDocument` is built on.
   */
  @Test
  fun `test the editor a key goes to is dropped with its document`() {
    val session = Session("one two")
    session.type("x")

    session.fake.document.isClosed = false
    session.host.forgetDocument(session.fake.document)
    assertEquals(session.fake, session.host.editorForKeystroke(null), "a language change is not a close")

    session.fake.document.isClosed = true
    session.host.forgetDocument(session.fake.document)
    assertNull(session.host.editorForKeystroke(null), "a closed document is nowhere to send a key")
  }

  /**
   * The Output panel is a text editor, and VS Code reports it active when it takes the keyboard.
   *
   * Adopting it is what put a Vim caret in the output window: registering an editor is what makes
   * the engine consider it focused, and from there every flush pushed a caret into the panel and
   * every key moved it. `gg` scrolled the panel to its top and `V` selected its first line - in a
   * document that was growing under the caret, because the trace is written there.
   */
  @Test
  fun `test the Output panel is not adopted as a buffer`() {
    val session = Session("one two")
    session.type("x")
    val panel = FakeEditor("Vimperor is running.", "/extension-output-vimperor", scheme = "output")

    assertEquals("the Output panel is not a buffer", session.host.activeEditorChanged(panel))
    assertTrue(
      session.host.describeState(panel).contains("no editor registered"),
      "the panel must not be registered with the engine: " + session.host.describeState(panel),
    )
    assertEquals(
      session.fake,
      session.host.editorForKeystroke(null),
      "the keys were going to the file and the panel does not take them",
    )
  }

  /**
   * And a key pressed while that panel has the keyboard is not Vim's to run.
   *
   * Null rather than the fallback to [VimHost.editorForKeystroke]'s remembered editor, which is the
   * one place that fallback would be wrong: VS Code really is saying which editor has the keyboard,
   * and driving a file the user cannot see is worse than doing nothing.
   */
  @Test
  fun `test a key pressed in the Output panel reaches no editor`() {
    val session = Session("one two")
    session.type("x")
    val panel = FakeEditor("Vimperor is running.", "/extension-output-vimperor", scheme = "output")

    assertNull(session.host.editorForKeystroke(panel))
  }

  /**
   * Saving waits, which is not obvious: it does not change the text by itself. Format-on-save does,
   * and a keystroke computed against the pre-format text would land on top of the formatting.
   */
  @Test
  fun `test saving holds the keyboard but closing does not`() {
    val save = Session("one two")
    save.type(":w")
    save.key("<CR>")
    assertTrue(save.host.isWaitingOnHost, "format-on-save can rewrite the document")

    val close = Session("one two")
    close.type(":q")
    close.key("<CR>")
    assertFalse(close.host.isWaitingOnHost, "closing an editor changes no text")
  }
}
