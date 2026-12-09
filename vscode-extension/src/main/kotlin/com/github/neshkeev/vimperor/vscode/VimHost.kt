/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.action.change.VimRedoBuffer
import com.maddyhome.idea.vim.action.change.insert.replaceTextPastedInReplaceMode
import com.maddyhome.idea.vim.action.engineCommandProvider
import com.github.neshkeev.vimperor.api.VimMatchHighlighter
import com.github.neshkeev.vimperor.sign.VimSignDisplay
import com.maddyhome.idea.vim.api.VimExternalOpener
import com.maddyhome.idea.vim.autocmd.AutoCmdEvent
import com.maddyhome.idea.vim.api.VimProcessGroup
import com.maddyhome.idea.vim.api.VimEditor
import com.maddyhome.idea.vim.api.VimOutputPanelService
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.key.KeySource
import com.maddyhome.idea.vim.key.MappingOwner
import com.maddyhome.idea.vim.state.mode.Mode
import com.maddyhome.idea.vim.state.mode.SelectionType
import com.maddyhome.idea.vim.common.ModeChangeListener
import com.maddyhome.idea.vim.helper.exitVisualMode
import com.maddyhome.idea.vim.key.noteCaretMoveInInsertSession
import com.maddyhome.idea.vim.key.resetAbbreviationSession
import kotlin.js.json

/**
 * The running extension: keys in, edits out.
 *
 * Everything up to here could be tested without VS Code ever existing. This is the part that has to
 * be plugged into a live editor - which key arrives how, which editor it belongs to, and when the
 * buffer is written back - and it is deliberately thin, because the engine already knows what to do
 * with a keystroke.
 */
class VimHost(
  private val sink: MessageSink = MessageSink.Discarding,
  /**
   * How a VS Code command is run. Injectable so that tests can drive the asynchronous path without
   * a real extension host - the default is the real thing.
   */
  private val runCommand: (String, Array<Any?>, (Boolean) -> Unit) -> Unit = ::executeVsCodeCommand,
  /** Where the `:` and `/` prompts are drawn. The status bar, in a real window. */
  commandLineDisplay: CommandLineDisplay = NoCommandLineDisplay,
  /** Where search matches are painted. Decorations, in a real window. */
  highlighter: Highlighter = Highlighter.None,
  /** Vim's `"+` register. In-memory unless a real one is supplied. */
  private val clipboard: SystemClipboard = SystemClipboard.InMemory(),
  /** Where `:registers` and `:marks` print. An output channel, in a real window. */
  outputPanel: VimOutputPanelService = DiscardingOutputPanel,
  /** How `:!` runs a shell command. Node's `spawnSync`, unless a test supplies something else. */
  processes: VimProcessGroup = NodeProcessGroup(),
  /** How `gx` opens a URL. The operating system's own handler, in a real window. */
  opener: VimExternalOpener = VsCodeExternalOpener(),
  /** Where `:match` is painted. Decorations, in a real window; a recorder, in a test. */
  matchHighlighter: VimMatchHighlighter = VsCodeMatchHighlighter(),
  /** Where `:sign` is drawn. Gutter icons and line decorations, in a real window. */
  signDisplay: VimSignDisplay = VsCodeSignDisplay(),
  /**
   * Where the functions and classes in a file are, for `am`, `aM`, `im` and `ac`.
   *
   * [DocumentSymbols.None] unless a real window supplies one, for the same reason the highlighter
   * and the clipboard default to nothing: a language server is not something a test has, and a
   * cache that asked a stub for symbols would only ever be told nothing, slowly.
   */
  private val symbols: DocumentSymbols = DocumentSymbols.None,
  /** How `q:`'s buffer is opened. See [VsCodeVirtualBuffers]; injectable for the same reason. */
  private val openVirtualBuffer: (String, (TextDocument) -> Unit) -> Unit = ::openUntitledDocument,
) : HostCommandRunner {

  private val vimInjector =
    VsCodeInjector(
      sink, this, commandLineDisplay, highlighter, clipboard, outputPanel, processes, opener, matchHighlighter,
      signDisplay, symbols, openVirtualBuffer, { alternateTextEditor() },
    )

  /**
   * Editors by buffer identity rather than by object.
   *
   * VS Code hands out a new `TextEditor` for the same document more often than is obvious - moving
   * a file to a split is enough - and keying by the object would give that document a second Vim
   * editor with its own mode and its own idea of where the carets are.
   */
  private val editors: MutableMap<String, VsCodeEditor> = mutableMapOf()

  fun start() {
    injector = vimInjector
    // Before anything can run a command: the engine reaches this through `injector.application`,
    // and without it every deferred continuation would run immediately - which is the answer for a
    // host whose edits are synchronous and the wrong one here. See [afterHostCatchesUp].
    SingleThreadedApplication.hostCatchUp = ::afterHostCatchesUp
    // Vim starts an abbreviation session fresh on every entry to Insert mode. IdeaVim registers the
    // same listener; only where the document's stamp comes from differs.
    vimInjector.listenersNotifier.modeChangeListeners.add(
      object : ModeChangeListener {
        override fun modeChanged(editor: VimEditor, oldMode: Mode) {
          val vsCode = editor as? VsCodeEditor ?: return
          if (oldMode !is Mode.INSERT && vsCode.mode is Mode.INSERT) {
            resetAbbreviationSession(vsCode, vsCode.documentStamp())
          }
        }
      },
    )
    // A host that has just started does not know whether the workbench is showing, so it assumes it
    // is. `HideAllWindows` is a toggle and its direction is a belief; the belief belongs to this
    // activation and nothing earlier. See [WorkbenchToggle].
    IdeaActionAliases.resetToggles()
    // The engine owns the builtin command trie but does not fill it. Without this the key handler
    // recognises nothing, and every keystroke is silently discarded.
    engineCommandProvider.getCommands().forEach { vimInjector.keyGroup.registerCommandAction(it) }
    // ...and the handful of Vim commands the engine leaves to its host. See [VsCodeCommandProvider].
    VsCodeCommandProvider.getCommands().forEach { vimInjector.keyGroup.registerCommandAction(it) }
    vimInjector.functionService.registerHandlers()
    // Before the `.ideavimrc` runs, because an option that is not registered yet is
    // `E518: Unknown option` rather than an option with no effect. Not from `VsCodeInjector`'s own
    // `init`, which is too early: `Options` is a Kotlin object that has not been initialised at
    // that point, and `addOption` on it goes to `undefined` - the same declaration-order rule that
    // `VsCodeEditor.pushedSelections` and the tutor's host both had to be moved for.
    VsCodeOptions.initialise()
    // After the options are declared and before the config runs: `set surround` is an option like
    // any other, and one that is not registered yet is `E518: Unknown option` rather than an option
    // with no effect.
    registerExtensionOptions()
    watchLineNumbers()
    // A new host is a new window, and the transient wraps this remembers belonged to the last one's
    // models. See [WordWrapSettingMapper].
    forgetWordWraps()
    // And the keys `.` would replay, for the same reason: `VimRedoBuffer` is an object, so it
    // outlives a host, and a new session has no last change.
    VimRedoBuffer.resetAll()
    // A composition belongs to the window that was composing it. See [ComposedText].
    composedText.forget()
  }

  /**
   * Runs the user's config, if there is one: `~/.vimperorrc` for choice, `~/.ideavimrc` otherwise.
   * [vimRcFilesToLoad] has the full order and the reason for it.
   *
   * After [start] and before any key, because the file is where mappings and options come from and
   * a key handled before it would use the defaults. Bracketed by `startInitVimRc`/`endInitVimRc`
   * so the option group can tell "the user set this in their config" from "the user set this
   * later" - `:set` reports the difference, and some options only take effect at startup.
   *
   * Returns the path that was run, or null if there was no file to run.
   */
  fun loadVimRc(editor: VimEditor, environment: (String) -> String? = ::environmentVariable): List<String> {
    val files = NodeFileSystem()
    val paths = vimRcFilesToLoad(files, environment)
    if (paths.isEmpty()) return emptyList()
    vimInjector.optionGroup.startInitVimRc()
    try {
      // Each inside its own `try`, which matters once there can be more than one: a `~/.vimrc` that
      // throws must not stop the `~/.vimperorrc` layered over it, and the reason is the one this
      // function already had - a user with a typo in one line still wants the other twenty.
      for (path in paths) {
        try {
          injector.vimscriptExecutor.executeFile(path, editor, fileIsIdeaVimRcConfig = true)
        } catch (e: Throwable) {
          sink.error("Vimperor: " + path + " could not be run: " + e.message)
        }
      }
    } finally {
      vimInjector.optionGroup.endInitVimRc()
    }
    // The config is where `'number'` and `'relativenumber'` are set, and it runs before any key is
    // pressed, so nothing else would apply them until one was.
    editors.values.forEach { applyEditorOptions(it) }
    return paths
  }

  /**
   * Runs the config again, after dropping what the last run of it mapped.
   *
   * IdeaVim's `reloadIdeaVimRc`, in this host's terms. The one line that is not just [loadVimRc] is
   * the one that matters: mappings made while the config was running are owned by
   * `MappingOwner.IdeaVim.InitScript`, and without removing them a reload *accumulates* - a `nmap`
   * whose right-hand side you changed would leave both, and the first one registered wins.
   *
   * **What a reload cannot do is revert an option**, and that is Vim's own behaviour rather than a
   * gap here: `:source` sets what the file says and says nothing about what it no longer says, so
   * deleting `set nonumber` from a config and reloading leaves the gutter empty. The dialog offers
   * a restart of the extension host for exactly that case - see [VimrcWatch].
   *
   * Against the editor on screen, or the fallback window when there is none, which is the same
   * choice startup makes for the same reason.
   */
  fun reloadVimRc(environment: (String) -> String? = ::environmentVariable): List<String> {
    injector.keyGroup.removeKeyMapping(MappingOwner.IdeaVim.InitScript)
    return loadVimRc(startupEditor(keyedEditor ?: window.activeTextEditor), environment)
  }

  /**
   * The editor a startup command runs against: the one on screen, or the fallback window.
   *
   * `onStartupFinished` fires before VS Code has focused a restored editor, so `activeTextEditor`
   * is often null at exactly the moment the `.ideavimrc` should be read - and a window opened on a
   * folder rather than a file has no editor at all. The fallback window exists for this: somewhere
   * for the engine to run a command when there is no window yet.
   */
  fun startupEditor(textEditor: TextEditor?): VimEditor =
    textEditor?.takeIf { isBuffer(it) }?.let { editorFor(it) } ?: vimInjector.fallbackWindow

  /**
   * Whether a `TextEditor` VS Code has handed over is a buffer this host may own, rather than one of
   * the workbench's own views wearing a text editor's clothes.
   *
   * **The Output panel is a text editor**, and `window.activeTextEditor` names it the moment that
   * panel takes the keyboard - scheme `output`, path `extension-output-<publisher>.<name>-#1-...`.
   * This host adopted it like any other file: [activeEditorChanged] handed it to [editorFor], which
   * registers an editor with the engine and so makes it the one the engine considers focused. From
   * then on every flush pushed a caret into it and every key moved that caret. Reported as the
   * caret jumping to the output window, and the trace of it is exact - `gg` scrolled the panel to
   * its top and `V` selected its first line, in a document that was growing under the caret because
   * the trace is written there.
   *
   * A key typed there is not Vim's at all, which is the other half: [editorForKeystroke] answers
   * null rather than falling back to the editor that *had* the keyboard, because driving a file the
   * user cannot see would be worse than doing nothing.
   *
   * It names the one scheme to refuse rather than listing the ones allowed, and that is deliberate:
   * everything else VS Code shows in a text editor is a buffer somebody navigates, the read-only
   * ones included - the `git:` side of a diff, `vscode-userdata:` settings, the untitled document
   * `q:` opens - and Vim's motions have to work in all of them.
   */
  private fun isBuffer(textEditor: TextEditor): Boolean =
    textEditor.document.uri.scheme != OUTPUT_SCHEME

  /** The Vim editor for [textEditor], created on first sight and reused after. */
  fun editorFor(textEditor: TextEditor): VsCodeEditor {
    val identity = identityOf(textEditor)
    val existing = editors[identity]
    if (existing != null && existing.nativeEditor === textEditor) {
      // Re-registering marks it as the one with focus, which is the point: whichever editor a key
      // was typed into is the one the user is looking at.
      vimInjector.register(existing)
      return existing
    }

    // Same document, different `TextEditor` object: the old wrapper points at an editor VS Code is
    // no longer using, so it is replaced rather than repaired. The carets are not replaced with it,
    // because they describe the document rather than the wrapper - see [adoptCaretsFrom] for what
    // reading them off the new editor instead did to a tab switch. Nor is the mode: it is not the
    // wrapper's to lose, since `VimEditorBase.mode` is `injector.vimState.mode`. This said the mode
    // went with the wrapper, and a probe replacing one mid-`Vjjj` showed Visual mode surviving.
    val editor = VsCodeEditor(textEditor)
    // The carets belong to the document, not to the wrapper. See [VsCodeEditor.adoptCaretsFrom].
    // Not while Go Back or Go Forward is landing. The `TextEditor` it just showed already carries
    // the place from the navigation history, and it is a different place from the caret this host
    // remembers: copying that one over and flushing it puts the user back where they last *left*
    // the file. A tab that had been closed has nothing remembered, and the same flush writes the
    // caret the new editor reported before VS Code restored the history position, which is the
    // start of the file.
    if (navigationPending == 0) existing?.let { editor.adoptCaretsFrom(it) }
    // ...and the window's height belongs to the window. See [VsCodeEditor.adoptViewportFrom].
    existing?.let { editor.adoptViewportFrom(it) }
    editors[identity] = editor
    // Registered before the old one is retired, not after. The new editor takes its window-local
    // options from whichever editor was active - and retiring the old one first made that the
    // fallback window, whose options are the defaults, so a replaced editor lost `'relativenumber'`
    // and everything else the config had set. Retiring it afterwards is safe: `unregister` only
    // moves the active editor if the one going away was it, and by then it is not.
    vimInjector.register(editor)
    existing?.let { vimInjector.unregister(it) }
    // A window-local option applies to a window that did not exist when it was set. `'number'` and
    // `'relativenumber'` come from the `.ideavimrc`, which runs once, and every editor opened after
    // it has to be told - the change listener only fires when the value changes.
    applyEditorOptions(editor)
    return editor
  }

  fun forget(textEditor: TextEditor) {
    forgetDocument(textEditor.document)
  }

  /**
   * `Alt+Z`, with what the `editorWordWrap` context key said before VS Code runs its own toggle.
   *
   * The one time this host can read the editor's real wrap - see [WordWrapSettingMapper] - so it is
   * taken as the truth rather than reconciled against what was believed.
   */
  fun wordWrapToggled(textEditor: TextEditor, wasWrapping: Boolean) {
    // Not the Output panel's, which `Alt+Z` reaches as readily as any editor - and `'wrap'` is not
    // a thing that panel has. See [isBuffer].
    if (!isBuffer(textEditor)) return
    wordWrapToggledByHand(editorFor(textEditor), wasWrapping)
  }

  /**
   * A document VS Code has closed, and the editor state that went with it.
   *
   * Nothing called `forget` until this existed, so the host kept every editor of every file opened
   * in the session. Memory is the least of it: every marker in a buffer is moved on every edit,
   * `'hlsearch'` paints every editor the engine knows about, and `getFocusedEditor` falls back to
   * the last one registered - which could be a file closed an hour ago.
   */
  /**
   * A document VS Code has finished with - or has merely changed the language of.
   *
   * **`onDidCloseTextDocument` means both**, which is not a subtlety: VS Code's own words are
   * "disposed **or** when the language id of a text document has been changed", and it detects the
   * language of an untitled buffer on its own. So typing Java into a new tab fires this, and every
   * line below used to run against a buffer that was open, in front of the user, and about to be
   * typed into again. The symptom was `:set syntax=sql` in a second tab turning the first one into
   * SQL: its buffer had been forgotten, so switching back re-initialised it from the global value,
   * which is exactly what `:set` had just written. `'wrap'` was being thrown away the same way.
   *
   * [TextDocument.isClosed] is what tells them apart, and it is exact rather than a heuristic: a
   * real close disposes the document data and drops it from the collection *before* firing, while a
   * language change fires the same object out and straight back in without disposing it.
   *
   * The symbols go either way, and only they: a file that is now Java has the symbols of whatever it
   * was before, which is the one thing a language change really does invalidate.
   */
  fun forgetDocument(document: TextDocument) {
    val identity = "${document.uri.scheme}://${document.uri.path}"
    symbols.forget(document)
    if (!document.isClosed) return

    // The transient wrap VS Code keeps is disposed with the model, so what this host remembers
    // about it has to go at the same moment - or a file reopened would be answered for out of a
    // memory of the last time it was open. See [WordWrapSettingMapper].
    forgetWordWrap(identity)
    // And what was local to the buffer, for the same reason: reopening a file is a new buffer in
    // Vim, and it takes its local options from the global values afresh.
    vimInjector.forgetBuffer(identity)
    editors.remove(identity)?.let { vimInjector.unregister(it) }
    if (lastActiveEditor?.document?.uri?.path == document.uri.path) lastActiveEditor = null
    if (keyedEditor?.document?.uri?.path == document.uri.path) keyedEditor = null
  }

  /** A document written to disk, which is Vim's `BufWritePost`. */
  fun documentSaved(document: TextDocument) {
    val identity = "${document.uri.scheme}://${document.uri.path}"
    fire(AutoCmdEvent.BufWritePost, editors[identity])
  }

  private fun identityOf(textEditor: TextEditor): String =
    "${textEditor.document.uri.scheme}://${textEditor.document.uri.path}"

  /**
   * A printable character, straight from VS Code's `type` command.
   *
   * [com.maddyhome.idea.vim.api.VimStringParser.stringToKeys] rather than `parseKeys`, because this
   * is text the user typed: `parseKeys` reads `<` as the start of a key notation, so typing a
   * less-than sign would begin a keystroke that never finishes.
   */
  fun type(textEditor: TextEditor, text: String, onDone: () -> Unit = {}) {
    handle(textEditor, injector.parser.stringToKeys(text), onDone)
  }

  /** A key named the way Vim names it - `<Esc>`, `<C-W>` - from a keybinding rather than typing. */
  fun key(textEditor: TextEditor, notation: String, onDone: () -> Unit = {}) {
    handle(textEditor, injector.parser.parseKeys(notation), onDone)
  }

  // ---- Dead keys and input methods.
  //
  // `type` is not the only core typing command - it is one of seven, registered by the same call in
  // the installed editor, and four of them *edit the document*. This host claimed `type` alone, so
  // a composition went straight past Vim into the buffer. See [ComposedText] for the whole of it.

  /** One composition at a time, and it belongs to the window rather than to an editor. */
  private val composedText = ComposedText()

  /** VS Code's `compositionStart`. */
  internal fun compositionStarted(): ComposedTextDecision =
    composedText.started(composedTextIsNotText())

  /** `replacePreviousChar` and `compositionType`, which carry the composition as it grows. */
  internal fun compositionUpdated(text: String, replacePrevious: Int): ComposedTextDecision =
    composedText.updated(text, replacePrevious, composedTextIsNotText())

  /** VS Code's `compositionEnd`, by which point the committed text has already been reported. */
  internal fun compositionEnded(): ComposedTextDecision = composedText.ended()

  /**
   * What to do with a `type` that arrived inside a composition, or null when there is no composition
   * and the character is ordinary typing.
   *
   * The `type` handler has to ask, because a composition's *first* update is routed to `type`: its
   * `replacePrevCharCnt` is zero and the view controller sends a zero count that way. Without this
   * the first composed character was run as a Vim command while the IME went on counting it, which
   * is what made the eventual `replacePreviousChar` delete text nobody had typed.
   *
   * Only a composition whose `compositionStart` this host saw counts. A leftover
   * `replacePreviousChar` after Visual `<Esc>` is kept out of the document when it is empty, and
   * is the typed keys when it carries them; the keys that follow it are ordinary typing, not more
   * of that composition.
   */
  internal fun typedDuringComposition(text: String): ComposedTextDecision? =
    if (!composedText.inProgress) null else compositionUpdated(text, 0)

  /**
   * Whether composed text is a command being typed rather than text, which is the one rule the port
   * turns on.
   *
   * Insert, Replace and Select are where composed text is meant to reach the document, and are
   * upstream's own list. The command line is this host's addition and is forced: its prompt is a
   * status bar item and cannot draw a composition, so the committed text is typed into it instead.
   */
  private fun composedTextIsNotText(): Boolean = when (injector.vimState.mode) {
    is Mode.INSERT, is Mode.REPLACE, is Mode.SELECT -> false
    else -> true
  }

  /**
   * Which workbench areas were showing when a key was pressed, as its `when` clause saw them.
   *
   * The only way an extension can learn this - VS Code keeps the three as context keys and answers
   * no API about them - and it arrives with a keystroke because a `when` clause is the one place
   * they can be read. `:action HideAllWindows` is what wants it. See [WorkbenchToggle].
   */
  internal fun layoutReported(visible: Set<WorkbenchArea>) {
    IdeaActionAliases.reportLayout(visible)
  }

  // ---- Autocommand events.
  //
  // What a host owes `:autocmd`: the registry is the engine's, and the events are VS Code's. Only
  // the ones VS Code actually reports are fired - there is no point inventing a `BufWritePre` this
  // host cannot see coming.

  /**
   * Whether an extension is switched on, for the `when` clauses in `package.json`.
   *
   * One extension needs this and the reason is worth recording, because it is the only place in the
   * port where a Vim setting has to reach VS Code's *manifest*. `NERDTree` maps keys that apply
   * inside the file tree, and a key pressed in the sidebar never reaches this extension - `type` is
   * the editor's command and the Explorer is not an editor. So those keys can only be declared
   * statically, in `package.json`, and the one thing that can still be decided at runtime is a
   * `when` clause. `vimperor.nerdtree` is that clause: without it, `set NERDTree` would have no
   * effect on the tree keys and - worse - `d` in the Explorer would delete a file for every user of
   * this extension, whether or not they asked for NERDTree.
   */
  fun isExtensionEnabled(name: String): Boolean =
    injector.extensionLoader.getEnabledExtensions().any { it.extensionName == name }

  /** The editor `BufLeave` will name, remembered because VS Code has stopped calling it active. */
  private var lastActiveEditor: TextEditor? = null

  /**
   * The editor a key belongs to when VS Code will not say which one that is.
   *
   * `window.activeTextEditor` is not an answer a keystroke can rely on, and this host had already
   * written that down twice without drawing the conclusion: [activeEditorChanged] exists partly
   * because "VS Code reports the active editor changing to null and back when focus goes to a panel
   * and returns", and [startupEditor] exists because it "is often null at exactly the moment the
   * `.ideavimrc` should be read". A key that arrives inside one of those windows found no editor -
   * and the `type` handler's answer to no editor was to hand the character to `default:type`, which
   * **inserts it**. So `0` pressed in Normal mode put a zero in the file instead of moving the
   * caret to the start of the line, and nothing said so: that fallback traced no line, which is why
   * the key is simply missing from the report it was found in.
   *
   * VS Code only runs `type` when a text editor has keyboard focus, so a null there is a stale
   * answer rather than a true one, and the last editor this host handled a key in is the editor
   * that still has the focus. Not [lastActiveEditor], which is a different fact - what `BufLeave`
   * will name, which has to go null when focus leaves the editor area, and which is the field the
   * flicker is *supposed* to move. Dropped with its document, because a key must not reach a buffer
   * VS Code has closed.
   */
  private var keyedEditor: TextEditor? = null

  /**
   * Which editor a keystroke belongs to, given whatever `window.activeTextEditor` answered.
   *
   * Three answers, not two. An editor that is a buffer is the answer outright. A **null** is a
   * stale answer rather than a true one - VS Code runs `type` only while a text editor has the
   * keyboard - so [keyedEditor], the editor this host last handled a key in, is the one that still
   * has it. And a **non-buffer** is a refusal: the Output panel has the keyboard, the key is not
   * Vim's, and falling back to [keyedEditor] there would drive a file off screen. See [isBuffer].
   *
   * Null before this host has seen any editor at all as well, which is the one case where handing
   * the key back to VS Code is right: there is no Vim state to interpret it with.
   */
  internal fun editorForKeystroke(active: TextEditor?): TextEditor? = when {
    active == null -> keyedEditor
    isBuffer(active) -> active
    else -> null
  }

  /**
   * Vim's alternate file, `#`: the buffer that was current before this one.
   *
   * The same fact `BufLeave` is fired from, kept one step longer. VS Code will not answer it -
   * `workbench.action.openPreviousRecentlyUsedEditorInGroup` goes there without saying where - so a
   * host that wants `"#p` or `:e #` has to keep the note itself.
   */
  private var alternateEditor: TextEditor? = null

  internal fun alternateTextEditor(): TextEditor? = alternateEditor

  /**
   * VS Code changed the active editor: `BufLeave` for the old one, `BufEnter` for the new.
   *
   * Returns what it did to the mode, for the trace, or null when it did nothing.
   */
  fun activeEditorChanged(editor: TextEditor?): String? {
    // The Output panel taking the keyboard is not a buffer change, and adopting it as one is what
    // put a Vim caret in the output window. Nothing here is touched: not `lastActiveEditor`, which
    // would make `#` name the panel and fire `BufLeave` for the file still on screen, and not
    // `keyedEditor`, which goes on naming the editor the keys were going to. See [isBuffer].
    if (editor != null && !isBuffer(editor)) return "the Output panel is not a buffer"
    val left = lastActiveEditor
    lastActiveEditor = editor
    // Only ever set, never cleared here: this is the editor a key is going to, and the null half of
    // the flicker below is exactly what it has to survive. See [keyedEditor].
    if (editor != null) keyedEditor = editor
    // Before `BufLeave`, so that an autocommand there runs in the mode the user is going to be in
    // rather than in a Visual mode that is about to end.
    val ended = editor != null && endVisualModeLeftBehind(identityOf(editor))
    if (left != null && left !== editor) {
      // Only on a real switch. VS Code reports the active editor changing to null and back when
      // focus goes to a panel and returns, and treating that as leaving a buffer would make `#`
      // the file you are already in.
      alternateEditor = left
      fire(AutoCmdEvent.BufLeave, editorFor(left))
    }
    if (editor != null) {
      // The file the user is now looking at is the one whose symbols will be asked for, and asking
      // now means the answer is there before the first key. A file opened and never edited is
      // otherwise asked about only when a text object declines once.
      symbols.refresh(editor.document)
      // A pending wrap is deliberately *not* delivered here, and that is the fix for the wrap
      // working backwards. The toggle cannot be aimed and the press is not waited for, so one sent
      // in answer to an activation executes after any switch already queued behind it - and toggles
      // whichever file the user has moved to. The ask waits for a key in the file instead, which is
      // the only proof of focus there is. See [keyboardProvedIn].
      fire(AutoCmdEvent.BufEnter, editorFor(editor))
      // A tab switch is a place `<C-o>` returns to, even when the caret in that file did not move.
      val shown = editors[identityOf(editor)]
      if (shown != null) {
        val at = shown.primaryCaret().getBufferPosition()
        caretHistory.record(CaretHistory.Place(shown.getPath(), at.line, at.column))
      }
    }
    return if (ended) "Visual mode ended in the editor left behind" else null
  }

  /**
   * Ends Visual or Select mode in an editor the user has left, as `<Esc>` would have there.
   *
   * The mode is global and the selection is not: `VimEditorBase.mode` is `injector.vimState.mode`,
   * while every editor has carets of its own. So switching tabs in Visual mode left the mode running
   * with its selection in an editor no key was going to. `j` in the next tab went on selecting
   * there, and back in the first one `<Esc>` found Normal mode and nothing to clear while its lines
   * stayed selected - and every flush pushed them again, so only a click could remove them. Vim ends
   * Visual mode when the cursor leaves the window, and IdeaVim does it for a switch of editor in
   * `MotionGroup.fileEditorManagerSelectionChangedCallback`.
   *
   * Which editor was left is read off where the selection is, not off which editor was active before,
   * because neither of VS Code's reports is reliable about that. It passes through no active editor
   * when focus crosses a panel, and a click in another editor's text is reported as a selection change
   * that can come before the switch. [arrivedAt] is a document rather than a `TextEditor`: the carets
   * belong to the document, so a tab shown again, or the same file in a split, is where the selection
   * still is - see [VsCodeEditor.adoptCaretsFrom].
   *
   * Every Visual mode has a selection to find, even `v` in an empty document: VS Code is shown an
   * empty one there, and the engine's caret still counts as selecting.
   *
   * Through `exitVisualMode`, the same way `<Esc>` leaves, so `'<` and `'>` are set in the editor left
   * behind and `gv` there brings the selection back.
   *
   * A command line opened from Visual mode - `V`, `jj`, `:` - is closed first, which is IdeaVim's rule
   * too. Leaving it open ended nothing: the mode was Command-line rather than Visual, and closing the
   * prompt later puts back the mode it was opened from, so `<Esc>` in the next tab brought Visual mode
   * back with its selection still in the editor left behind.
   */
  private fun endVisualModeLeftBehind(arrivedAt: String): Boolean {
    val before = injector.vimState.mode
    val commandLineOverVisual = before is Mode.CMD_LINE && before.isVisualPending
    if (before !is Mode.VISUAL && before !is Mode.SELECT && !commandLineOverVisual) return false
    val leftBehind = editors.filter { (identity, editor) ->
      identity != arrivedAt && editor.nativeCarets().any { it.hasSelection() }
    }.values
    if (leftBehind.isEmpty()) return false
    if (commandLineOverVisual) {
      injector.commandLine.getActiveCommandLine()?.close(refocusOwningEditor = false, resetCaret = false)
    }
    val mode = injector.vimState.mode
    for (editor in leftBehind) {
      if (mode is Mode.SELECT) editor.exitSelectModeNative(false) else editor.exitVisualMode()
      // What `KeyHandler` was holding - a count, an operator's first key - was typed for Visual mode
      // in that editor, and IdeaVim resets it for the same reason.
      KeyHandler.getInstance().reset(editor)
      // VS Code is not told about a selection the engine dropped until something flushes, and no key
      // is going to that editor.
      editor.flush()
    }
    return true
  }

  /**
   * The document changed, however it changed - this host's own edit, another extension's, a
   * formatter, an undo.
   *
   * Only the symbol cache cares. The buffer keeps itself in step through [DocumentBuffer] and does
   * not need telling, which is why nothing was listening for this before.
   */
  fun documentChanged(document: TextDocument) {
    symbols.refresh(document)
  }

  /** The window gained or lost focus, which is Vim's `FocusGained` and `FocusLost`. */
  fun windowFocusChanged(focused: Boolean) {
    val event = if (focused) AutoCmdEvent.FocusGained else AutoCmdEvent.FocusLost
    fire(event, lastActiveEditor?.let { editorFor(it) })
  }

  /**
   * Runs the autocommands for an event, and writes out whatever they changed.
   *
   * The flush is not optional and is easy to forget: an autocommand is a Vim command like any
   * other, and every other route into the engine here ends in one - this is a second door into the
   * same room. Without it `:autocmd BufEnter * :normal ix` edits the engine's buffer and VS Code
   * never hears about it.
   */
  private fun fire(event: AutoCmdEvent, editor: VsCodeEditor?) {
    injector.autoCmd.handleEvent(event, editor?.getPath(), editor)
    // A flush now would write the caret this host still has. Go Back has either just put a
    // different one on screen, or has not restored it yet; either way the write lands on top of
    // the place the user is going to. The command's own completion reads the editor once that
    // place is there. See [adoptWhereNavigationLanded].
    if (navigationPending == 0) editor?.flush()
  }

  /** What the engine asked to have replayed. See `SingleThreadedApplication.postKey`. */
  private fun postedKeys(): List<com.maddyhome.idea.vim.key.VimKeyStroke> =
    (injector.application as? PostingApplication)?.takePostedKeys() ?: emptyList()

  /**
   * Internal rather than private so the fixture replay can feed it parsed strokes.
   *
   * The replay used to drive `KeyHandler` itself, which meant everything this method does around a
   * keystroke - the flush after each one, the queue that holds keys behind a host command, the
   * per-key hooks - was outside the corpus. A fixture that turned on one of them could not pass and
   * could not be seen to fail for the right reason.
   */
  internal fun handle(
    textEditor: TextEditor,
    keys: List<com.maddyhome.idea.vim.key.VimKeyStroke>,
    onDone: () -> Unit = {},
  ) {
    if (pending > 0 || clipboardReads > 0) {
      // A VS Code command the engine asked for has not finished, or a paste is still reading the
      // clipboard. Running these keys now would compute them against text that is about to change,
      // and that change would then land on top - so they wait, in order, rather than racing it.
      queued += { handle(textEditor, keys, onDone) }
      return
    }

    val editor = editorFor(textEditor)
    // Where the next key goes if VS Code has stopped answering which editor is active. A key
    // arriving here is proof that this editor has the keyboard, whatever `activeTextEditor` says a
    // moment later. See [keyedEditor].
    keyedEditor = textEditor
    // And the proof that this editor has the keyboard *now*, which is what aims the word-wrap
    // toggle. Separate from `keyedEditor` because that is also set by an activation.
    keyboardProvedIn = identityOf(textEditor)
    // A key is a user action later than anything this host asked the cursor to do, so the record of
    // having asked has stopped being evidence and started being a trap: it answers for a position,
    // and an ask left lying about silences the user's own move to that column. See
    // [VsCodeEditor.cursorMovesAsked], and the stub host, which is where that was caught.
    editors.values.forEach { it.forgetCursorMovesAsked() }
    // Someone else may have edited the document since the last command - the user with a mouse, a
    // formatter, a language server. The engine reads the buffer, so it has to be told first.
    if (editor.buffer.syncIfDocumentMoved()) editor.syncCaretsFromEditor()

    drain(editor, keys.toMutableList(), mutableListOf(), clipboardReady = false, onDone)
  }

  /**
   * Whether [stroke] is about to put from the system clipboard.
   *
   * `p` and `P`, in Normal and Visual, when the register they will read is `*` or `+`. With
   * `'clipboard'` containing `unnamed` or `unnamedplus` that register is the default one, so a plain
   * `p` is a clipboard read. The read has to be current: `yy` and then `Cmd+C` leaves the yanked
   * line in the mirror and the copied text on the system clipboard, and the window never lost focus
   * so nothing else refreshed the mirror.
   *
   * A character `f` is waiting for, and a register name, are the letter `p` without being a put.
   * An explicit `"a` is a register the clipboard has nothing to do with.
   */
  private fun putWillReadTheClipboard(stroke: com.maddyhome.idea.vim.key.VimKeyStroke): Boolean {
    if (stroke.modifiers != 0 || stroke.onKeyRelease) return false
    if (stroke.keyChar != 'p' && stroke.keyChar != 'P') return false
    val mode = injector.vimState.mode
    if (mode !is Mode.NORMAL && mode !is Mode.VISUAL) return false
    val builder = KeyHandler.getInstance().keyHandlerState.commandBuilder
    if (builder.isRegisterPending || builder.isAwaitingCharacterBasedArgument()) return false
    val register = builder.registerSnapshot ?: injector.registerGroup.currentRegister
    return injector.registerGroup.isSystemClipboard(register)
  }

  /**
   * Handles [typed] and [posted], refreshing the clipboard before a put that will read it.
   *
   * [clipboardReady] is set for the continuation that runs once that refresh has landed, so the put
   * it was waiting on is handled instead of starting the read again.
   *
   * [onDone] runs when these keys have been handled. A paste waits out a promise, and the trace is
   * written from there: writing it when the key arrives would describe the editor before the text
   * was inserted.
   */
  private fun drain(
    editor: VsCodeEditor,
    typed: MutableList<com.maddyhome.idea.vim.key.VimKeyStroke>,
    posted: MutableList<com.maddyhome.idea.vim.key.VimKeyStroke>,
    clipboardReady: Boolean,
    onDone: () -> Unit,
  ) {
    val handler = KeyHandler.getInstance()
    val state = handler.keyHandlerState
    var ready = clipboardReady
    // Two queues rather than one, because the two kinds of key are not interchangeable. What the
    // user pressed goes through `handleUserKey`, which reports it to a `VimKeyTypedListener` -
    // `keylog`, and Vim's `-w {scriptout}`. What the engine posted for itself did not come from a
    // keyboard: `<C-V>065x` ends its literal on the `x`, which the engine hands back to be handled
    // next. `KeySource` cannot tell them apart; both are TYPED as far as the command machinery goes.
    while (posted.isNotEmpty() || typed.isNotEmpty()) {
      val fromUser = posted.isEmpty()
      val stroke = if (fromUser) typed.removeAt(0) else posted.removeAt(0)
      if (!ready && putWillReadTheClipboard(stroke)) {
        if (fromUser) typed.add(0, stroke) else posted.add(0, stroke)
        clipboardReads++
        clipboard.refresh {
          clipboardReads--
          try {
            // A click during the read is a caret the paste has to land on.
            if (editor.buffer.syncIfDocumentMoved()) editor.syncCaretsFromEditor()
            drain(editor, typed, posted, clipboardReady = true, onDone)
          } catch (e: Throwable) {
            sink.error("Vimperor: pasting from the clipboard failed - " + (e.message ?: e::class.simpleName))
            onDone()
            releaseQueuedKeys()
          }
        }
        return
      }
      ready = false
      val caretBefore = editor.primaryCaret().offset
      val placeBefore = editor.primaryCaret().getBufferPosition()
      // Identity, not equality. Saving a jump from a place already at the end of the list removes
      // that jump and appends a new one that compares equal, so a second `#` from the same line
      // would look like a list that had not changed.
      val jumpBefore = injector.jumpService.getJumps(editor.projectId).lastOrNull()
      if (fromUser) {
        handler.handleUserKey(editor, stroke, VsCodeExecutionContext, state)
      } else {
        handler.handleKey(editor, stroke, KeySource.TYPED, VsCodeExecutionContext, state)
      }
      // Vim's `arrow_used`: an abbreviation does not expand once the caret has been moved during
      // this insert by something that was not an edit. IdeaVim hears about that from IntelliJ's
      // caret listener; this host has none, so the keystroke loop is where a caret move is visible.
      //
      // On a move only, which is what a caret listener would fire on. `noteCaretMoveInInsertSession`
      // decides which kind of move it was by whether the document changed with it, so calling it
      // when nothing moved would report a pure caret move on every keystroke.
      val caretAfter = editor.primaryCaret().offset
      if (editor.mode is Mode.INSERT && caretAfter != caretBefore) {
        noteCaretMoveInInsertSession(editor, editor.documentStamp())
      }
      // And Vim's `CursorMoved`, which is the same comparison asked by anything that is not an
      // insert session - `clever-f` ends a search on it. Vim checks the cursor against its last
      // known position when it gets back to its main loop rather than hooking whatever moved it,
      // which is what this is; see `VimCaretMovedListener`.
      if (caretAfter != caretBefore) {
        injector.listenersNotifier.notifyCaretMoved(editor, caretBefore, caretAfter)
      }
      // `#` saves where the caret was and then moves it. The selection that comes back is this
      // host's own push, so it is not a click and was never stored — `<C-o>` stepped past the
      // search to whatever click was older. A jump is the place. `j` does not save one.
      val jumpAfter = injector.jumpService.getJumps(editor.projectId).lastOrNull()
      if (!caretHistory.applying && jumpAfter !== jumpBefore) {
        val placeAfter = editor.primaryCaret().getBufferPosition()
        if (placeBefore.line != placeAfter.line || placeBefore.column != placeAfter.column) {
          caretHistory.record(CaretHistory.Place(editor.getPath(), placeBefore.line, placeBefore.column))
          caretHistory.record(CaretHistory.Place(editor.getPath(), placeAfter.line, placeAfter.column))
        }
      }
      // A key the engine asked to have handled after this one. Ahead of anything still untyped,
      // because Vim replays it immediately.
      posted.addAll(0, postedKeys())
    }
    finishKeystroke(editor)
    onDone()
    releaseQueuedKeys()
  }

  /** Writes the keystroke out, including an edit a command-line window made to another buffer. */
  private fun finishKeystroke(editor: VsCodeEditor) {
    editor.flush { applied ->
      if (!applied) {
        // The document moved between the command running and its edit landing, so what the engine
        // computed was against text that is no longer there. Saying so beats writing over it.
        sink.error("Vimperor: the document changed while a command was running, so it was not applied.")
      }
    }
    // A keystroke normally edits the editor it was typed into, and exactly one does not: `<CR>` in
    // the command-line window runs its line against the editor `q:` was opened from. Flushing only
    // the editor the key went to left that edit in the buffer and never on screen - `:s` from `q:`
    // appeared to do nothing.
    //
    // Every other flush here is a comparison and nothing else: `DocumentBuffer.flush` returns at
    // once when the text is already what it last wrote, which it is for every editor a keystroke
    // did not touch.
    for (other in editors.values) {
      if (other !== editor) other.flush()
    }
    // Vim owns the gutter and the language mode, so the host writes them whenever Vim's answer
    // has changed - which the option listeners alone cannot guarantee. See [watchLineNumbers].
    applyEditorOptions(editor)
  }

  // ---- Commands that only VS Code can run.
  //
  // Undo is the first of these and the reason the queue exists. VS Code's `undo` is a command, it
  // resolves a promise, and there is no way to ask what it did - so the engine's `u` cannot be
  // answered from what the host knows now. What it *can* do is stop pretending the next keystroke
  // is independent of it.

  private var pending: Int = 0

  /** A paste is reading the clipboard. Keys typed while it does wait, the same way [pending] holds them. */
  private var clipboardReads: Int = 0

  private val queued: MutableList<() -> Unit> = mutableListOf()

  /** Whether a host command is in flight, so keys are waiting rather than running. */
  val isWaitingOnHost: Boolean get() = pending > 0

  /**
   * Runs a VS Code command, and holds the user's keys until it lands if it might change the text.
   *
   * [waitForIt] is the whole of the decision. Undo, redo and reformatting rewrite the document
   * behind the engine's back, so anything typed before they land would be computed against text
   * that is about to be replaced - those wait. Folding, splitting a window, changing tab, jumping
   * to a definition change what is on screen and not what is in the buffer, and holding the
   * keyboard for them would only make the editor feel slow.
   *
   * The failure branch matters more than it looks. A command that does not exist rejects rather
   * than resolving - one typo in an `<Action>` mapping - and a waiter that only listened for
   * success would leave `pending` above zero and every later keystroke queued behind a command
   * that is never coming back.
   */
  override fun run(command: String, arguments: Array<Any?>, waitForIt: Boolean, afterwards: () -> Unit) {
    // `<C-o>` and `<C-i>` are mapped to these. VS Code's own Go Back drops a place that is within
    // ten lines of the one before it, so the second press on one file does nothing. The places
    // the caret was actually at are [caretHistory].
    if (command == GO_BACK) {
      goBack()
      return
    }
    if (command == GO_FORWARD) {
      goForward()
      return
    }
    val navigating = isNavigation(command)
    if (!waitForIt) {
      if (navigating) navigationPending++
      runCommand(command, arguments) { succeeded ->
        if (!succeeded) sink.error("Vimperor: VS Code has no command '$command'.")
        if (navigating) {
          adoptWhereNavigationLanded()
          navigationPending--
        }
      }
      return
    }
    pending++
    if (navigating) navigationPending++
    // Held until the re-read below, not run here: at this point the buffer still holds the text
    // from before the command, and the whole reason a caller wants this hook is to place a caret
    // in the text the command produced.
    landed += afterwards
    runCommand(command, arguments) { succeeded ->
      if (!succeeded) sink.error("Vimperor: VS Code has no command '$command'.")
      // Before the flag drops, so the editor Go Back opened is read rather than repaired from the
      // caret this host remembered. And before the re-read below, which flushes what it synced.
      if (navigating) adoptWhereNavigationLanded()
      pending--
      if (navigating) navigationPending--
      if (pending == 0) hostCommandsFinished()
    }
  }

  /**
   * Go Back and Go Forward, `workbench.action.navigateBack` and `navigateForward`.
   *
   * `<C-o>` and `<C-i>` are mapped to them. Both walk VS Code's own navigation history, which
   * crosses every editor the user has been to and reopens one whose tab has since been closed.
   * The caret they restore is not the caret this host last had in that file.
   */
  private fun isNavigation(command: String): Boolean = command == GO_BACK || command == GO_FORWARD

  /** How many of those commands are in flight. A tab switch while one is has to leave the caret alone. */
  private var navigationPending: Int = 0

  /** Every place the caret has been. `<C-o>` and `<C-i>` walk this, not VS Code's ten-line history. */
  private val caretHistory = CaretHistory()

  /**
   * Takes the editor and caret Go Back or Go Forward just showed.
   *
   * The active-editor event arrives first, and the `TextEditor` it carries does not have the
   * history position yet — the same order a plain tab switch has, where believing that report
   * writes the wrong caret. By the time the command's promise resolves, the position is on the
   * editor. Reading it here is what makes `<C-o>` land there, in whichever file it was, open or
   * just reopened.
   */
  private fun adoptWhereNavigationLanded() {
    val active = window.activeTextEditor ?: return
    if (!isBuffer(active)) return
    val editor = editorFor(active)
    editor.syncCaretsFromEditor()
    keyedEditor = active
  }

  private fun goBack() = caretHistory.back()?.let { show(it) }

  private fun goForward() = caretHistory.forward()?.let { show(it) }

  /**
   * Puts [place] on screen and makes it the caret the engine will flush.
   *
   * An editor that is already open is moved directly: asking VS Code to open it again reports the
   * editor at column 0 before the position arrives, and that report was being kept. A file whose
   * tab has been closed is opened at the position, which is the option `vscode.open` takes.
   */
  private fun show(place: CaretHistory.Place) {
    caretHistory.applying = true
    try {
      val open = editors.values.firstOrNull { it.getPath() == place.identity }
      if (open != null) {
        val at = Position(place.line, place.character)
        open.nativeEditor.selections = arrayOf(Selection(at, at))
        open.syncCaretsFromEditor()
        // Assigning the selection does not scroll. A far jump is a hundred lines from the window
        // `#` left behind, and a near one can sit on a row the sticky header covers. Either way
        // the caret is not readable until the view moves. The editor the key was typed in is the
        // one `editorScroll` will move. Another open file is shown by `showTextDocument` below,
        // and a scroll here would move the file still on screen.
        val focused = window.activeTextEditor ?: keyedEditor
        if (focused === open.nativeEditor) {
          open.scrollHistoryPlaceIntoView()
        }
        keyedEditor = open.nativeEditor
        if (window.activeTextEditor !== open.nativeEditor) {
          window.showTextDocument(open.nativeEditor.document)
        }
      } else {
        val selection = json(
          "startLineNumber" to place.line + 1,
          "startColumn" to place.character + 1,
          "endLineNumber" to place.line + 1,
          "endColumn" to place.character + 1,
        )
        runCommand(VsCodeCommands.OPEN, arrayOf(UriFactory.parse(place.identity), json("selection" to selection))) {}
      }
    } finally {
      caretHistory.applying = false
    }
  }

  /**
   * Runs commands once VS Code has finished rearranging the workbench.
   *
   * Not [afterHostCatchesUp], which waits for the commands *this host* dispatched: the thing being
   * waited for here is work VS Code started on its own account and does not await either - the
   * `async openViewContainer` that focuses a panel being shown. Its promise is not ours to hold, so
   * there is nothing to chain onto and no event that reports it. A delay is the only lever.
   *
   * Three frames, which is long enough for a view to be created and laid out and short enough that
   * a focus taken back after it reads as the key doing one thing. It is the one number in this that
   * is a guess rather than a reading, and it is deliberately the only one: whether the editor is
   * focused twice is decided in [WorkbenchToggle], where a test can see it.
   */
  override fun runAfterTheWorkbenchSettles(ids: List<String>) {
    injector.application.schedule(WORKBENCH_SETTLE_MILLIS) { ids.forEach { run(it) } }
  }

  /** What to do once the document is back in step - see [run]. */
  private val landed: MutableList<() -> Unit> = mutableListOf()

  /**
   * `VimApplication.runAfterHostCatchesUp`: engine work that must not start until the commands in
   * flight have landed and the buffer has been re-read.
   *
   * This is [landed] with the command left out. [run]'s hook belongs to one command and is written
   * next to the call that dispatched it; this belongs to a caller that dispatched a command through
   * some other route - `normal("u")`, an `<Action>` mapping - and knows only that it has to wait.
   * They share the list because they want the same moment.
   *
   * Nothing pending means nothing to wait for, and then it has to run *now* rather than at the next
   * opportunity: the caller is inside a keystroke, and deferring it would put its work after work
   * that was written to follow it.
   */
  private fun afterHostCatchesUp(action: () -> Unit) {
    if (pending == 0) action() else landed += action
  }

  /**
   * A number that changes whenever the text does, which is all the abbreviation session wants.
   *
   * The buffer's revision and not `document.version`. VS Code's version moves when the *document*
   * is written, which this host does once per keystroke at [VsCodeEditor.flush] - after the key has
   * been handled. Read during the keystroke it still describes the text as it was, so every typed
   * character looked like a caret that had moved without an edit, and `foo` invalidated its own
   * abbreviation before the space arrived.
   */
  private fun VsCodeEditor.documentStamp(): Long = buffer.revision.toLong()

  private fun hostCommandsFinished() {
    // The command changed the document, and it changed it without going through the buffer - so
    // every editor has to be re-read before anything else looks at one.
    for (editor in editors.values) {
      // The command has read whatever selection it was handed, so carets may be pushed again.
      editor.selectionHandedToHostCommand = false
      val documentMoved = editor.buffer.syncIfDocumentMoved()
      // The carets are re-read whether or not a character changed, because a command can move them
      // without editing anything - and `u` is the case that matters. `ibeautiful <C-U><Esc>u` puts
      // back a document identical to the one it started from and a *caret* that is not: VS Code
      // restores the position the undo entry was opened at. Reading only when the text moved left
      // the engine's caret where `<Esc>` had put it, and the next flush wrote that back over the
      // one VS Code had just restored.
      //
      // Free when nothing moved: `syncCaretsFromEditor` compares against what this host last
      // pushed and returns at once when they agree.
      editor.syncCaretsFromEditor()
      if (documentMoved) {
        // The document is a different length now, and what VS Code last said about the viewport
        // describes the old one. Everything derived from it - where the view is, how tall it looks
        // - has to be dropped rather than reasoned from.
        editor.viewportChangedUnderneath()
      }
      // A command may leave its own selection behind - the formatter does - and the engine is not
      // in visual mode by the time it lands.
      editor.dropSelectionLeftByCommand()
    }
    // After the re-read and before the held keys: a caret placed here is what the user sees, and a
    // queued keystroke has to act on it rather than on where the caret was left by the command.
    val after = landed.toList()
    landed.clear()
    after.forEach { it() }
    // A hook that moved a caret - which is what every one of them is for - has to reach VS Code.
    // Nothing else will: the keystroke that asked for the command flushed long before this.
    if (after.isNotEmpty()) editors.values.forEach { it.flush() }

    releaseQueuedKeys()
  }

  /**
   * Runs the keys that arrived while a host command or a clipboard read was in flight.
   *
   * Either one still outstanding keeps them: a paste that has not read the clipboard yet, and a
   * command that has not rewritten the document yet, are the same kind of wait.
   */
  private fun releaseQueuedKeys() {
    if (pending > 0 || clipboardReads > 0) return
    val waiting = queued.toList()
    queued.clear()
    waiting.forEach { it() }
  }

  /**
   * Takes VS Code's selections as the carets, which is what happens when the user clicks, drags, or
   * moves the cursor with a chord this extension has not claimed.
   *
   * Only when nothing of this host's can account for the report. What VS Code offers is `kind`, and
   * it is weaker than it looks: it names the keyboard, the mouse and the API and leaves everything
   * else unattributed, so the engine cannot ask "did the user do this" - only "did I". The checks
   * below are that question asked three ways: an edit of this host's in flight, a reveal of this
   * host's, and an echo of what it pushed.
   *
   * Returns what it made of the event, for the trace. This is the one way the mode can change
   * without a key - a click in Visual mode ends it - so when a selection is reported as dropped
   * between two keys, this line is the only record of why.
   */
  fun selectionChanged(textEditor: TextEditor, kind: Int?): String {
    val editor = editors[identityOf(textEditor)] ?: return "ignored, no editor registered"
    if (editor.nativeEditor !== textEditor) return "ignored, a stale editor"
    // Undo and a reformat move the caret while they rewrite the document, and that report is not
    // where the caret belongs - the re-read when the command lands is. Go Back is the opposite.
    // Its selection *is* the place, it arrives while the command is still in flight, and dropping
    // it leaves the engine on the caret the user just left. The next flush then paints that caret,
    // or the (0, 0) a newly shown editor reports before the history position is applied, over the
    // place Go Back already put on screen.
    if (pending > 0 && navigationPending == 0) return "ignored, a command is still landing"
    // A change VS Code did not attribute to anybody, which is **not the same thing as one this host
    // made**. That is what this read until now - "an edit moving its own caret, or an extension
    // writing `TextEditor.selections`, and both of those are this host's own writing coming back" -
    // and it is half the truth. `TextEditorSelectionChangeKind` has a value for the keyboard, for
    // the mouse and for the API, and **none for a cursor command**: `cursorWordLeft` sets the source
    // to `moveWordCommand`, which VS Code maps to nothing at all. So every caret move the user made
    // with a chord this extension does not claim - `Alt+Left` and `Alt+Right` on macOS, `Cmd+Left`
    // and `Cmd+Right`, anything another extension binds - was dropped, and the engine went on
    // believing the caret was where it had last pushed it. Reported as a typed character landing at
    // the end of the line: three `Alt+Left` presses, ignored, and then the insert went to the stale
    // offset and took the caret with it.
    //
    // So the two cases that really are this host's own writing are named instead, and each is
    // something the host *did* rather than something VS Code says:
    if (kind == null) {
      // An edit of this host's, with VS Code moving the cursor to keep it with the text. This is the
      // report that made `O` open a line above and leave the caret below it, and it is the one the
      // engine must not read: the caret it carries is where the text went, not where Vim wants it,
      // and the push that says so is still in flight. See [DocumentBuffer.writing] for why the
      // window is exact.
      if (editor.buffer.writing) return "ignored, this host's own edit is moving the carets with the text"
      // A reveal of this host's, which moves the cursor one column along and back because that is the
      // only way to ask VS Code for the reveal a click gets. Adopting the step would be more than
      // cosmetic: a caret adopted from the window takes the window's column as the one `j` and `k`
      // aim for, so `$` followed by `j` would stop following the longest line.
      if (editor.cursorMoveWasAskedFor()) return "ignored, a reveal this host asked for"
    }
    // And not while a command line is open, whatever the window says moved it. The caret in the
    // buffer belongs to the incsearch preview then - borrowed to show where the match is, and put
    // back by `IncsearchPreview.restoreCaret` when the prompt closes - so there is no user caret
    // here to adopt. Vim's command line owns the cursor outright; a click is not a thing that can
    // happen to Vim's.
    //
    // Measured from a trace of `V` `:` `s/-`: the preview pushed a collapsed caret at column 8 and
    // the window reported one back at column 7 **attributed to the keyboard**, so it was not the
    // echo the check below catches. The engine followed to 7 and pushed 7, which the window can
    // report again. Worse, a report carrying a *non-empty* selection reaches
    // `followSelectionIntoMode` and `KeyHandler.reset` twenty lines down, which closes the prompt -
    // and then the next key typed is not the prompt's. That is the failure the echo check was
    // written for, half cured: it only recognises a report of what this host pushed, and this one
    // was a report of something else.
    if (injector.commandLine.getActiveCommandLine() != null) return "ignored, a command line is open"
    // And not the host's own push, whatever `kind` says. A real window attributed one to the user:
    // the incsearch preview's selection, pushed while `:` was open, came back as a change the user
    // made, and following it into Visual mode reset the key handler and closed the prompt under the
    // next key. `syncCaretsFromEditor` recognises its own echo; what it adopted is the only thing
    // that can say the user did something.
    val before = editor.primaryCaret().getBufferPosition()
    val caretBefore = editor.primaryCaret().offset
    if (!editor.syncCaretsFromEditor()) return "echo of what was pushed"
    // Where the caret was, then where the click or the command put it. Both, because the first
    // visit has to be able to come back to the place it left. A move this host is making to follow
    // `<C-o>` is already in the list.
    val after = editor.primaryCaret().getBufferPosition()
    if (before.line != after.line || before.column != after.column) {
      caretHistory.record(CaretHistory.Place(editor.getPath(), before.line, before.column))
      caretHistory.record(CaretHistory.Place(editor.getPath(), after.line, after.column))
    }
    // The second door a cursor move comes through, and the one a keystroke cannot see: a click or a
    // drag. Reported here rather than from the engine for the reason on `VimCaretMovedListener` -
    // what moved the caret is not the question, only that it is somewhere else now.
    val caretAfter = editor.primaryCaret().offset
    if (caretAfter != caretBefore) {
      injector.listenersNotifier.notifyCaretMoved(editor, caretBefore, caretAfter)
    }
    // A click in another editor's text, in Visual mode. VS Code may report it before it reports that
    // editor as active, and following the collapsed selection into Normal mode below would then leave
    // the other editor's selection on screen with nothing able to clear it.
    val endedElsewhere = endVisualModeLeftBehind(identityOf(textEditor))
    if (endedElsewhere) {
      // Dragging there is selecting there, and the mode follows that into Visual as it would anyway.
      if (editor.followSelectionIntoMode()) {
        KeyHandler.getInstance().reset(editor)
        return "adopted, Visual mode ended in the editor left behind, and the mode followed it to ${modeName()}"
      }
      return "adopted, and Visual mode ended in the editor left behind"
    }
    if (editor.followSelectionIntoMode()) {
      // The mode changed without a key causing it, and `KeyHandler` is holding state that assumed
      // the old one - a partial command, a pending count. Entering visual mode behind its back and
      // then pressing `d` makes it try to go operator-pending *from* visual, which the engine
      // rejects outright.
      KeyHandler.getInstance().reset(editor)
      return "adopted, and the mode followed it to ${modeName()}"
    }
    return "adopted"
  }

  /**
   * Re-reads the system clipboard, which is worth doing whenever it may have changed elsewhere.
   *
   * The window regaining focus is the moment that matters: a user copying in a browser and coming
   * back is the case `"+p` has to get right, and by the time they press the key the answer has
   * arrived.
   */
  fun refreshClipboard() {
    clipboard.refresh()
  }

  /**
   * What VS Code answered when asked what commands it has, for `:action` and `:actionlist`.
   *
   * Asked once, at activation, because `commands.getCommands` returns a promise and both of those
   * have to answer during a keystroke. See [VsCodeActionExecutor].
   */
  fun rememberActions(ids: Collection<String>) = vimInjector.rememberActions(ids)

  /**
   * The chords bound to those commands, for `:actionlist`'s second column.
   *
   * Handed over a source at a time rather than all at once: the extensions' manifests are readable
   * the moment activation runs, the user's file is a synchronous disk read, and VS Code's own
   * defaults arrive over a promise. See [KeybindingTable] for why that order does not decide which
   * of them wins.
   */
  val keybindings: KeybindingTable get() = vimInjector.keybindings

  /**
   * The system paste chord at the `:` and `/` prompts - `Cmd+V`, or `Ctrl+Shift+V` elsewhere.
   *
   * Vim's own way to do this is `<C-R>+`, which inserts the clipboard register into the command
   * line, and that is exactly what this sends: the engine already implements it, with the register
   * arriving as the argument to `<C-R>` rather than through `getchar()`, so there is nothing here
   * but the gesture. What VS Code adds is that `Cmd+V` is not a key an extension can be handed
   * as a keystroke - it is a keybinding, and one that has to be claimed only while the prompt is
   * open, or it would take paste away from the editor.
   *
   * The clipboard is re-read first, and this is the one place that is worth a promise. Everywhere
   * else a register read happens mid-keystroke and has to answer from the mirror; a paste is a
   * gesture of its own, so it can wait for the true answer - which is what makes pasting something
   * copied in the integrated terminal work, where the window never lost focus and the mirror was
   * never refreshed.
   *
   * [onDone] runs after the keys have been handled, for the trace and the mode indicator.
   */
  fun pasteIntoCommandLine(textEditor: TextEditor, onDone: () -> Unit = {}) {
    clipboard.refresh {
      // The `when` clause on the keybinding is what keeps this out of the editor's way, so by the
      // time it fires the mode is already CMD_LINE. Checked again because a stale context key would
      // otherwise turn a paste into `<C-R>` in Normal mode, which is redo.
      if (injector.vimState.mode is Mode.CMD_LINE) key(textEditor, "<C-R>+")
      onDone()
    }
  }

  /**
   * `cmd+v` in Replace mode, which has to overwrite rather than insert.
   *
   * Vim's Replace mode replaces what you type over, and a paste is no exception: `R` then a paste of
   * `abc` puts those three characters *on top of* the next three. VS Code's own paste only inserts,
   * so the editor's keybinding is taken over here for that one mode and the paste is done through
   * the engine instead.
   *
   * It is one edit and not one per character, which is the whole reason the engine has
   * [replaceTextPastedInReplaceMode]: `<C-R>+` inserts the register in a single write, and that
   * function then turns the inserted span into a replacement and fills in the replace mask, so
   * backspace puts the original text back. Typing the clipboard character by character would be the
   * obvious alternative and is one document write per character.
   *
   * The mode is checked again rather than trusted from the `when` clause, for the reason
   * [pasteIntoCommandLine] gives: a stale context key would otherwise make this fire in a mode where
   * `<C-R>` means something else.
   */
  fun pasteInReplaceMode(textEditor: TextEditor, onDone: () -> Unit = {}) {
    clipboard.refresh {
      val editor = editorFor(textEditor)
      if (editor.mode is Mode.REPLACE) {
        val start = editor.primaryCaret().offset
        key(textEditor, "<C-R>+")
        val end = editor.primaryCaret().offset
        replaceTextPastedInReplaceMode(editor, start, end)
        editor.flush()
      }
      onDone()
    }
  }

  /**
   * What the last keystroke left behind, for `ideavim.trace`.
   *
   * The mode, every caret with its selection, and what was handed to VS Code - which is the set of
   * facts that took four rounds of guessing to get at for one bug in a real window. A user who can
   * turn this on can report a window-only problem in one message.
   */
  fun describeState(textEditor: TextEditor): String {
    val editor = editors[identityOf(textEditor)] ?: return "${modeName()} (no editor registered)"
    val carets = editor.carets().joinToString(", ") { caret ->
      val where = if (caret.hasSelection()) "${caret.offset}[${caret.selectionStart}..${caret.selectionEnd}]" else "${caret.offset}"
      where + (if (caret.isPrimary) "*" else "") + "/col" + caret.vimLastColumn
    }
    val pushed = textEditor.selections.joinToString(", ") {
      "(${it.anchor.line},${it.anchor.character})-(${it.active.line},${it.active.character})"
    }
    // The viewport as the extension can see it. `visibleRanges` is a snapshot VS Code refreshes
    // when it paints, and every scroll command reasons from it - so when scrolling misbehaves, the
    // first question is whether this says what the window looks like. An empty array is worth
    // seeing too: the fallbacks for it claim the whole file is on screen.
    val ranges = textEditor.visibleRanges
    val view = if (ranges.isEmpty()) "none" else ranges.joinToString(",") { "${it.start.line}..${it.end.line}" }
    // What this host asked the view to do while the key was being handled, and in what order. When
    // the window disagrees with where Vim thinks it is, this is the evidence.
    val asked = if (editor.scrollLog.isEmpty()) "" else " scrolls=[" + editor.scrollLog.joinToString(" ") + "]"
    editor.scrollLog.clear()
    val believed = editor.believedTopLine?.let { " believedTop=$it" } ?: ""
    // What the options wrote while the key was being handled, for the ones whose effect is a settings
    // file rather than anything on this side - see `VsCodeEditor.trace`.
    val decided = if (editor.wrapLog.isEmpty()) "" else " | " + editor.wrapLog.joinToString(" | ")
    editor.wrapLog.clear()
    return "${modeName()} carets=[$carets] pushed=[$pushed] view=[$view] of ${editor.lineCount()}$believed$asked$decided"
  }

  /**
   * The caret's shape, which is how Vim tells you which mode you are in.
   *
   * Vim's own default `guicursor` is `n-v-c:block,i-ci:ver25,r-cr:hor20`: a block in Normal, Visual
   * and on the command line, a vertical bar in Insert, an underline in Replace. That is what this
   * maps, and it is the one editor option a Vim emulator has any business writing - the shape *is*
   * the mode indicator, and a user reads it a hundred times a minute without looking at the status
   * bar.
   *
   * Operator-pending is a block too. Vim leaves it alone there and so does this: `d` is not a mode
   * you are typing in, it is a command half-finished.
   */
  fun cursorStyleFor(mode: String): Int = when {
    mode == "INSERT" -> TextEditorCursorStyle.Line
    mode == "REPLACE" -> TextEditorCursorStyle.Underline
    else -> TextEditorCursorStyle.Block
  }

  /** Vim's mode, named the way Vim names it on the last line. */
  fun modeName(): String {
    val mode = injector.vimState.mode
    return when (mode) {
      is Mode.INSERT -> "INSERT"
      is Mode.REPLACE -> "REPLACE"
      // Vim distinguishes the three visual kinds on screen, and they behave differently enough
      // that a user needs to see which one they are in.
      is Mode.VISUAL -> "VISUAL${suffixFor(mode.selectionType)}"
      is Mode.SELECT -> "SELECT${suffixFor(mode.selectionType)}"
      is Mode.OP_PENDING -> "OP PENDING"
      is Mode.CMD_LINE -> "COMMAND"
      is Mode.NORMAL -> "NORMAL"
    }
  }

  private fun suffixFor(selectionType: SelectionType): String = when (selectionType) {
    SelectionType.CHARACTER_WISE -> ""
    SelectionType.LINE_WISE -> " LINE"
    SelectionType.BLOCK_WISE -> " BLOCK"
  }

  private companion object {
    /** See [runAfterTheWorkbenchSettles]. Three frames. */
    const val WORKBENCH_SETTLE_MILLIS = 50

    /** `<Action>(Back)` and `<Action>(Forward)`. Handled here rather than sent to VS Code. */
    const val GO_BACK = VsCodeCommands.NAVIGATE_BACK
    const val GO_FORWARD = VsCodeCommands.NAVIGATE_FORWARD
  }
}

/**
 * The scheme VS Code gives the Output panel's document.
 *
 * As far as the API is concerned that panel is a text editor like any other, which is both why the
 * trace listeners skip it - the trace is written there, so tracing a write to it writes another
 * line - and why [VimHost.isBuffer] has to refuse it. Named once so the two are one fact.
 */
internal const val OUTPUT_SCHEME = "output"

/** Node's environment, which is the user's - `HOME`, `XDG_CONFIG_HOME` and the rest. */
private fun environmentVariable(name: String): String? = injector.systemInfoService.getenv(name)

/** For a host that has nowhere to draw a command line yet. */
internal object NoCommandLineDisplay : CommandLineDisplay {
  override fun show(text: String, caret: Int?) {}
  override fun showMatches(line: String?) {}
  override fun hide() {}
}

/**
 * Runs a VS Code command through the real extension host.
 *
 * `executeCommand` resolves with whatever the command returned, which for `undo` is nothing useful
 * - the callback is about *when*, not about what.
 */
private fun executeVsCodeCommand(command: String, arguments: Array<Any?>, onDone: (Boolean) -> Unit) {
  commands.executeCommand(command, *arguments).then({ onDone(true) }, { onDone(false) })
}

/**
 * Nothing to carry. `ExecutionContext` is how IntelliJ threads its `DataContext` through the
 * engine; VS Code has no such object, and the engine reaches for it only when handing control back
 * to the host.
 */
internal object VsCodeExecutionContext : com.maddyhome.idea.vim.api.ExecutionContext {
  override val context: Any get() = TODO("VS Code host has no execution context")
}
