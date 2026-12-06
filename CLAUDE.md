# CLAUDE.md

Guidance for Claude Code when working in this repository.

## What this repository is

**Vimperor**, a Vim emulator for VS Code, grown out of a hard fork of IdeaVim.
Two parts:

| Path                | What it is                        | Compiles to       |
|---------------------|-----------------------------------|-------------------|
| `vim-engine/`       | The Vim engine, host-independent  | JVM **and** JS    |
| `vscode-extension/` | The Vimperor VS Code extension    | JS (Kotlin/JS IR) |

`vim-engine` is Kotlin Multiplatform but its layout is Maven's, not KMP's: the
engine is in `src/main/kotlin` and its tests in `src/test/kotlin`. Everything
Kotlin is under those two: a target with code of its own gets a source root
in its own *tree* laid out the same way - `vim-engine/jvm` and `vim-engine/js` -
so that no source root contains anything that is not a package.
`build.gradle.kts` points each source set at its tree with `setSrcDirs`. See
**Layout**.

It still has two *targets* - a change to `src/main/kotlin` has to compile for JS
as well as the JVM, and its tests run on both - but it now has only one host.

Five Gradle modules: those two, plus `api`, `vim-annotations` and
`annotation-processors`. There is no upstream to contribute to. The `upstream`
remote is read-only and is kept to read from, because IdeaVim's history is often
the fastest answer to "why is this code like this".

## `src/test` is data, not a source set

The IntelliJ plugin is gone - 408 files, deleted once the port no longer needed
it. `src/test` stayed. It holds IdeaVim's tests, which cannot run without the
plugin - 636 files and 10,492 `@Test` methods - and **the VS Code host mines
2,478 replayed fixtures out of them as text**: `VimFixtures.load` reads the `.kt`
files and `VimFixtureReplayTest` plays the keys against this host. 2,472 pass.

This file said 11,727 tests for a long time and the number cannot be reproduced:
counting `@Test` today gives 10,774 across 663 `.kt` files, and `src/test` is otherwise
frozen data here - the only additions since are IdeaVim's own `visual-multi` and
`clever-f` suites, copied in when those extensions were ported so the corpus could
check them. Derive
these from the tree rather than from this paragraph - the fixture counts are the
first line of `vscode-extension/build/fixture-failures.txt` after any run.

Nothing compiles that directory. It is the largest outside check the port has,
and it survives because it never needed to be code. `vscode-extension` declares
it a task input. Do not tidy it, reformat it, or delete from it: every file in
there is a potential fixture, and the corpus has grown four times over by the
harness learning to read more of what is already written.

**And the harness read only a class's own `setUp`, which cost 24 test classes at once.**
A suite may put its `setUp` in a shared base class and extend it, which is how IdeaVim's
`visual-multi` tests turn that extension on - so every one of their fixtures replayed with
the extension *off*, and failed in a way indistinguishable from broken behaviour: `<C-n>`
unmapped does nothing, and the keys after it land on the plain editor. `baseSetUpBody`
follows one level of inheritance, which is all any suite here uses, and all 18 of those
fixtures pass. The lesson is the one this file keeps recording: a fixture that fails is as
likely to be the harness looking at less than it thinks as it is to be the host.

The six that fail all run an IntelliJ action and then assert what it did -
`ideajoin`, `EditorCloneCaretBelow`, `EditorSelectWord`, `EditorRight`,
`EditorDown`. This file used to say they had no VS Code command behind them, and
that is wrong for four of the five: `cursorRight`, `cursorDown`,
`editor.action.insertCursorBelow` and `editor.action.smartSelect.expand` are all
real, and the last is **already** in `IdeaActionAliases` with its fixture failing
anyway. Which is what names the real obstacle - **a VS Code command needs a VS Code
to run in**, and the replay drives the real host against a stub that records a
dispatch and executes nothing. Teaching the stub to implement those commands would
make the fixture assert the stub, which is the mirror the `'wrap'` section warns
about. `EditorToggleCase` genuinely has no equivalent - there is no toggle beside
`transformToUppercase` and `transformToLowercase` - and `'ideajoin'` is an option
asking `J` for a language-aware join VS Code does not have. The three ids missing
from `IdeaActionAliases` are worth adding for their own sake, because an
`.ideavimrc` mapping them reports an error today; it will not move this list. See
`known-fixture-failures.txt`.

## What is left

Nothing structural. Every key the engine registers reaches something this host
has built or a refusal that is itself an answer, and `VsCodeUnimplementedTest`
asserts the empty list; ex commands are at parity in both directions. 28 of
IdeaVim's 30 extensions are bundled, and the two that are not are a decision. One injector seam is still `TODO` -
`pluginActivator` - and nothing in the engine calls it.

What remains is a backlog of small things.

### `gf` is the first key this fork adds that IdeaVim never had

Parity with IdeaVim was the whole measure for most of this port, and `gf` is
where that stops being the ceiling: IdeaVim has no `gf` in any form, so there is
no reference implementation, no replayed fixture, and nothing to compare against
except `:h gf`. `com.github.neshkeev.vimperor.file.GotoFile` is the whole of it.

It needed no new seam, which is the point worth recording. `'isfname'` was
already there and already scanning - `<C-R><C-F>` on the command line uses the
same `findFilenameAtOrFollowingCursor` - and `VimFile.findFile` already answered
"is this there, and where". Vim's `'path'` default of `.,,` is two lookups, the
current file's directory then the working directory, and both were reachable.

**One trap, and it is a name rather than a bug.** `VimEditor.getPath()` does not
return a path: it returns the editor's *identity*, which this host spells
`scheme://path` on purpose so that an untitled buffer has one and can carry
marks. `getVirtualFile().path` is the same string. Anything treating it as a
place on disk has to take the scheme off first and check that it is `file`.

`gF`, `[count]gf` and `<C-W>f` are not registered, and each is a decision rather
than an omission - see the comment on `GotoFile`. `gF` is the interesting one: it
needs the caret moved in a file that VS Code has not finished opening, so it
wants `runAfterHostCatchesUp`, and a `gF` that opened the file and ignored the
line number would leave the caret somewhere plausible and wrong.

### `'keyboardlayout'` is the second thing this fork adds, and it is a table rather than a feature

The mechanism was already here and correct. `'langmap'` is Vim's answer to "I type Vim commands on
a non-English keyboard" - IdeaVim ported it in VIM-2283 - and it was verified against this host key
by key before a line was written: forty-four commands driven twice, once in Latin with no layout
and once in Cyrillic with one, agreeing every time. Counts, registers, marks, text objects, `.`,
undo, Visual, the command line. **Nothing in the engine needed fixing, and the probe that
established that is the reason to trust the rest.**

What Vim does not have is the *table*. A Russian user writes out sixty-odd pairs in an option whose
value needs a backslash before every literal `;` and `,` - and a second backslash to get that one
past `:set`, and a `\"` so the rest of the line is not read as a comment. That is 150 characters of
escaping, and **a config runs with `indicateErrors = false`, so one slip is silent**. The naive
alternative is worse and is what people actually write: `nmap ш i` and sixty more cannot reach a
register name, a mark name or a count, are recursive unless every line says `nnoremap`, and leave
Visual mode out.

So `com.github.neshkeev.vimperor.keyboard.KeyboardLayouts` is three tables - `russian`,
`ukrainian`, `belarusian` - and `LangMapOptionHelper.mapChar` consults `'langmap'` first and the layouts
second. Each layout is written as two strings aligned against the US rows, position for position,
so it can be corrected by eye; a test asserts the lengths, because a row one character short
silently shifts every pair after it.

**The rule the whole file turns on is that no ASCII character may be a source**, and it is a
decision rather than an omission. A layout maps the *whole* keyboard: the key marked `4` emits `$`
on a US layout and `;` on a Russian one, and the key marked `/` emits `.` there. Translating those
would make `$` and `/` reachable from Cyrillic and would take `.`, `,`, `;`, `:`, `/` and `?` away
from anyone typing in Latin, because **a character arrives here with no record of which layout
produced it** - VS Code's `type` carries text, not a key code. `:` is the command line and `.` is
the repeat. The user asked for both layouts to keep working, so the seven that would cost that -
`$`, `^`, `@`, `&`, `/`, `?`, `|` - are left out, and the README carries the `'langmap'` line for
anyone who never issues a command from the Latin layout.

That rule pays for itself twice, which is the part worth keeping: **the ASCII half is also the half
that varies.** Windows and macOS disagree about the Russian digit row and agree about every letter,
so a table restricted to the non-ASCII characters is the same table on both.

**The command line takes a different rule, and it is a correction rather than a translation.**
`'langmap'` stops at the command line in Vim, and that is right: a command line carries text as
well as commands, so `:s/привет/пока/` and `:e привет.txt` mean what they say. But `:ыуе тщцкфз` is
not text, it is `:set nowrap` typed without switching layouts, and it was `E492` and a retype.

`CommandLineLayout.correct` allows it only where being wrong cannot cost anything, and the load is
carried by one condition: **the line must contain no Latin letter at all.** That is what separates
an accident from a decision - someone who forgot to switch typed the whole line in Cyrillic,
argument included, while someone who typed `:w привет.txt` switched on purpose and that Cyrillic is
a filename. The other three are that the line has a non-ASCII character, that the command as typed
is not a command, and that the corrected one is. It hooks into `ProcessExCommandEntryAction`, which
is the *typed* line only - a `.vimperorrc` goes through `executeFile` and is never corrected,
because a config is written deliberately and correcting it would mask the error.

The decision is made on a *parse*, never an execution, so a wrong correction cannot have
half-happened. What it still cannot tell apart is a fully-Cyrillic line whose argument was meant
literally - `:%ы/привет/пока/`, a slip in the name and a deliberate pattern - which is why the
correction is echoed rather than silent. `:%ы/one/ONE/g` is refused outright by the Latin-letter
rule, and a test records that as the cost rather than leaving it to be rediscovered.

**The opt-in line in the README is typed by a test rather than described by one.** A wrong line in
a document is exactly the failure this option exists to remove, and it fails silently; the first
version written here had `\;` where it needed `\\;` and set nothing at all. The test types the
line and asserts the seven keys it claims.

### `easymotion` is written here, because both things it could have been ported from are GPL

IdeaVim's easymotion is not one of its bundled extensions. It is IdeaVim-EasyMotion, a separate
plugin over AceJump, and **both are GPL-3.0** - AceJump's `LICENSE` arrived in 2018 and its current
core is a 2020 rewrite, so there is no older permissive version to take. Porting either would make
this fork a derivative work. `com.github.neshkeev.vimperor.extension.easymotion` follows
vim-easymotion instead, which is MIT: its documentation, its seventeen default mappings and its
single-key-priority grouping. Labels are drawn the way VSCodeVim draws them, also MIT. AceJump's
source was read in the review that decided this, so it is not a clean room in the strict sense; the
grouping follows vim-easymotion's algorithm, which is a different method from AceJump's.

It is not one of IdeaVim's thirty, so it is not part of that count. Vimperor bundles
twenty-nine: twenty-eight of upstream's and this one.

**Three small things, and the biggest had been here all along.** IdeaVim built `ExternalActionHandler`
for IdeaVim-EasyMotion, the one extension it never shipped, and nothing in this fork had used it:
`ExtensionHandler.WithCallback` and `continueVimExecution()` are what turn a jump into an operator's
motion. What that path lacked was lines - an operator sees only where the caret went, so
`d<Leader><Leader>j` came out characterwise - and `WithCallback.isLinewiseMotion` is the fix.

- **`readKeys` grew `onProgress` and `onCancel`.** Labels narrow as each key is typed, and the redraw
  has to happen inside the same prompt: `ExtensionInput.kt` records that opening a second prompt
  from the first one's callback loses a keystroke. So a find motion reads its character and its
  labels in one session, and finds its targets when that first key arrives. `onCancel` exists
  because `<Esc>` used to close the prompt silently - which under an operator left `d` waiting, so
  the next `w` became `dw`.
- **`VimJumpLabelDisplay`: a letter over a letter**, which neither the highlighting service nor
  `:sign` can draw, and which VS Code has no API for either. `VsCodeJumpLabelDisplay` puts
  `position: absolute` inside a decoration's `margin` string, which VS Code copies into CSS as it is,
  and paints the covered character transparent - VSCodeVim's trick. **It relies on undocumented
  behaviour and only a real window can confirm it**: the stub records decorations and draws nothing.
  `setDecorations` widened to `Array<out Any>` for per-range options, because a Kotlin class can
  implement only one JavaScript method of a given name.

Labels are command keys, so `'keyboardlayout'` applies to them. The character `f` searches for is
text, so it does not.

**Labels are badges in theme colours, and the first version was red text.** vim-easymotion's
`EasyMotionTarget` is `#ff0000`, and on VS Code's dark background it was hardly visible: a text
colour is only as legible as whatever it lands on, and a badge brings its own. Labels take
`EasyMotionTarget`, `EasyMotionTarget2First` and `EasyMotionShade` from `:highlight` when the user
defined them - painted through the same `applyTo` as `:match` - and otherwise a theme pair from
`VsCodeThemeColors.JUMP_LABEL_GROUPS`. **The pairs were read out of the installed VS Code's colour
registry, not assumed**, and two obvious ones failed: `badge.background` is `#4D4D4D` in a dark
theme, and `statusBarItem.warningBackground` is translucent there and null in high contrast.

**The grouping promises that single-key labels go to the nearest targets, and nothing stronger.** A
nearer target can have a longer label: with two keys and six targets the lengths run 2, 3, 3, 2, 3, 3.
The first version of `LabelTreeTest` asserted the stronger claim, and the comment in `LabelTree.kt`
said the same; vim-easymotion's own counting disagreed with both. That is why the tests check
properties across many sizes rather than a few hand-drawn trees - a hand-drawn tree would have been
drawn to match the belief.

## The record below

Most of what follows was written while the plugin still existed, and is kept
because it is the design record of the port: what was tried, what was measured,
what turned out to be wrong. Where it compares this host with IdeaVim, that
comparison is still the right one - IdeaVim is the reference implementation and
its behaviour is what the fixtures assert. Where it says "both hosts", read "the
engine and its one host".

**Eleven of 2,081, at the time.** The corpus's largest single finding was `u`: it undid a *keystroke*
where Vim undoes a command, so `ciwfoo<Esc>u` put back `fo`. 128 fixtures said so at once.
This host writes to VS Code once per keystroke and VS Code's default is an undo stop before
and after every edit an extension makes; the engine says where an undoable unit begins,
through `VimKeyBasedUndoService`, and this host answered all three of those calls with
nothing - under a comment claiming the boundaries "are already where they belong" because it
"gives VS Code a whole command as a single edit". It does not. `UndoStops` is where they go
now, and `edit` is passed `{ undoStopBefore, undoStopAfter }`.

Two things went with it. **The caret after `u` is the host's**, restored with the text -
IdeaVim gets it from IntelliJ's `UndoManager` and this host gets it from VS Code - and a
selection VS Code puts back has to collapse to its *start*, because Vim's `u` is not Visual
mode and leaves the caret on the first line of the change. And the replay was flushing once
at the end rather than after every keystroke, which is a different program: the document was
written once, so `u` asked VS Code to undo a document it had not touched.

Of the eleven left, five name an IntelliJ action: `ideajoin` is IntelliJ's language-aware join, and the rest
name an action id with no VS Code command behind it - `EditorToggleCase`,
`EditorCloneCaretBelow`, `EditorSelectWord`, `EditorDown`. The other six are one each,
and one of them is instructive: three of `yankring`'s four `<C-P>` fixtures were fixed by the
undo work without being touched, which says where the fourth probably lives.

Eleven of the thirteen the extension tests found were one thing, and it is the shape this
port keeps meeting. **`.` repeats a *handler*, not only a command** - a mapping an extension
installed is repeated by running the handler again with the keys it read played back out of
`Extension`, and this host's `RepeatChangeAction` was a reimplementation that had only the
command branch. `ysiw)l.` surrounded once and the `.` did nothing. The plugin's copy was
right and was 60 lines of engine-shaped code in `src/main/java`; the body is
`repeatLastChange` in `vim-engine` now and both hosts call it. What stayed behind is one
lambda: IdeaVim's split-mode undo marker, which is an RPC to a backend this host has no
equivalent of.

**The corpus grew from 1,047 to 2,423 by fixing the harness, and that is still where the next
fixtures are.** The three most recent steps were all the same kind of thing, and one of them
came only after the report was made to say what it meant: "the test sets something up this
cannot repeat" was 919 refusals emitted by five different checks, so the largest number in the
report was the least actionable thing in it. Split apart, the answers fell out - `commandToKeys`
is `enterCommand` written the long way (`VimTestCase` *defines* the second as the first);
assertions that only look can be read past, since dropping one cannot change what the rest of a
method means; `Lists.newArrayList` is `listOf`; and a `val` bound to a list was unreadable, which
refused every `doTest` standing after it. The report prints example locations now as well as
counts, because a number says how much is not seen and a file name says what to read.

**The sentinel that read a dollar wrong is the cautionary half.** `"k\$d"` is the keys `k$d`, and
by the time the interpolation check saw it the escape was gone and it looked like `${...}`. The
fix carries "this one was literal" through as a sentinel character - and the first choice of
character was NUL, "which no fixture can contain". That is an assumption about Vim, not about
text: `:s/\./\n/g` inserts NUL and `SubstituteCommandTest` has a fixture named `test dot to nul`
whose expected text is three of them. It is a private-use codepoint now.

**The corpus grew from 1,047 to 1,236 by fixing the harness, and that is where the next
fixtures are too.** Twice it turned out to be looking at less of `src/test` than it thought.
It only found backtick-quoted test names, so IdeaVim's 578 plainly-named tests were
*invisible* rather than refused - they never reached the skip counts either, so the reported
yield was measuring what could be parsed out of what could be seen. And it only read a method
whose body *started* with `doTest`, so a method that bound its text first, or called `doTest`
more than once, gave up everything but the first call.

Getting that second one honest took three things, each of which is a rule about IdeaVim
rather than about parsing. A statement standing *before* a `doTest` may be its setup -
`setRegister('a', "World")` and then a paste of register `a` - so anything the harness cannot
read refuses the calls after it, and only those; refusing all of them costs 95 fixtures.
Options an earlier `doTest` set are still set for a later one, because each call re-seeds the
text and none of them re-seeds the options, so the setup accumulates. And a trailing lambda
ends at its own brace, which with one call per method was indistinguishable from the rest of
the method.

Nine of the 189 failed. Seven were real gaps here and all seven are fixed; the other two were
**order dependence**, which was the worst thing this found. `VimSearchGroupBase` keeps
`lastPatternTrailing` and three neighbours in a `protected companion object` - one per
process, however many search groups exist - so `n` after `:s` inherited a `3` from a `/and/3`
two fixtures earlier. Every fixture was being replayed into whatever its neighbour had left
behind, so a pass meant less than it looked like it did. The replay resets the engine between
fixtures now, the way IdeaVim's own `VimTestCase.setUp` does.

The third step was the extension tests - 1,039 `doTest` calls skipped wholesale on the
grounds that "the extension tests need plugins this host has not ported", which stopped
being true when twenty-two of the twenty-four were. What kept them out after that was where
their setup lives: `enableExtensions`, and the `let` that has to precede it for
`camelcasemotion`, are in `setUp` - a *different method* - and `enableExtensions` sets the
extension's toggle option, which is what `:set surround` does. So `set <name>` being `E518`
here until the extension options were registered was the other half of it: these fixtures
could not have been replayed before that was fixed either. 461 of the 1,039 are `matchit`.

2,825 `doTest` calls exist under `src/test` and 2,478 fixtures are harvested - more than that
number, because the `configureByText`/`typeText`/`assertState` shape is not a `doTest` call at
all. What is refused is
counted and printed with every run, and the largest buckets now are tests that set something
up in Kotlin, tests IdeaVim marks `@VimBehaviorDiffers`, and arguments that need a compiler.

**What the eight had in common was blockwise Visual, and the fix was three rules a host
owes the engine.** A block's caret goes in the *active corner's* column, not the block's
right edge - the two are the same only while the block is drawn rightwards, which is why
`<C-V>jl` read correctly for so long and `<C-V>bjj` put every caret but one six columns
out. A line too short to hold the block's slice contributes **no caret at all**, and that
one rule is what collapses `<C-V>j` onto an empty line to a single caret. And carets that
have stopped being different carets merge - on a genuine overlap, not on touching, which
was measured: two linewise selections meeting at a newline stay two.

**The other half was per-caret state that has to outlive the caret**, and it is where
"the engine has **no per-editor storage**" needs qualifying. That is true of the engine
and *not* of IdeaVim, which mirrors the primary caret's copy of seven properties onto the
editor - `userDataCaretToEditor` in `UserDataManager.kt`, plus `_vimLastColumn` through its
`Or` variant - and reads it back when a new primary has none. A block invents its carets on every motion, so the caret holding the
primary flag is usually one that has never run anything: without the mirror `1v` worked
once and not twice. `vimSelectionStart` is the same story with a different default -
IdeaVim's is the far end of whatever that caret has selected, this host's was zero, and a
caret drawing a linewise selection from its own anchor drew one from the top of the file.

**The tenth was `'incsearch'` previewing an ex command, and it was in the plugin all
along.** This file had it recorded as needing "the command line parsed for a range and a
pattern before it is run, which is a different piece of machinery from previewing `/`".
True, and the machinery already existed: `parseCommandLineForPreview` in `ExEntryPanel`,
sitting in `src/main/java` beside a Swing document listener with no `com.intellij` in the
body of it. Same shape as `IjSearchWindowGroup`, and the same answer - it is
`incsearchPreviewRequest` in `vim-engine` now, 64 lines lighter in the plugin, and both
hosts read it. Vim has previewed `:s`, `:g` and `:v` since 8.0; this host previewed `/`
and `?` only, and a test here asserted that as correct.

Two things a command's preview does that a search's does not, and both are in the
fixture: it searches from the *range* rather than from the caret, so `:%s/dolor` shows
the first match in the file; and it **drops the Visual selection**, because `v` then
`:<C-U>%s/foo` is a command over the whole file that merely started in Visual mode. `v`
then `/foo` is the opposite - there the caret move *is* the selection move.

**And the harness was harvesting tests IdeaVim has `@Disabled`.** Two of the twelve were
that: `search in one time from select mode` sat here as "expected [81], actual [82]" when
IdeaVim's own caret is at 82, and `repeat command with execution of ij action` had a
reason written against it - a missing IntelliJ action - that was not why it failed. A
disabled test does not pass over there either, so holding this host to it measures
nothing. Before believing an entry in `known-fixture-failures.txt`, check that the fixture
passes in the plugin: the way to do that is a throwaway test in `src/test` that runs the
same keys and prints `caretModel.allCarets`, under a read action and after
`PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()`, which is what `doTest`
does before it asserts.

**Eleven, not twenty-four.** This file said 24 and the number counted the file rather
than the concept, exactly as "26 extensions" did: `IjOptions` declares 24 and ten of
them - `wrap`, `list`, `cursorline`, `relativenumber`, `textwidth`, `breakindent`,
`colorcolumn`, `bomb`, `fileencoding`, `fileformat` - are ordinary Vim options this host
already has.

**Declaring an option is not implementing it, and `'wrap'` is the warning.** `VsCodeOptions`
has two groups on purpose: the ones that reach VS Code, and the ones declared only so that a
`~/.vimrc` loads instead of reporting `E518` on every line. `:set nowrap` sat in the second
group and did nothing at all, which is worse than an error - the user is told nothing.

Getting it out of that group took three attempts and the first two were wrong in the same
way, which is the part worth keeping. VS Code has no per-editor setting for the wrap:
`TextEditorOptions` carries the gutter, the tab size and the caret shape and not this. What it
has is `editor.action.toggleWordWrap`, and **a toggle cannot be pointed at a state, only
flipped** - so it needs to know which way the editor currently is, and VS Code will not say.
Tracking a belief was the obvious answer and is unfixable rather than merely fragile: one
wrong belief and every command means its opposite. In a real window it did exactly that -
`:set nowrap` wrapped the file and `:set wrap` unwrapped it - while every test passed.

`WorkspaceConfiguration.update` writes an absolute value, so it cannot be inverted, and the
same setting reads back, so `:set wrap?` answers from the editor rather than from a memory of
what this host last asked for. The cost is that a window-local Vim option is written as a
setting that is not: it lands in the workspace when there is one and in the user's settings
otherwise, and it persists. That is the better of the two trades.

The default was the other half, and it took a fourth attempt to see that the whole approach
was wrong. Vim wraps and VS Code does not, so an option that started at Vim's answer would
turn wrapping *on* in every editor the moment Vimperor loaded; so it was seeded from the
editor's own setting instead, and the host pushed Vim's answer back at the setting whenever an
editor was registered and after every keystroke. **That is a per-window belief about something
that is not per-window, and it broke twice over.** Two tabs could not hold two answers: `:set
wrap` here, a switch to the next tab and back, and this one had stopped wrapping with nothing
said. And because a settings file outlives the session, a window opening on a file that
wrapped *because of what this host wrote last time* started at the default, disagreed with the
screen, and wrote `off` on arrival - the default being one **unscoped** read taken at startup,
which does not resolve the `[markdown]` block that every write goes into.

**VS Code does have a per-editor wrap, and the first attempt was reaching for it with the wrong
hand.** `editor.action.toggleWordWrap` does not touch the setting: it stores a *transient
property on the model*, keyed by the document's URI and disposed with it, and the editor's wrap
is that property when it is set and the setting when it is not. That is `'wrap'`, one level
down. `WordWrapSettingMapper` drives it and writes no setting at all, so the wrap is per file,
survives a tab switch, goes when the file closes - which is also what IntelliJ's own soft-wrap
toggle does - and leaves nothing in `settings.json`.

**What makes a belief affordable here and not in the first attempt is that the toggle's rule is
known.** It is a strict two-cycle: with no override it sets one to the opposite of what the
setting says *now*, and with an override it clears it. So the belief is one bit per document -
"is there an override, and what is it" - the presses that reach any target are 0, 1 or 2 and
are arithmetic, and the bit starts **correct**, because a document this host has not seen
cannot have an override. `VimHost.forgetDocument` drops it when VS Code closes the file, and
`VimHost.start` drops the lot, because a new host is a new set of models.

**The toggle cannot be aimed, and an activation is not proof of focus.** `:set wrap` unwrapped a
long line and `:set nowrap` wrapped it - the option working backwards - and the cause is that
`editor.action.toggleWordWrap` acts on whatever has focus, is dispatched without being waited for,
and was being dispatched in answer to `onDidChangeActiveTextEditor`. **The extension host is told a
tab became active only after it has**, so a press sent in answer to one executes after any switch
already queued behind it, and toggles the file the user moved to instead. The trace shows it on two
adjacent lines: a press asked for one document, an activation of another, and the second document
wrapping while this host believed it had no override at all.

**One stray press inverts the option for the rest of the session**, which is what makes this worth a
paragraph rather than a line. The press count is arithmetic over one bit, and the bit starts correct
only because a document this host has not seen cannot have an override. Give that document one it
does not know about and `:set wrap` computes a single press from "no override, setting off", which VS
Code answers by *clearing* the override it does have. Both directions are then wrong in the same way,
so it is stable rather than flickering - and `:set wrap?` answers from the belief, so it agrees with
itself and not with the screen.

`keyboardProvedIn` is the fix and it is `VimHost.editorForKeystroke`'s reasoning a second time: **a key
that arrived is proof the editor had the keyboard, where `activeTextEditor` is only a claim.** It is
deliberately not `keyedEditor`, which an activation sets as well - that field answers "where does the
next key go", which is a different question and can name a tab the user has already left. So a wrap
asked for off screen waits for a key in that file rather than for the tab to be shown. That is the
cost, and the two tests that discriminate assert the press is *not* sent on an activation; the fake
cannot model a press landing on the wrong editor, so the seam is all there is to assert.

**`Alt+Z` used to be what broke it and is now what repairs it.** `editorWordWrap` is a context
key - unreadable by an extension, readable in a `when` clause, which is the trick
`youcompleteme` is built out of - so `package.json` binds the chord twice, under it and under
its negation, and the user's own toggle arrives saying which way the editor was. What is left
is `editor.action.toggleWordWrap` run from the Command Palette: a built-in command id cannot be
claimed, so that one inverts a file's answers until it is closed. The README says so.

**The general rule, and it is the fourth question below asked from the other side: an option
whose value lives in the editor must not also be stored here.** A stored copy of something the
host owns is a belief, and a belief drifts - silently, because nothing compares the two. The
belief that is left is not a copy of the value; it is a record of what this host has done to
it, which is a different and much smaller thing.

**And a setting has to be written where it is read**, which cost one more round while the value
still *was* a setting. Whether the `[markdown]` block or the plain value decided a file's wrap
was being worked out per call, by comparing a document-scoped read against a URI-scoped one -
so `:set wrap` wrote the language value and took effect while `:set nowrap` wrote the plain one
and was shadowed by what the previous command had just written. The two directions were not the
same setting, so the second could not undo the first. That is history for `'wrap'`, which
writes no setting at all now; it is kept because the read is still scoped to the **document**,
which is what resolves the `[markdown]` block, and because the next option to reach for a
setting will meet the same trap.

Anything else moved out of the accepted group will need all five questions asked of it: is it
editor state or configuration, can it be set rather than toggled, what is its default here, is
the read scoped, and does the write land in the layer the read comes from. The first question
is the one `'wrap'` took four attempts to ask, and it is the one that decides the rest.

**`'expandtab'`, `'tabstop'` and `'shiftwidth'` were the next three out, and they were easier
than `'wrap'` - for a reason worth knowing before reaching for the fourth.** VS Code models
indentation as *editor state* and the wrap as *configuration*: `TextEditorOptions.tabSize` and
`insertSpaces` are per editor, writable with an absolute value, and read back from where they
were written, so all four questions answer themselves. Which group an option falls into is a
fact about VS Code's API, not about the option.

The seed is what keeps both answers. A user who has set nothing must go on getting VS Code's -
resolved per language, per file and by detection - because that is what makes `>>` agree with
pressing Tab without Vim, and because Vim's own `ts=8 sw=8 noexpandtab` applied on open would
re-indent every file anybody opened. So each editor's options start at the editor's answer and
are written back only when they differ, which also makes `:set tabstop?` honest.

Three numbers, not one: `'tabstop'` is what a tab *draws as*, `'shiftwidth'` is what `>>`
*moves by*, and VS Code has had `indentSize` beside `tabSize` since 1.85. `'shiftwidth'`
defaults to 0 here rather than Vim's 8, because 0 is Vim's own spelling of "however wide
`'tabstop'` is" and so defers to the editor along with the rest.

Two traps, neither of them predicted. **Seeding an option fires the engine's change listener**,
which ran the apply re-entrantly: seeding `'tabstop'` wrote the still un-seeded `'expandtab'`
onto the editor, and the next line read that back as the editor's own answer. Read every value
before writing any of them. And the replayed fixtures caught the `'shiftwidth'` default -
four `ShiftRightTest` fixtures went from four spaces to eight - which is the corpus doing the
job it is kept for.

**And it still cannot reach everything.** VS Code lets an editor carry a word wrap of its own
*on top of* the setting - `Alt+Z` sets one, and so does `editor.action.toggleWordWrap`. It
wins, and there is no API to read it or clear it. An editor in that state ignores `:set
nowrap` however correctly the setting is written, and the only way out is `Alt+Z` again. That
is the same missing API that made the toggle unworkable, seen from the other side, and it is
worth knowing before reaching for a VS Code command to implement an option: **a command that
sets hidden state is not an implementation, it is a bug with a delay on it.**

The reason this took three attempts, and the lesson that generalises: every one of them passed
its tests. The stub answered `null` for an unscoped configuration read, so the tests agreed
with each other and with none of them agreed with a window. A host seam whose *state* lives in
VS Code cannot be checked by a stub that only records what it was told - the stub has to
answer the way the editor answers, or the test is a mirror.

Three more of the `idea*` family are answered here now, and the interesting thing about
them is how little they needed. `'ide'` is `env.appName` - the option exists because one
`~/.ideavimrc` is read by every JetBrains IDE and branches on `if &ide =~? 'clion'`, and
a config shared with a VS Code install wants the same question answered rather than
`E518`. `'ideastatusicon'` is IdeaVim's clickable Vim icon; this host has the mode
indicator instead, and `enabled`/`gray`/`disabled` carry over to it without straining.
`'ideawrite'` picks between `workbench.action.files.save` and its `saveAll`, both of
which were already written.

**`'ideawrite'` defaults to `file` here where IdeaVim's is `all`, deliberately.** IdeaVim
can afford `all` because IntelliJ writes your buffers on its own account anyway; VS Code
does not autosave unless asked, so the same default would save files the user never
mentioned - through format-on-save and whatever else a save is wired to. Vim's `:w`
writes one buffer. `set ideawrite=all` is there for anyone who wants IdeaVim's.

The eleven left are `ideacopypreprocess`, `ideajoin`, `ideamarks`, `idearefactormode`,
`ideavimsupport`, `lookupkeys`, `trackactionids`, `visualdelay`, `closenotebooks`,
`oldundo` and `unifyjumps`. They are not a backlog: `ideamarks` wants a bookmarks API,
`unifyjumps` a navigation history an extension can read, `trackactionids` the ability to
observe another command running, `lookupkeys` a completion popup an extension can see -
and `visualdelay`, `oldundo` and `closenotebooks` are IntelliJ dev flags and a workaround
for a JetBrains bug, so there is nothing to port at all.

**Every key the engine registers now reaches something this host has built, or a
refusal that is itself an answer.** `VsCodeUnimplementedTest` presses all of them and
asserts the list; the list is empty. Getting there took three kinds of answer and they
are worth telling apart, because the second is easy to miss: a service gets written;
or a service turns out to have been written already under another name, which is how
`[m` and `]m` left - their note said "needs a language server" and stopped being true
when `DocumentSymbols` cached the Outline tree; or the honest answer is *no*, and
saying no is an implementation - `[s` and `]s` answer -1, the engine's "no such
motion", and beep.

**And a host seam can be filled with the wrong engine function, which looks like the
second kind of answer and is a bug.** `VimPsiService.getSingleQuotedString` asks "is this
offset inside a string", because a bracket written inside one is text and `%` must not
count it. This host answered it with `findBlockQuoteInLineRange`, under a comment arguing
that reusing what `i"` already does beats answering roughly - and `i"` answers something
else. With the cursor *between* two strings on a line, Vim's `i"` reaches from the previous
quote to the next one, across a gap that is not a string;
`testDeleteDoubleQuotedStringBetweenEvenNumberOfQuotes` asserts it, so it is Vim. Asked the
containment question it says yes for every bracket between two strings, and the scan skipped
them: `%` on a bracket above `select x->>'a' from f('b.csv')` stopped at that line's own `)`.

The engine already had the right function and nothing here used it -
`getSingleQuotesRangeNoPSI`, which walks the line tracking whether it is inside a string and
answers null when the offset is not, and which `IjVimPsiService` calls before confirming
against PSI. **The first attempt at a fix changed `findBlockQuoteInLineRange` instead, and
three of IdeaVim's own fixtures said no** - that function was right and the caller was
wrong. Two lessons, and the second is the one that cost the time: a seam's *contract* is the
question it asks, not the nearest function that returns the same type; and **when a fix makes
the corpus worse, the corpus is usually right**. None of the 2,478 fixtures covered the bug
itself, so it was only the regression that spoke.

`q:`, `q/` and `q?` were the last, and they went the second way with a twist worth
keeping. The feature is history in a buffer you can edit, and `IjSearchWindowGroup` -
in `src/main/java`, named `Ij` - had **no `com.intellij` import in it at all**. It is
`SearchWindowGroupBase` in the engine now. What a host actually owes is one level
down: `VirtualBufferGroup`, an editor over no file. VS Code has exactly one editable
kind of those, an untitled document, and the save prompt it would raise on the way out
is answered by reverting before closing.

That port also found a hole nothing else could have: **a keystroke can edit an editor
other than the one it was typed into**, which is what `<CR>` in the command-line window
does, and `VimHost.handle` flushed only the editor the key went to. `:s` from `q:`
edited the buffer and never reached the screen. Every editor is flushed now, which
costs a comparison each - `DocumentBuffer.flush` returns at once when the text is
already what it last wrote.

An empty list is not the end of the port. It says every key lands somewhere, not that
every key is right; the fixtures and the suites say that.

**Thirty now, and it was twenty-four.** This file said 26 for a long time and the
number was never checked; `IdeaVIM.ideavim-frontend.xml` declared 24 `vimExtension`
points, and `windownavigation` - which looks like a 25th in `src/main/java` - is not
one of them. It is `ToolWindowNavEverywhere`, support code that `hints` constructs.

Then it said 27, and that was right at the fork's snapshot and is not now: upstream has
added `keylog`, `clever-f` and `visual-multi` since. **Count it from the XML rather than
from this paragraph** - `git show upstream/master:ideavim-frontend/src/main/resources/IdeaVIM.ideavim-frontend.xml
| grep -c '<vimExtension'` is the whole check, and the number has now been wrong here
three times. Diff the names against `VsCodeExtensions.BUNDLED` rather than trusting the
list below for the same reason - and read the *names* with something that spans lines,
because upstream has since reordered the attributes and broken most of the declarations
across two: `grep -o 'name="[^"]*"'` finds 10 of the 30.

**Twenty-eight are ported and bundled** - `ReplaceWithRegister`, `vim-paragraph-motion`,
`textobj-entire`, `textobj-line`, `visual-star-search`, `signature`, `mini-ai`,
`CamelCaseMotion`, `indentwise`,
`textobj-user`, `targets`, `abolish`, `textobj-indent`, `argtextobj`, `commentary`,
`highlightedyank`, `keylog`, `exchange`, `sneak`, `surround`, `multiple-cursors`,
`visual-multi`, `clever-f`, `yankring`, `functextobj`, `classtextobj`, `NERDTree` and
`youcompleteme`.
Each lives in
`vim-engine/src/main/kotlin/.../extension/<name>/` as a `@VimPlugin` function, the
VS Code host lists it in `VsCodeExtensions.BUNDLED`, and the plugin keeps a
two-line `VimExtension` adapter that calls the same function so IntelliJ is
unaffected. The adapter goes when the plugin does.

**The two that are left are `matchit` and `VimEverywhere`, and they are not a backlog
entry** - neither is waiting on a seam, both were decided against, and neither should be
proposed again. What follows is the record of the last two, `visual-multi` and `clever-f`,
because the triage written for them was wrong in ways worth keeping.

**`visual-multi` is the bigger and the easier, which is the opposite of how they look.**
19 source files and 127KB against `clever-f`'s 15 and 39KB - the largest extension
upstream has - and its IntelliJ debt is the shape this file has already recorded twice:
`ApplicationManager` is `injector.application`, `NlsSafe` is the fork's own `NonNls`,
`javax.swing.KeyStroke` is `VimKeyStroke`, and four files hold state keyed by an
IntelliJ `Editor`, which is `editor.getPath()` here as it is in `exchange` and
`multiple-cursors`. `VimMultipleCursorsExtensionBase`, which it extends and which this
fork does not have, is three one-line wrappers over `VimExtensionFacade` - already in
the engine - plus an `isGlobalFlagEnabled` that is `injector.variableService`.
`EditorFocusListener` watches a Swing focus change to pick up a changed `g:VM_maps`, and
`myEditorListeners.focusGained` is the same signal. Three handlers read a key through
the blocking `inputKeyStroke`/`inputString` - `CaseConversionHandler`, `RunMacroHandler`,
`RunNormalHandler` - and all three are the `surround`/`sneak` shape that `readKeys`
answers, because none of them has to return a value. **Nothing in it needs a new seam.**
It is a large mechanical port, not a blocked one.

**`clever-f` is ported, and the triage written for it here was wrong three times over.** It
is kept below because each of the three is a shape that will come round again.

Most of it did port directly, as the first reading said: `System.currentTimeMillis` became
the engine's own, and `CandidateHighlighter` draws `RangeHighlighter`s that are
`injector.highlightingService` here - the `easymotion` precedent, down to the red that had
to stop being red. `WeakReference<Editor>` became a *path*, which is better than the
`VimWeakReference` that was predicted: `getPath()` is the editor's identity, a string needs
no weak reference, and it survives the thing a reference cannot - this host hands out a new
`VimEditor` wrapper whenever a hidden tab is shown, so identity would have said "a
different editor" about the same buffer.

**First: "the command builder deciding at runtime whether an argument is needed."** Upstream
decides nothing at runtime. `CleverFMotionAction` leaves `argumentType` at its `null`
default; the character is closed over inside the `CharSearch` the handler built, and
`motionType` is a per-instance `val` - `CharSearch.isInclusive` is `isForward`, so
**inclusivity comes from which key was pressed and never from the character**. `f` and `t`
are inclusive, `F` and `T` are not, and `dfa` is inclusive because `addAction` put an
already-inclusive motion into the slot `d` was waiting on: with an action present and a
`MOTION` expected, `addAction` wraps it as `Argument.Motion(action, null, forcedMotion)` - a
motion argument whose own argument is `null`. Upstream's own tests assert the three cases,
one each.

What is actually unportable is only that all of it happens inside one keystroke, because
`inputKeyStroke` pumps a nested AWT loop - `ModalEntry.activate` calls
`systemEventQueue.createSecondaryLoop()` and `loop.enter()`. `readKeys` returns first.

**Second: that a deferred read could not reach the operator, so `dfa` would behave as
`dta`.** It reaches it, and the mechanism is smaller than any of the three explanations
written for it. **A `readKeys` callback runs inside the keystroke that delivered the
character, and that keystroke has its own `finishedCommandPreparation` still to come** -
which runs any command builder that has just become ready. `addAction` from the callback is
the whole of it.

`DeferredExtensionMotionTest` is the probe, and two of its four tests are there because the
first explanation was wrong in a way that would have survived for years.
`continueVimExecution()` is a no-op here - it reaches the same
`finishedCommandPreparation`, which only executes a builder that is still `isReady`. And
`ExtensionHandler.WithCallback` is not required either: `myFun`, the caret-delta route that
gives easymotion's jump to an operator as an *exclusive* offset, is skipped twice over - it
is guarded by `!commandBuilder.hasCurrentCommandPartArgument()`, and it runs before anything
has moved the caret, so all of its branches are skipped anyway. `clever-f` declares
`WithCallback` because that is the honest shape for a handler that finishes later, not
because anything depends on it. **A mechanism nothing depends on is the kind of explanation
that outlives the thing it explains**; the way to tell is to take it out.

**Third: "neither a caret-moved nor a document-changed listener - a seam to write."** Half
of that was a seam and half of it was already there, one level down from where anybody
looked. `ChangesListener` has been in the engine all along, attached per document through
`VimDocument.addChangeListener` - which is exactly where IntelliJ's `DocumentListener` is
too - and the VS Code host implements it in `DocumentBuffer`. Only the cursor needed
writing, as `VimCaretMovedListener`.

**And that one is a comparison rather than a hook, which is Vim's own design.** IdeaVim
takes it off IntelliJ's `CaretListener`, which fires from inside whatever moved the caret.
Hooking the engine's `VimCaret.moveToOffset` would have been a half-answer - a caret also
moves through `moveToBufferPosition`, through a block selection replacing every caret at
once, and through the host adopting a mouse selection. Vim hooks nothing: it compares the
cursor against its last known position when it gets back to the main loop, which is why
`:h CursorMoved` says "not triggered when there is typeahead". So the host compares, once
per keystroke and once per selection it adopts - and `VimHost.handle` was already computing
`caretBefore` for Vim's `arrow_used`, under a comment saying "this host has none, so the
keystroke loop is where a caret move is visible".

**What the port found that no amount of reading would have: the session outlives the
extension.** Upstream constructs a `CleverFSession` per `CleverFExtension`, and IdeaVim's
tests get a new one per test; here it is a file-level `val` in a `@VimPlugin` file and
survives being turned off and on. Two of IdeaVim's own fixtures said so, and the second is
the instructive one: `f<CR>` with nothing to repeat found the *previous fixture's*
character, and `falfb` repeated a search that should not have existed - which left the `a`
meant for the prompt to be read as an append, and typed `lfb` into the buffer. Same shape
as `VimRedoBuffer` and `VimSearchGroupBase`'s companion object, both already recorded here.
`registerCleverF` resets, which is also the right behaviour: turning an extension on should
not resume what it was doing last time.

**Two small deliberate divergences.** The timeout is measured with the engine's monotonic
`nanoTime` rather than `currentTimeMillis`, because `g:clever_f_timeout_ms` is an elapsed
interval and `Time.kt` says in so many words which of the two that needs - a clock change
under IdeaVim's version makes a search that has just happened look hours old. And the
candidate marks take `:highlight CleverFDefaultLabel` when the user has defined it and the
host's own search-match colours otherwise, rather than the plugin's literal red.

**It will not take `f` from `sneak`**, which also remaps `f`, `F`, `t` and `T` to track the
direction `;` repeats in. Both use `putKeyMappingIfMissing`, so whichever is enabled first
keeps the keys; that is IdeaVim's behaviour too, and anyone who wants both maps the `<Plug>`
names by hand.

`visual-multi` was ported the commit before, and the estimate for *it* held: no new seam,
one large mechanical pass. What it found is in its own commit - `VimEditor.makePrimaryCaret`,
which the search for occurrences had needed all along, and a `readLine` that is modal input
rather than a command line.

**All 28 of upstream's portable extensions are done.** `matchit` and `VimEverywhere` are the
two that are not being ported, and that is settled.

`signature` is worth a note as the one port that did not follow upstream's
implementation at all. IdeaVim draws its mark icons as `RangeHighlighter`s on
IntelliJ's markup model, which no other host can follow; this draws them as Vim
*signs*, in a sign group of their own, which is what the real plugin does and what
`:h sign-place` is for. Both hosts then reach the gutter with code they already had.
When an upstream extension's body is IntelliJ-shaped, check what the Vim plugin it
ports does before concluding the feature is unportable.

`matchit` wants to know what a *token* is, so that `%` can jump between `if` and
`endif` and between HTML tags, and the one thing VS Code tells an extension about a
file's structure is where its symbols are - functions and classes, nothing smaller.

**Its size is a trap.** `matchit` is ~465 of the `doTest` calls the fixture harness
refuses - the largest single refusal bucket by a wide margin - so anyone listing what
is left will find it at the top and mistake it for the biggest available win. It is
not available. The number measures how thoroughly IdeaVim tested an extension this
host cannot have, not how much is left to do.

**`youcompleteme` was on that list twice over and should not have been**, and the
mistake is instructive. The reason given was that it edits `'lookupkeys'`, an
IntelliJ-only option - true of how it is written and not the obstacle. The obstacle is
that VS Code will not tell an extension whether the completion popup is open:
`suggestWidgetVisible` is a context key and context keys are write-only, which is why
`VsCodeInjector.lookupManager` answers null. But a `when` clause *can* read it, and the
whole extension is one sentence - `<Tab>` cycles the list instead of accepting from it
- so two manifest bindings carry all of it. Reading the file was what settled it; the
import list said `IjOptions` and the body said `injector.lookupManager`.

**`VimEverywhere` was built for this host and then taken out again, which is worth
recording so it is not built a second time.** Compare `youcompleteme`, which has the
same shape and was kept: the test is not whether the keys live in `package.json` but
whether what the manifest can carry is the whole extension or a fraction of it. It is four features. `h`/`j`/`k`/`l` in
any Swing `Tree` becomes nine keys under `listFocus` and works. `<C-W>hjkl` from
inside a tool window becomes twelve chords under `!editorTextFocus` and half works -
outside the editor it crosses into other panes, inside it the engine's own `<C-W>` uses
`focus*Group`, which stops at the edge of the editor area, so the obvious case of
`<C-W>h` from the editor into the file tree does nothing. `h`/`l` across a `JTable`'s
columns has no target at all: VS Code has no table an extension can bind into.

And the fourth is the one it is named for. `ToggleHintsAction` walks the Swing
accessibility tree from the root pane and labels *every clickable component in the
window* - tool window buttons, tabs, gutter icons, dialog controls - then clicks the
one you type. **Be precise about why that cannot come across**, because the loose
version of this claim is wrong: an extension can certainly draw labels over editor
*text*, with the same `TextEditorDecorationType` that `highlightedyank` uses, and that
is how every easymotion-style VS Code extension works. What it cannot do is touch the
workbench - there is no overlay API and no accessibility tree to enumerate, so the
activity bar, the tabs, the sidebar rows and the status bar are unreachable. An
editor-only version would be a different extension wearing this one's name.

Two of four, one of them half, and none of them the feature the name promises. That
was judged not worth shipping. What the attempt did leave behind is the `set <name>`
fix below, which was worth the whole detour.

**`NERDTree` and `VimEverywhere` are bundled but they are half an extension each, and
the half is the interesting part.** It is two things sharing a name. Six ex commands - `:NERDTree`,
`:NERDTreeToggle`, `:NERDTreeFind` - say nothing but "show me the file tree", and
those moved to the engine: IdeaVim wrote them as IntelliJ action ids
(`ActivateProjectToolWindow`), which was the only reason they could not travel, and
`injector.fileTree` is what they say now. Thirty *other* keys - `j`, `k`, `o`, `s`,
`d` - apply while the cursor is inside the tree, and those are not portable and are
not waiting on anything: **a key pressed in the sidebar never reaches an extension**.
`type` is the editor's command and the Explorer is not an editor.

So the VS Code half of those keys is `package.json`, which is a mechanism nothing
else in this port uses: declarative, fixed at install time, unable to be turned on by
`set NERDTree` or remapped by `g:NERDTreeMapOpenSplit`. The one thing still decided at
runtime is a `when` clause, and `vimperor.nerdtree` is it - set from
`VimHost.isExtensionEnabled`. That gate is not a nicety. `d` in the Explorer deletes a
file, and an ungated binding would arm it for everyone who installs the extension.
`NerdTreeManifestTest` exists to say so, and the stub host now checks that any binding
running a *VS Code* command is gated at all.

Eighteen keys have honest equivalents, the extra one being `<C-x>` cut (`filesExplorer.cut`). `x` stays close-directory. The other thirteen are listed
with their reasons in `NerdTreeManifestTest` - mostly depth-aware navigation (`p`,
`P`, `J`, `K`, `<C-J>`, `<C-K>`), which VS Code's list commands do not have, and
changing the tree's root (`C`, `u`, `cd`), which its Explorer does not allow.

**The gap the `VimEverywhere` attempt walked into was bigger than itself: `set <name>`
did not work on this host at all.** IdeaVim's documentation enables every extension that way
and `Plug` is the other route, for a config borrowed from Vim - but only `Plug` was
wired here, so `set surround` was `E518` and a config runs with errors suppressed, so
it failed silently for all twenty-two. `registerExtensionOptions` is what
`VimExtensionRegistrar` does for IntelliJ: a global toggle option per extension whose
listener enables and disables it. Two traps in it, both found by a red test. The
option is declared on `Options`, a Kotlin object that outlives an injector, while the
*listener* lives on the option group, which does not - so registering only when the
option is absent leaves every later host with an option nothing listens to. And the
loader writes the option back in both directions, because the engine's own `:Plug` and
`:packadd` reach `enableExtension` without passing through an alias at all.

`textobj-user` is the one exception to "two-line", and it says something about the
engine rather than about that extension: it registers Vimscript *function
handlers*, and the loader's teardown removes mappings and listeners by owner but
knows nothing about functions. So its adapter keeps a real `dispose`, and the VS
Code host has `VsCodeExtensions.TEARDOWN` for the same reason. Anything else that
registers by name will need an entry there.

**The last three to be bundled were all held up by the same thing, and it took two
different answers.** Each needed something only VS Code knows, and VS Code says all of
it over a promise while the engine is inside a keystroke and cannot wait. The two
answers are worth telling apart, because which one a case needs is decided by whether
the caller has to *return a value*.

**`yankring`: continue later.** Its `<C-P>` undoes the paste and re-pastes an older
entry, which needs `u` to have finished by the next statement. IntelliJ's undo is
synchronous; VS Code's is a command the host dispatches and cannot wait for -
`VsCodeInjector.undo` returns `true` immediately and holds the user's *keys* until it
lands, which is no help inside one mapping, so the re-paste landed on text the undo
had not removed yet.

`VimApplication.runAfterHostCatchesUp` is the seam: the work that has to see the new
document goes in a callback, and the host runs it once the commands in flight have
landed and every editor has been re-read - immediately, on a host whose edits never go
out of step, which is what IntelliJ's one-line implementation says. Two things a
caller learns the hard way, both of them the same lesson `readKeys` taught: whatever
the callback closes over is restored *after* it runs, so `undoAndRepaste` had to move
its register save inside; and the buffer is a different buffer by then, so nothing may
carry an offset across.

**`functextobj` (`am`, `aM`, `im`) and `classtextobj` (`ac`): know already.** These
ask `injector.psiService` where a function or a class begins and ends, and a text
object has to *return a range now* - continuing later is no use to it. So the shape
that fits is the other one: `DocumentSymbols` asks
`vscode.executeDocumentSymbolProvider` ahead of time - on activation, and after every
change to any open document - and `VsCodePsiService` answers from the cache.

The cache is honest about its one gap rather than papering over it: what is held
belongs to a document *version*, an edit invalidates every offset in it, and for the
moment between an edit and the language server answering these text objects decline.
A stale range would be worse. The refresh is debounced so that typing a word asks
once, and `Settle` exists only so the whole cache can be tested without an event loop.

What a `DocumentSymbol` does not carry is a body range, and the two rules
`VsCodePsiService.bodyOf` uses are the only things inferred rather than known: match
the braces backwards from the last `}`, or, when there is no brace, take the run of
lines indented more deeply than the definition. The second is not an approximation of
Python's rule, it *is* Python's rule, and it gets Ruby right from the other end -
`end` sits at the definition's own indentation, so it falls outside the run.

**`commentary` and `highlightedyank` are the pattern for the ones that are left**,
and a different one: their bodies were *not* engine-only, and the answer was not to
make them so. Toggling a comment needs to know that a comment is `//` here and `#`
there; a flash that fades needs a timer. Both are facts about the host, so the
engine names the capability - `injector.commentService`, `VimApplication.schedule`,
`VimHighlightingService.addSearchHighlighter` - and each host supplies it. In every
case both hosts already had it and neither exposed it, and `exchange` then needed
nothing new at all - the two seams those two added were the whole of its debt.

The engine has **no per-editor storage**, and `IjVimEditor` throws from `equals` so
it cannot be a map key either. An extension that kept state in IntelliJ's editor user
data keys it by `editor.getPath()` instead - see `exchange` and `multiple-cursors`.
The *hosts* have it, and a host may owe it: IdeaVim's `userDataCaretToEditor` mirrors
the primary caret's copy of `vimSelectionStart`, `vimLastColumn` and its position,
`vimLastVisualOperatorRange`, `registerStorage`, `markStorage` and `lastSelectionInfo`
onto the editor, which is how they survive a block Visual motion inventing a new primary
caret. This host mirrors one of the seven - `vimLastVisualOperatorRange`, on
`VsCodeCaret` - and reaches the same end two other ways: the block layout hands the new
primary the anchor and the remembered column outright, and `vimSelectionStart` falls back
to the caret's own lead offset. The three left - `registerStorage`, `markStorage` and
`lastSelectionInfo` - have not been needed by a test yet, and are named here so the next
one is found rather than rediscovered. See the note above on
the replayed fixtures.

A caret is a value the VS Code host holds, not a document marker, so **the engine's
edits have to move the other carets** - `VsCodeEditor.shiftCaretsAfterEdit`. IntelliJ
gets that from its document. Nothing needed it until `multiple-cursors` arrived,
which is also how one of IdeaVim's own replayed fixtures started passing.

A candidate is an extension whose *body* uses only the thin API and the engine,
whatever its registration does. Screen by compiling, not by grepping imports - the
two packages named `com.maddyhome.idea.vim.extension`, one in each module, make a
name filter useless.

`VimExtensionFacade` is in the engine now, which was worth more than any single
port: it is what an extension calls to register a mapping, and while it lived in
the plugin a portable extension still could not follow. Moving it unblocked
`camelcasemotion` and `indentwise` immediately, and `abolish` could not have
followed without it either - `executeNormalWithoutMapping` is what `cr{motion}`
uses to press `g@`. What stayed behind is in `VimExtensionFacadeIj.kt`
- the functions taking an IntelliJ `Editor` or `DataContext`, as top-level
functions rather than members, since Kotlin cannot add a member to an object from
another module. `inputKeyStroke` is the only one with a real reason to stay: its
unit-test branch reads IntelliJ's `TestInputModel`. Ex commands are
at parity outright: every one IdeaVim declares is either in the engine or declared by
this host - `:resize` was the last to move and `:actionlist` is the VS Code host's
own. `ExCommandsOnlyInIntelliJTest` asserts the empty list, in both directions.

**The extensions were never blocked on `getchar()`, and the two that read a key are
not blocked any more either.** The standing explanation was wrong in its details -
`getchar()` is a Vimscript function nothing here calls - but two extensions,
`surround` and `sneak`, did read a key through `injector.keyGroup.getChar`, which
*blocks* until one arrives. IntelliJ answers it by pumping a nested event loop; a
runtime with one thread cannot, so the VS Code host returned `null` and such an
extension silently did nothing.

`readKeys` in `vim-engine/.../extension/ExtensionInput.kt` is the answer, and it was
sitting in the engine already: modal input, which `ModalInputConsumer` routes every
keystroke through while a prompt is open, is a *non-blocking* read that both hosts
implement - it is how `:s///c` asks its question. Both extensions use it and both
are ported. Three things it has to get right, each of them learnt from a test going
red:

- **One session, however many keys.** Reading a character and then opening a second
  prompt for a tag name loses a keystroke in the handover - `ysiw<em>` arrives as
  `<m>`. So the caller supplies a predicate, and the prompt stays open until it says
  there are enough keys.
- **The work goes back inside a command.** IntelliJ refuses a document change made
  outside one, and the change no longer happens inside the keystroke that set one up.
- **`.` replays through `Extension.consumeKeystroke`.** A repeat re-runs the handler
  rather than the keys, so the keys the handler read have to be recorded and handed
  back - and the "this change was an extension's" marking, which
  `ToHandlerMappingInfo` sets after the handler returns, has to be restored after the
  callback too.

The cost is real: the extension returns before it knows what the user typed, and
continues a keystroke or two later.

What blocked the rest is where they live and how they register. They are in
`src/main/java/`, which compiles for the JVM only, and `VimExtensionRegistrar`
hangs off an IntelliJ extension point. Measured against `vim-engine` rather than
against `com.intellij` - which is the measure that matters, because IdeaVim's own
IntelliJ bridge lives in `newapi`, `helper` and `listener` and does not say
`com.intellij` - most of what is left is a single package away, and that package
is always `newapi`: a cast to `IjVimEditor` or `IjVimCaret` for something the
engine can now do itself. Nothing is left in that group.

**"Imports `newapi`" measures the import, not the debt.** `textobj-user` (489
lines), `targets` (808), `abolish` (786) and `textobj-indent` (279) were all on
that list, and none of them cost more than a handful of lines. The middle two cost
exactly one:
`(caret as IjVimCaret).caret.moveToInlayAwareOffset(...)`, where
`moveToInlayAwareOffset` is a member of the engine's own `VimCaret` and the cast
reached IntelliJ's `Caret` to call what the engine already offered. `abolish` cost
three - `editor.ij` twice and `VimPlugin.getVariableService()`, which is
`injector.variableService` - and `textobj-indent` cost two reads and a loop, where
it walked the carets through IntelliJ's `CaretModel.runForEachCaret` and wrapped
each one back into an `IjVimCaret` to hand to engine code. Open the file before
believing the estimate.

The inverse also holds, and it is the half that actually costs time. `yankring`
imports no IntelliJ at all and still did not compile for JS, because
`Math.floorMod` is `java.lang.Math` and needs no import. `argtextobj` was the same
story four times over: `Character.isWhitespace`, `Character.isJavaIdentifierPart`,
`Character.isJavaIdentifierStart` and six `assert` calls - `kotlin.assert` is
JVM-only - none of which appear in an import list. An import list overstates what
is IntelliJ-shaped and understates what is JVM-shaped.

**That held a third time, on the way out.** Moving the engine's own tests out of
`src/test` before deleting the plugin, `ParserTest` looked portable and used
`Integer.toBinaryString` and `Integer.parseInt` - `java.lang`, with no import to
give it away, so it compiled for the JVM and not for JS. In the other direction
`CommandParserTest` had four `com.intellij` references in thirty tests and is not
portable at all: it uses `doTest` and `c` off `VimTestCase`, which carry no
`com.intellij` import either. Both were found by compiling, not by reading.

The engine already answers most of those: `isVimWhitespace`, `isIdentifierPart` and
now `isIdentifierStart` in `helper/Characters.kt` are the JDK's own rules spelled
out for both targets, and `StrictMode.assert` is IdeaVim's idiom for an internal
invariant. Look there before writing an approximation.

### Vim's message line is a status bar item, and the output panel is not it

**`E486: Pattern not found` used to open the output panel over the editor.** Every mistyped `/`
did it, for one line of text, because the host's sink called `show()` on the output channel for
anything it was told was an error - and the method actually named for the status bar wrote the
message into the *mode indicator's tooltip*, which nobody hovers. So the one path built for this
displayed nothing, and the fallback took over the screen.

`MessageLine` is the whole of the fix and its shape is Vim's: the bottom row is the command line
while one is open and the last message the rest of the time, so all three of `MessageSink`'s
methods write to one status bar item and the last one wins. That is what makes a failed search
read correctly - the engine says `/pattern`, then `search hit BOTTOM, continuing at TOP`, then the
error, and it is the error the user is left looking at.

**Three things that are not obvious about a status bar entry.**

- **`$(name)` in the text is drawn as an icon**, and VS Code offers no escape for it. A search for
  a literal `$(` is ordinary, and its failure would have been reported with a picture in the middle
  of the pattern. A zero-width space after the dollar stops the parse and is invisible.
- **The background takes exactly two colours** - `statusBarItem.errorBackground` and
  `statusBarItem.warningBackground` - and ignores anything else. That is why the API declaration
  takes a `ThemeColor` rather than a string.
- **One row, so a message is flattened and cut**, with the whole of it kept in the tooltip. A line
  break becomes a space rather than nothing, because running the two sides together invents a word.

**The engine's legacy one-liner carries both kinds down one path**, which is the only place a
decision was needed. `showStatusBarMessage` predates the split into `showMessage` and
`showErrorMessage`, so `"1 match on 1 line"` and `"E486: Pattern not found"` arrive spelled the
same and the text cannot say which is which. `isError()` can, and it is not a guess about wording:
`KeyHandler` clears it at the top of every keystroke and the engine sets it immediately before each
of those errors. Matching `^E\d+:` instead would have been a rule about Vim's prose.

**What the output channel keeps is the log; what it loses is the right to open itself.** Every
message still goes there - a message line cannot be scrolled back, and that channel is what a bug
report gets pasted out of - but a panel that was hidden when the command ran is hidden after it.
`OutputChannelPanel` keeps its `show()`, and that is the line: `:registers` is output a user asked
for, and an error is not.

The command line clears the message when it *opens*, not on every redraw, and the difference is a
test: `/pattern` reports three times while its own prompt is still open, so a clear on every draw
would leave the row empty after every search.

**One hole is left, and it is the same one.** `StatusBarPrompt` writes the typed command straight
into an item, so a `$(` typed at a `:` or `/` prompt still renders as an icon. Same one-line fix;
not applied there because the bug was reported against the message and that item has tests of its
own.

### The config is watched by VS Code's own watcher, which does leave the workspace

**`workspace.createFileSystemWatcher` is usually described as a workspace thing and is not.** A
`RelativePattern` carrying a base directory may name any absolute path - that has been true since
1.64, and `engines.vscode` here is `^1.85.0` - so `~/.vimperorrc` is watched by the same mechanism
VS Code already runs for the workspace, with no polling, no `fs.watch` and nothing per-platform.
A non-recursive pattern naming one file is the cheap case; a recursive watch of a home directory
would have been an expensive way to ask the same question.

**What is watched is every path a config could arrive at, not the files that loaded.** A family
gaining a file changes what runs, and so does one losing it, so the watch covers every candidate
rather than the ones in force. `vimRcPaths` is that list, and whether a change actually happened is
settled by re-running `vimRcFilesToLoad` and comparing the paths *and* their texts.

**`'vimrcreload'` is read fresh every time, which is the only way it could work**: the option is set
by the file it governs. `none` is answered by `pathsToWatch` returning nothing, so the watchers are
never created rather than created and ignored.

**Its values are `none`, `prompt`, `autoreload` and `autorestart`, and there are four because `auto`
could not say which of the two things it did.** The spelling is Vim's and worth knowing before
adding another: **no option value in this engine contains a separator of any kind** - `lastline`,
`onemore`, `unnamedplus`, `startsel`, `localoptions` - so a multi-word value is squashed lowercase,
not kebab, snake or camel.

**A notification cannot carry a checkbox either**, which is the same limit as the tooltip and the
same `MessageItem` with its two fields. An **Always Reload** button was built in place of one and
**taken out again**, which is worth recording so it is not built a second time: a label that says
"always" is read as a preference that persists, and this one could only last as long as the
extension host - so it promised something the mechanism could not keep. The honest version of "stop
asking me" is in the config, where it does persist, and it was already there:
`set vimrcreload=autoreload`.

**And a notification cannot be taken down by the extension that showed it**, which is the third
thing in this family and has the same cause: a notification is a message and buttons. There is no
handle - `showInformationMessage` answers with a `Thenable`, and "dismissed" in VS Code's own words
means the *user* dismissed it. `withProgress` at `ProgressLocation.Notification` is the one
notification that goes away by itself, and it carries a Cancel button and no other, so it cannot
ask anything.

So a question still on screen when `Vimperor: Reload Config` runs stays there, and what is fixed is
the press rather than the notification: `VimrcWatch.generation` moves whenever the matter is settled
- every route goes through `remember` - and an answer from an older generation does nothing but say
so. The one that makes it worth having is Restart, which arriving after a reload by hand would look
like the editor restarting itself for no reason.

**`vimperor.reloadConfig` is one declaration answering two surfaces**, which is the economy worth
knowing before writing a second mechanism for either. A `contributes.commands` entry puts it in the
Command Palette under its title; and because `:actionlist` reads `commands.getCommands`, a command
this extension *registers* is in that list too - so `:action vimperor.reloadConfig` works with
nothing else written. The command tells `VimrcWatch` what it loaded, or a reload done by hand would
leave the watch's baseline behind and the next unrelated save would ask about an edit already
applied.

**Reload is IdeaVim's `reloadIdeaVimRc`, and the one line that matters is the one that is not
`loadVimRc`.** Mappings made while the config runs are owned by `MappingOwner.IdeaVim.InitScript` -
`MapCommand` decides that from `executingIdeaVimRcConfiguration` - and the first mapping registered
for a key wins, so without dropping them a reload *accumulates* and a changed right-hand side never
takes effect. A `:nmap` typed by hand is `IdeaVim.Other` and must survive; the two tests are a pair
and the second is what stops the easy wrong implementation of dropping everything.

**What a reload cannot do is revert an option**, which is Vim's `:source` and not a gap here - the
file says what it sets and says nothing about what it no longer sets. That is why the dialog offers
`workbench.action.restartExtensionHost` as well, and why the README says so rather than leaving it
to be discovered.

**The policy is in `VimrcWatch` and only the three lines that create watchers are in
`Extension.kt`**, because that file is the one nothing but `activate-in-a-stub-host.js` loads. The
debounce is there too: one save is two or three events, and the text is compared against what was
last loaded so that a format-on-save which rewrote the file identically asks nothing.

### Every config family is read, and the last one wins

**Vim and IdeaVim each read one file; this host reads one from each family**, least specific first -
`~/.vimrc`, then `~/.ideavimrc`, then `~/.vimperorrc` - and the last one read wins a conflict. There
is no option and no setting: it is simply the rule.

The order is the old search order read from the other end, which is the argument for it. The
preference that made `~/.vimperorrc` the file to look for *first* is the same preference that gives
it the last word when all of them run. `findVimRc` is gone, because nothing needed "which one file
wins" any more.

**Why diverge at all**: Vimperor is the third program to read these files rather than the first.
Somebody arriving with a `~/.vimrc` and a `~/.ideavimrc` has two configs that each say something
true about how they want to work, and taking only the most specific one threw the rest away in
silence. The cost is the mirror image - a `~/.vimrc` kept deliberately separate now also runs - and
that is the trade this fork has chosen.

**It was briefly a VS Code setting, `vimperor.loadAllConfigs`, and that was wrong on a rule worth
writing down: nothing about how Vim behaves is configured outside the `*rc` files.** The two
settings that remain are not Vim behaviour - `vimperor.trace` is a diagnostic and
`vimperor.escapeReturnsToEditor` is a keybinding's `when` clause in all but name. Anything that
answers a question Vim has an answer for belongs in the config, and if an option cannot be read
early enough to govern itself then the behaviour is not an option: it is the rule.

**What stays the same, and each is a test that does not discriminate.** Within a family the first
spelling wins, because `~/.vimrc` and `~/_vimrc` are two names for one file rather than two files to
run. And `IDEA_VIM_CUSTOM_VIMRC` is read alone: a path named outright is an instruction rather than a
preference, so layering others under it would be the opposite of what was asked.

**The watch had to learn to count past one, and that is what the user reported.** `settle()` compared
the single winner against what was loaded, so a change to any other file was silence - which is why
editing `~/.ideavimrc` with a `~/.vimperorrc` present did nothing visible. All ten paths were watched
all along; two of the three families could never produce a question. The baseline is the list of
files that ran, with their texts, so any of them changing is a change to what is running.

The question names the files that moved rather than every file in force - with three configs running,
"your config changed" leaves the reader to guess which - and tells a file *joining* the set apart
from a file being edited, because the answer to the first may be a file the user has never opened.

**One config that throws must not stop the ones layered over it**, so `executeFile` is wrapped per
file rather than once around the loop. That is the reason the function already had for carrying on -
a user with a typo in one line still wants the other twenty - applied to files instead of lines.

**Three existing tests had to be rewritten rather than kept**, which is the tell that this is a
behaviour change and not a refactor: they asserted that the shadowed file "must not have run as
well". They assert the order now - both run, and the preferred one runs last - which is the same
preference they were written for.

### `HideAllWindows` reads the layout from a `when` clause, because nothing else will say

**VS Code answers no API about its own workbench.** Whether the sidebar, the panel or the auxiliary
bar is showing is not in `vscode.d.ts` at all - checked against 1.138.0, where the only layout read
is `vscode.getEditorLayout` and that is editor *splits*. IntelliJ's `HideAllToolWindowsAction` asks
its tool window manager which windows are visible, hides those and remembers their ids; there is
nothing here to ask. So this alternated between closing all three and opening all three, and a panel
deliberately left closed came back with the sidebar.

**The third use of the `when`-clause trick, after `youcompleteme` and `Alt+Z`.** `sideBarVisible`,
`panelVisible` and `auxiliaryBarVisible` are context keys - unreadable by an extension, readable by
a keybinding - and `:action HideAllWindows` ends in a keystroke, because `<CR>` at the command line
is a manifest binding. So that one binding is split into its eight combinations, each carrying the
three bits in its arguments, and the reading is taken at the instant the key was pressed: a fact
about the layout a moment before the action runs, not a belief that drifts. `vimperor.key` already
read either a string or an object with a `key`, so the handler barely changed.

**Consumed on use, and that is the part that took a red test to get right.** A mapping replays
`<CR>` through the engine rather than through the keybinding, and `<Action>(HideAllWindows)` presses
no key at all, so both arrive with nothing fresh. Keeping the last reading instead looks harmless
and is not: one that still claims the sidebar is open would hide an already-hidden sidebar, remember
it, and answer the same way for ever - **it would never restore again**. With no reading this falls
back to the alternating latch, which is wrong less often and is at least predictable. The latch is
kept in step by the readings, so the two do not disagree about which half of the cycle it is in.

**The direction is "is anything showing", not a flip**, which is IntelliJ's rule and is what makes
it self-correcting: open something by hand and the next press hides it rather than treating the
press as a restore. Nothing is remembered about *why* an area is open.

**The restore opens absolutely.** It used to send the three `toggle*` commands, on the
reasoning that a toggle does not steal focus where `focus*` opens the area *and* puts the cursor in
it. That traded away the wrong risk - a toggle is only right if the area is in the state you left
it in, so opening the panel by hand while everything was hidden meant the next press *closed* it.

**And the toggle would not have saved the focus either, which is the half of that sentence that was
wrong.** It said the focus a `focus*` takes "is given straight back with
`workbench.action.focusActiveEditorGroup`", and it is not: `:action HideAllWindows` with the Output
panel among what it had hidden put the cursor in the panel, every time. Two readings of VS Code's
own source say why, and the second is the one that matters. `workbench.action.togglePanel` really is
nothing but `setPartHidden`, with no focus call in it - but `setPanelHidden(false)` ends in
`openViewContainer(panel, id, /* focus */ true)`, reached exactly when the panel has no active
composite, which is the state hiding it leaves behind. **So every way of showing a closed panel
focuses it**, and `focusPanel` differs from the toggle only in focusing it a second time. And
`openViewContainer` is `async` and *nothing awaits it*, so that focus lands a turn or more after the
command that started it returned - after every command dispatched beside it, the
`focusActiveEditorGroup` included. It ran, and then the panel took the focus off it.

So the restore asks for the editor twice: once now, which is all the sidebar and the auxiliary bar
need because they focus while their command runs and which leaves no flicker when the panel is not
among what is being restored, and once after the workbench has settled. Asking twice is free -
focusing an editor that already has the focus does nothing - and there is nothing to wait for
instead, because **VS Code tells an extension nothing about what has the focus**: no event, no
reader, not even for its own parts. The delay is the one number in this that is a guess rather than
a reading, which is why `WorkbenchPress` carries the two lists and the executor's half is one line:
the decision is where a test can see it, and the `setTimeout` is not.

**Zen Mode was looked at and is the wrong tool.** It does remember and restore the layout, which is
the feature, but its defaults are full screen, centred layout, hidden line numbers and a hidden
status bar - and the status bar is where the mode indicator and the message line live.

**What splitting a binding costs, for the next one.** Eight `when` clauses have to be *exhaustive*
- a combination with no binding is an Enter that does nothing at all - and each argument has to
agree with the clause written beside it, which no reader can check by eye. Both are asserted against
the real `package.json`. And `KeybindingManifestTest.declaredKeys` read `args as? String` only, so
the moment Enter took the object form `<CR>` was reported as a key this extension never asked for;
anything reading the manifest has to accept both shapes, exactly as the runtime handler does.

### A buffer is keyed by its document, and the wrapper is not the buffer

**`:set syntax=html` in one document turned every open file into HTML.** Titled files included, and
`'filetype'`, `'expandtab'`, `'tabstop'`, `'shiftwidth'` and `'softtabstop'` were going the same way
without anybody noticing, because those are usually the same in every file anyway.

The cause is one map. `EditorKeyedStorage` held buffer-scoped data in a `Map<VimEditor, ...>`, and
`VsCodeEditor` has no `equals`, so the key was the *wrapper object*. VS Code hands out a new
`TextEditor` every time a hidden tab is shown, `VimHost.editorFor` replaces the wrapper, and from
then on `isLocalToBufferOptionStorageInitialised` answered **false** about a buffer that had been
open all along. `initialiseLocalToBufferOptions` believed it and copied every local-to-buffer option
from the global values - and `:set` on a local option writes the global value as well as the local
one, which is Vim's own rule so that a new buffer inherits it. So the global said `html`, and each
tab took it as it was looked at.

**The wrapper is the window; the document is the buffer.** Keying by `VimEditor.getPath()` -
`scheme://path`, which is what `VimHost.editorFor` already keys its editors by, and what marks
already depend on - makes a replaced wrapper find the buffer it has always had. It also makes two
views of one file share one set of buffer-local options, which is what "local to buffer" means; that
costs nothing here, because this host keeps one editor per document and cannot tell two views apart
in the first place. Window and tab data stay keyed by the object, because a replaced wrapper really
is a new window - that is why `register` initialises it from whichever editor was active, and why
`'relativenumber'` from a config survives a tab switch.

**`VimHost.forgetDocument` drops the buffer with the file**, for the same reason it drops the wrap:
reopening a file is a new buffer in Vim and takes its local options from the globals afresh, and
keeping them would answer for a file out of a memory of the last time it was open.

**And the first fix was not enough, because `onDidCloseTextDocument` does not mean closed.** VS
Code's own words: it fires when a document "is disposed **or** when the language id of a text
document has been changed". VS Code detects the language of an untitled buffer on its own, so typing
Java into a new tab fired this host's `forgetDocument` - and every line of it ran against a buffer
that was open, on screen, and about to be typed into again. `:set syntax=sql` in a second tab then
turned the first one into SQL, because its buffer had been forgotten and switching back
re-initialised it from the global value `:set` had just written. `'wrap'` was being thrown away the
same way, and had been since before any of this.

`TextDocument.isClosed` separates the two and is exact rather than a heuristic, which the extension
host source settles: a real close disposes the document data and removes it from the collection
*before* firing, while `$acceptModelLanguageChanged` fires remove and add around the **same**
undisposed object. The symbols are forgotten either way and are the one thing that really is stale -
a file that is now Java has the symbols of whatever it was before.

**Three existing tests had to be corrected to keep passing, which is the tell.** They called
`forgetDocument` on a document whose `isClosed` was false - a close nothing in VS Code produces. A
fake that answers the way the editor answers is the whole reason this was catchable; see the same
lesson under `'wrap'`.

**The second half was `getEditors(buffer)` answering "all of them".** That is what the engine asks
before reporting a local-to-buffer change, so every `:set` ran every language, filetype and indent
listener against every open file. It was wasted work rather than a wrong answer - each editor then
read its *own* effective value and did nothing - which is exactly why it survived, and why the test
for it asserts the seam rather than a side effect.

**Three of the five regression tests do not discriminate, and that is worth knowing before trusting
a green suite.** `:set` writes the global value too, so a test that sets an option and then replaces
the editor reads the right answer either way; only a *second* buffer, or `:setlocal`, can tell the
two apart. The two that fail without the fix are the reported repro - untitled buffer, `:set
syntax`, switch to a file that was already open - and a `:setlocal shiftwidth` that survives its
editor being replaced.

### The gutter starts at VS Code's answer, not at Vim's

**Vimperor turned line numbers off in every file it was opened in**, and had since
`'relativenumber'` was written. VS Code numbers the gutter out of the box, Vim's `'number'` defaults
to off, and this host pushed Vim's answer onto the editor at registration and after every keystroke.
Nobody had typed `set nonumber`, so nobody could type `set number` to undo it - a VS Code user's
config does not mention the option at all, because VS Code has never needed telling.

It is the `'wrap'` lesson with the sign reversed - Vim wraps and VS Code does not; VS Code numbers
and Vim does not - and the rule it turns on was already written down here: **where the value lives
in the editor, the editor's answer is the default and Vim's is not.** `seedLineNumbers` is
`seedIndent` for the other pair, with the same three properties: once per editor, so `:set nonu`
survives the next key; skipped when the option's global value has moved off its default, which is
how a config still wins; and read *before* anything is applied, because an apply that went first
would have written Vim's default and left the seed reading this host's own answer back.

**Two traps, both of which the indent seed had already met and one of which is new.** Seeding one
half of a pair fires the engine's change listener, so `applyLineNumbers` has to be held off by the
same `seeding` flag `applyIndent` uses - otherwise seeding `'number'` writes the gutter from a
still-unseeded `'relativenumber'` and flattens a relative editor to absolute one line early. And the
global read has to name the editor: `OptionAccessScope.GLOBAL(null)` is what `seedIndent` uses and
it *throws* for a local-to-window option, because a window-local option keeps its global value per
window - which is exactly how `set nu rnu` in a config reaches a file opened later.

**`TextEditorLineNumbersStyle` has a fourth value that this host must not declare.** `Interval = 3`
draws every tenth number; it was added to the enum after 1.85, which is `engines.vscode` and the
`@types/vscode` that `checkVsCodeApiDeclarations` checks against, so naming it fails the build. An
editor can still be in that state because a user setting put it there, so `applyLineNumbers`
recognises it by exclusion - numbered, but neither plain `On` nor `Relative` - and leaves it alone
when Vim asks for `'number'`, which it already satisfies.

**Seven of the ten tests pass without the fix, and that is worth knowing before trusting them.**
Only three discriminate: the editor that keeps the numbers it had, `:set number?` answering from the
seed, and the interval gutter. The rest assert that the seed is a starting point rather than a floor
or a ceiling - `:set nonumber` still empties a seeded gutter, `:set number` still fills an empty one
- which is the half a future change is most likely to break.

### `window.activeTextEditor` is not an answer a keystroke can rely on

**A key that arrived while VS Code was answering `null` for its own active editor was written into
the file as text.** `0` in Normal mode put a zero in the buffer and moved no caret; a `/` typed into
`:%s/ /1/` landed in the document instead of the command line. Two reports, one cause.

`Extension.kt`'s `type` handler read `window.activeTextEditor` and nothing else, and its answer to
no editor was `commands.executeCommand("default:type", arguments)` - under a comment saying "handing
the key back to VS Code is better than swallowing it". That is true in Insert mode and **ruinous in
every other mode**, because `default:type` *inserts*. Vim's answer to a key it cannot place is a
beep, never an edit.

**The field was already known to be unreliable, twice over, in this host's own comments.**
`activeEditorChanged` says "VS Code reports the active editor changing to null and back when focus
goes to a panel and returns", and `startupEditor` says it "is often null at exactly the moment the
`.ideavimrc` should be read". Neither note had been carried across to the keystroke path. **VS Code
runs `type` only when a text editor has the keyboard**, so a null arriving there is a stale answer
rather than a true one - and the last editor this host handled a key in is the editor that still has
the focus. `VimHost.editorForKeystroke` is that note, and `vimperor.key` reads it too: a named key
was *dropped* in the same window, so an `<Esc>` could leave the mode where it was.

It is deliberately not `lastActiveEditor`, which is a different fact - what `BufLeave` will name, and
which has to go null when focus leaves the editor area. The flicker is the thing that field is *for*.

**And the third one in this family was the window reporting a caret the prompt owned.** A trace of
`V` `:` `s/-` says it in two lines: the `'incsearch'` preview pushed a collapsed caret at the match,
column 8, and the window reported one back at column **7** attributed to *the keyboard*. That is not
the host's own echo, so `selectionChanged` adopted it - the engine's caret followed to 7, was pushed
there, and the window can report that again. Worse, a report carrying a *non-empty* selection reaches
`followSelectionIntoMode` and `KeyHandler.reset`, which **closes the prompt**, and then whatever is
typed next is the editor's. The user's buffer came back with two characters typed over a selection.

The echo check written for the earlier version of this - "the incsearch preview's selection, pushed
while `:` was open, came back as a change the user made" - only recognises a report *of what this
host pushed*. This one was a report of something else, so it went straight past. **While a prompt is
open there is no user caret to adopt at all**: the buffer's caret is the preview's, borrowed to show
the match and put back by `restoreCaret`, and Vim's command line owns the cursor outright - a click
is not a thing that can happen to Vim's. So the whole event is ignored until the prompt closes, which
also means a click into the text no longer dismisses it; `<Esc>` does, as in Vim.

Both tests discriminate, and the ablation is what named the mechanism rather than the symptom:
without the guard the collapsed report is `adopted` and the one carrying a selection is `adopted, and
the mode followed it to VISUAL` - the reset, in the outcome string.

**The fallback traced no line, and that is why this took two round trips to find.** The report it was
finally caught in is a trace with `<Esc>` in it, six cursor-move echoes after it, and then **no entry
for the key the user pressed** - followed by a document that had changed. A key that is absent from a
log reads as a key that was never sent. `traceLine` writes both cases now.

**Only the stub host can test this.** The field, the handler and the fallback are all in
`Extension.kt`, which no unit test loads; `activate-in-a-stub-host.js` sets
`window.activeTextEditor` to `undefined`, presses `0`, and asserts that the caret moved, the text did
not, and `default:type` was never dispatched. The three tests in `VimHostTest` cover the invariants
the field owes it: it survives a null, it is set by the first keystroke, and it goes with its
document - on a real close only, which is the distinction `forgetDocument` already turns on.

### The Output panel is a text editor, and this host adopted it as a buffer

**The caret jumped into the output window and the keys followed it there.** `gg` scrolled that panel
to its top, `V` selected its first line, and `x` deleted from it - in a document that was growing
under the caret, because the trace is written there.

**The same field, read the other way round.** The section above is about `window.activeTextEditor`
answering *less* than the truth; this is about it answering more. The Output panel is a text editor
as far as the API is concerned, and that field names it the moment the panel takes the keyboard -
scheme `output`, path `extension-output-<publisher>.<name>-#1-...`. Every door that took a
`TextEditor` from VS Code handed it to `editorFor`, which is what **registers** an editor with the
engine and so makes it the one the engine considers focused. From there it is not a near miss: the
panel is in `editors`, so every flush pushes a caret into it, `'hlsearch'` paints it, and
`applyEditorOptions` writes Vim's gutter and indent onto it.

`VimHost.isBuffer` is the whole fix and it is one comparison. What took the thought is where to put
it, and the answer is that there are **five doors**, not one: the activation, a keystroke, `Alt+Z`,
either paste, and startup. `editorFor` cannot be the choke point - it has to return a
`VsCodeEditor`, and there is nothing to return for a non-buffer - so each door asks. A throwaway
wrapper was considered and is not enough: the mode is global, so `V` in the panel would still put
the *window* into Visual mode even if nothing were registered.

**A key pressed there is refused rather than redirected**, which is the one judgement in this.
`editorForKeystroke` has three answers where it used to have two: an editor that is a buffer, the
remembered editor when VS Code says null, and **null** for a non-buffer. Falling back to the
remembered one there would be worse than the bug - VS Code really is saying which editor has the
keyboard, and driving a file off screen beats nothing only if you cannot see either. `type` hands
the character to `default:type`, which is a no-op on a read-only panel; a named key is dropped.

**It names the one scheme to refuse rather than listing the ones allowed**, deliberately. Everything
else VS Code shows in a text editor is a buffer somebody navigates, the read-only ones included -
the `git:` side of a diff, `vscode-userdata:` settings, the untitled document `q:` opens - and Vim's
motions have to work in all of them. `OUTPUT_SCHEME` is one constant now, because the two trace
listeners already skipped that scheme for a related reason: the trace is written there, so tracing a
write to it writes another line.

**The cosmetic half is `refreshMode`**, which wrote the caret *shape* onto `activeTextEditor` - a
Vim block caret drawn in the panel. It reads `editorForKeystroke` too: the shape is the mode
indicator, and a mode is a thing only a buffer has.

**All three tests discriminate, and the stub host's is the one that names the bug.** Ablated, it
fails on `a key pressed in the Output panel edited the panel` - the file was untouched and the panel
had taken the keys, which is the report exactly. `VimHostTest` covers the two host-side facts: the
activation is refused, and `editorForKeystroke` answers null for the panel. The stub's `outputEditor`
had to grow from a document and a scheme into a whole editor for that: a stub too thin to be driven
would have failed the scenario by throwing, which is not the same as failing it for the right reason.

### A selection change with no `kind` is not this host's own writing

**A character typed in Insert mode appeared at the end of the line and the caret jumped after it.**
The trace has the whole of it in four lines: three selection changes at columns 37, 32 and 28 - a
word at a time, which is `Alt+Left` - each one `ignored, not attributed to the user`, and then `'ё'`
inserted at the offset the engine still believed in, 43, with the caret pushed after it. Two
symptoms, one stale offset.

**`TextEditorSelectionChangeKind` is weaker than its name**, and VS Code's own mapping is the whole
argument: `case "keyboard": return 1; case "mouse": return 2; case "api": case "code.jump": case
"code.navigation": return 3` - and **no default**. A cursor command is the default. `cursorWordLeft`
sets the source to `moveWordCommand`, plain arrows pass no source at all, and `type` is the only one
of them that says `keyboard`, which is why the field reads as "the user" for typing and for clicking
and for nothing else. So "no kind" means *VS Code is not saying*, and this host read it as "this host
did it" - the comment said so outright, "an edit moving its own caret, or an extension writing
`TextEditor.selections`, and both of those are this host's own writing coming back". Half true, and
the other half is every caret move made with a chord `package.json` does not claim.

**So the question is "did I", which VS Code cannot be asked and the host can answer itself.** Three
ways, and the first two are the new ones:

- **An edit of this host's in flight.** This is the report the `kind` check was really written for -
  the one that made `O` open a line above and leave the caret below it - and the window is exact
  rather than hopeful. `MainThreadDocuments` takes the version it has *sent* the extension host as
  the version the extension host knows, in the same handler that sends it, so the editor-properties
  delta carrying the shifted cursor goes out in the same main-thread task as the edit - the task
  whose reply resolves `TextEditor.edit`'s promise. The report always arrives before the push.
  `DocumentBuffer.writing` is that window, counted rather than flagged, and cleared on rejection too
  for the reason written on `Thenable.then`.
- **A reveal of this host's.** `revealLikeAClick` sends the cursor one column along and back, because
  neither cursor command reveals a cursor that has not moved, and `_moveToSelect` keeps the anchor -
  so in Visual mode the step arrives looking exactly like a selection widened by a column, which is
  the symptom an old test had recorded against the blanket rule. Adopting it is not cosmetic either:
  a caret taken from the window takes the window's column as the one `j` and `k` aim for, so `$` then
  `j` would stop following the longest line. `cursorMovesAsked` is the record of having asked.
- **An echo of what was pushed**, which `syncCaretsFromEditor` already recognised.

**The record of having asked needed a lifetime, and that is the part that cost a round.** It was
first written as a capped list - the reasoning being that a flush cannot clear it, since `zs` and
`ze` ask for their steps *during* a keystroke and the flush that ends that keystroke would throw the
asks away before the reports arrived. A cap bounds the list and does not bound the *lie*: an ask
answers for one position, so an unanswered one silences that column for as long as it sits there.
**The stub host caught it** - a `zs` three hundred lines earlier had left an ask for offset 4, and
the new scenario's `Alt+Left` to column 4 was ignored by it, which is the reported bug reproduced by
the fix for the reported bug. The asks are dropped when a key arrives instead: a key is a user action
later than anything this host asked the cursor to do, and VS Code sends an editor's properties within
the task that changed them.

**All four parts discriminate, and the ablations are worth recording because three of the four are
guards rather than fixes.** Without the rule: seven tests and the stub host. Without the
edit-in-flight guard: the `O` test. Without the reveal guard: the two reveal tests and the Visual-mode
one. Without the per-keystroke lifetime: the staleness test and the stub host.

**And a test that holds an edit must release it before it asserts.** `FakeEditor.holdEdits` was added
for this - `resolved()` answers inside `edit` and closes the window before anything can look into it,
which is why nothing had ever covered that report - and the first version of the test asserted while
the edit was still held. Under ablation it threw there, left the keystroke half finished, and took
`PortedExtensionsTest`, the fixture replay and `VsCodeUnimplementedTest` down with it: `KeyHandler`
and the engine are global, so a test that dies mid-command is not a test that only fails.

### Reading IdeaVim's commits for fixes worth taking, and the four reasons most are not

`upstream` is read-only and is kept to read from, and the engine is shared, so upstream's bug fixes
are free money. The useful filter is `git log upstream-master..upstream/master -- vim-engine/`: of
106 commits in that range, **32 touched the engine and 8 were worth taking**. Everything below is
what the other 24 turned out to be, because the shape of the refusals repeats and re-deriving it
costs an afternoon.

**Apply with `git apply --3way`, not `cherry-pick`.** The Maven rename lined the paths up again, so
an engine-only patch applies straight: `git show --format= <sha> -- vim-engine/src/main/kotlin | git
apply --3way -`. Restricting the pathspec to `vim-engine/` is the point - upstream's own tests live
in `src/test`, which is frozen fixture data here, and its plugin half does not exist.

**Four reasons to refuse one, and the first two are the ones that look like wins.**

- **The fork is ahead.** `CommandLineCompletionType` here has `ACTION` and `OPTION`; upstream's two
  commits adding `:action` completion arrive at less than this fork already had. Check the file
  before reading the diff.
- **The fork has rewritten it.** `:tags` is `com.github.neshkeev.vimperor`'s own command and prints a
  path where upstream prints line text, so upstream's out-of-range `getLineText` fix has nothing to
  land on. And `VimMarkServiceBase` still has `adjustPositionForDelete(delStartOffset, ...)` where
  upstream has restructured to `adjustVisualMark(changeOffset, oldLength, newFragment)` - so
  VIM-4318's column refinement needs the restructure first, and that lives in a different range.
- **The seam exists and this host cannot fill it.** VIM-1894 extends a line-wise selection over
  closed folds, and `VsCodeEditor.getCollapsedFoldRegionAtOffset` answers null because VS Code will
  not say which folds are collapsed. VIM-2524 and VIM-4331 reindent through the language's
  formatter, which here would be a command and a promise. VIM-720 filters `:sethandler`, whose
  conflicts are `package.json`'s here. Porting any of these adds a `= null` default nothing
  overrides.
- **The runtime cannot.** VIM-4341 moves the search count onto a background thread. Kotlin/JS has
  one.

**And one trap that is the reverse of the import-list one already recorded here.** `%` in an empty
document is an `IndexOutOfBoundsException` upstream and *nothing at all* here, because **Kotlin/JS
does not bounds-check string indexing**: `""[0]` is `undefined` and `charCodeAt(0)` is `NaN`. An
out-of-bounds read in `commonMain` is a crash on the JVM and a silent wrong character on JS, so a
test written on this host cannot fail. Take those fixes anyway - `:vim-engine:jvmTest` is half the
engine's coverage - and say in the commit that the test does not discriminate.

**The thin API is not a JetBrains-only surface here**, which is easy to assume and costs real bugs:
every bundled `@VimPlugin` is written against `com.intellij.vim.api`, and `ReplaceWithRegisterNew`
goes through `CaretTransactionImpl.replaceText`. Two of the eight taken were in `thinapi`, and one
of them was deleting text.

**What is left is features rather than fixes**, and each is a decision: `|` to chain ex commands
(VIM-748 - ANTLR grammar, an `@ExCommand` field, and `engine_ex_commands.json` regenerated), the
`:function` command, `:help` generated from command annotations with descriptions on 349 commands,
the `keylog` extension, Replace-mode paste, and VIM-1153 - which replaces `.` with a recorded
keystroke replay through a new `VimRedoBuffer`. That last one is the biggest and the best measured:
`.` is what the replayed corpus covers most heavily, so the fixtures are the gate on it.

### `G` and `zz` both centre a line, and Vim tells them apart with one flag

**`G` on the last line left it halfway up the window with blank rows under it.** The cause is a rule
that is right and a port of it that took half: `scrollCaretIntoView` sends a jump of a whole window
or more to the middle rather than to an edge, because arriving somewhere with your line pinned to
the bottom row is a bad place to read from. That is Vim's `scroll_cursor_bot`, comment and all -
"Scroll up if the cursor is off the bottom of the screen a bit. Otherwise put it at 1/2 of the
screen."

**What was missed is `scroll_cursor_halfway(atend, prefer_above)`'s first argument.** `zz` and `z.`
pass `TRUE`; `scroll_cursor_bot` passes `FALSE`. With the flag clear Vim counts a `~` line as
context below the cursor and **does not charge it a screen row** - `++below; if (atend) ++used;` -
so the loop goes on adding real lines above until the window is full. Near the end of a file that
is not a centring at all: it is "fill the window with the lines above", and the cursor lands on the
bottom row. So `G` in Vim leaves the last line at the bottom and `zz` on the last line centres it
with `~` below, and **both are the same function**.

`scrollLineToMiddleOfTheText` is the `atend = FALSE` half, which comes out as one clamp: centre the
line, never show past the last one. `scrollLineToMiddle` is unchanged and is what `zz` keeps.

**The two numbers are what named it.** On a 2433-line file in a 27-row window, `G` left the view at
2419 where Vim leaves it at 2406 - and the `zb` the user kept pressing afterwards was asking for
2406. The same number from the other end, which is why this arrived as a `zb` report twice before it
was a `G` report.

The incsearch preview's `scrollLineIntoView` takes the same half, because bringing a match into view
is a cursor move and not a `zz`. **One of the three tests does not discriminate** and is the guard:
`zz` on the last line still centres, which is what stops the easy wrong fix of clamping the pair of
them.

### The window's height is inferred, and VS Code will answer about a window it has not painted

**`zb` on the last line did nothing**, with seventeen blank rows under that line. VS Code tells an
extension which lines it painted and never how many rows it has, so the height every scroll command
is computed from is inferred from `visibleRanges` and remembered in `knownScreenHeight`. Two kinds of
report cannot measure it, and only the first was known: one **clipped** to the text, when the view
sits past the end of the file, which is a floor under the height rather than the height; and one
**narrower than the window**, which ends before the last line and so looks exactly like a
measurement.

**The second was already written down in this repository, one file away and about something else.**
`adoptCaretsFrom`'s comment says VS Code restores a tab's view state - the scroll position and the
selection - *after* it reports the editor as active, which is why the carets are adopted rather than
read off the new editor. The viewport is the same story and was not carried: an activated editor
answers `visibleRanges` from a window it has not laid out. In the trace the view sat at `2405..2431`
of a 2432-line file, 27 rows, and coming back to the tab reported `2405..2414` - the same top, a span
of ten, nothing scrolled and nothing resized.

**The caret is what tells them apart.** A window VS Code is showing has the caret in it - it reveals
the caret, and Vim never leaves the cursor off screen either - so a report the caret is outside is
not a window that was on screen. A shorter report is believed only when it contains the caret, which
keeps the genuine case (a panel opening under the editor) working and is deliberately not consulted
for a report as tall as the remembered height, because **a caret that has just stepped off the bottom
row is outside the report too** and that report measured the window correctly on its way past.

**Why it was permanent rather than a flicker, and the asymmetry that decides the rule.** Once the
believed height was ten, the user's view sat at the end of the file, where every report is clipped
and can only raise a floor - so nothing could ever put it back, and `zb` asked for a top of
`2431 - 10 + 1`, which is where the view already was. Too small is silent and unrecoverable; too
large corrects itself on the next honest report and is marked a floor until then, which sends a
downward scroll to a reveal instead of to the number. So the rule leans the second way on purpose.
And the height is carried across the wrapper swap - it belongs to the window, not to the
`TextEditor` object - or a replaced wrapper learns it from exactly the report that cannot measure it.

**One of those tests does not discriminate**, and it is the guard: a shorter report *with* the
caret in it still lowers the height, which is what stops the easy wrong fix of a `max` that only ever
grows. `FakeEditor.reportedHeight` had to be added for any of this to be testable - a fake that
always answered consistently with its own window could not produce the report, which is the lesson
`'wrap'` already records.

**And the other direction cannot be read at all, which is why `zb` is the one command here that asks
for a reveal.** A clipped report's span is `lastLine - top + 1`: the scroll position and nothing
else. So while the view reaches the end of the file *no* report carries the window's height, and a
window that changed size while the view sat there - the output panel opening or closing, which an
extension is told nothing about either - can never be learnt. Reported as `zb` doing nothing: the
height was the one from when the panel was open, `lastLine - staleHeight + 1` was where the view
already was, and `scrollViewTo` returns on a delta of zero.

`revealLine` is the only API that names a position *relative to the window*, so it is the only way
to place a line without knowing how tall the window is. The objection this file has carried since
the first measurement - that a reveal put every `AtTop` request five lines above the line it named -
is now **explained rather than worked around**, out of `_computeScrollTopToRevealRange` in the
installed editor: the padding is
`max(editor.cursorSurroundingLines, if (editor.stickyScroll.enabled) editor.stickyScroll.maxLineCount else 0)`,
whose defaults are 0 and 5, with `max(margin, 1)` below for the `Top` and `Bottom` types and the
whole thing capped at half the window. **Five lines, with sticky scroll on by default.** So one
`editorScroll` of exactly that many lines takes it back off, and neither step needs a height.
`VsCodeEditor.revealMargin` was already computing that number for the horizontal reveal, under a
comment deriving it the same way - worth checking for before writing a second copy of a formula.

Two guards, and a floor is enough for both because each is monotone in the height: the window must
be at least twice the margin, so the cap cannot be the smaller of the two, and more than
`1 + margin + correction` rows, because VS Code top-aligns instead when the padded line does not
fit. Below that - a window of eleven rows or fewer with the default margin - this falls back to the
arithmetic and the stale height, which is the residual. And the fix teaches: once the last line
really is on the bottom row the clipped span *is* the height, so one `zb` puts
`knownScreenHeight` right and the next is arithmetic again.

`zz`, `H`, `M`, `L` and `<C-F>` read the same number and have the same blind spot. They are not
fixed, because a reveal cannot place a line anywhere Vim wants except the bottom: `at: "center"`
lands half a line off Vim's `(height - 1) / 2` and `at: "top"` needs no help, since `zt` names a top
line and `editorScroll` can go there without a height.

### `type` is one of seven typing commands, and four of them edit the document

**A dead key deleted twenty-seven characters of a line on `<Esc>`, and Vimperor never saw the key.**
Reported as "exiting the visual mode altered the text", with a trace that had no line for whatever
did it.

`type` is claimed here under a comment saying "there is no other way for an extension to see
ordinary typing". That is true of `type` and it hid the rest of the family. The installed editor
registers seven core commands with one call, each as both `<id>` and `default:<id>` - so each is
claimable exactly the way `type` is:

```js
bwe("type", {…}); bwe("replacePreviousChar"); bwe("compositionType");
bwe("compositionStart"); bwe("compositionEnd"); bwe("paste"); bwe("cut");
```

**`replacePreviousChar` is the IME's commit, and its count is not about the document.**
`CompositionContext.handleCompositionUpdate` is the whole of it - `replacePrevCharCnt` is
`this._lastTypeTextLength`, **the length of the composition's own previous preview** - and
`_compositionType` applies it as `max(1, caret.column - count)`. So a composition that has grown to
twenty-seven characters deletes twenty-seven characters of whatever the caret is now behind, text the
composition never put there, because Vim was swallowing every key into commands while the IME went
on counting. The trace's arithmetic was exact: a 38-character line left 11, the caret landed at
column 10, and `u` restored 27.

**Why `<Esc>` and not sooner.** `_compositionType` opens with `if (!e.isEmpty()) return null`, so
while a Visual selection is up the commit cannot apply and sits there harmless. Collapsing the
selection is what lets it land - which is why this arrives as a report about leaving Visual mode and
not about typing.

**Ported from IdeaVim's `ComposedTextDispatcher` (VIM-1503), which is nine days older than the
report.** Upstream had the same bug for years; in IntelliJ the composed text goes in *immediately*
and over the selection, so `vi'` ate the selected character. Its rule is the one kept here: composed
text is dropped in Normal, Visual and Operator-pending, and **Insert, Replace and Select are left
alone, because there it is meant to be typed into the document** and the user has to see it while
composing. Over-fixing that half is what three of the ten tests guard.

Two things VS Code makes harder than IntelliJ, and one it makes easier:

- **The first update arrives as `type`.** Its count is zero and the view controller routes a zero
  count there, so a composition's first character is indistinguishable from typing unless
  `compositionStart` is watched. The ablated stub host prints it - `default:compositionStart,
  default:type, default:replacePreviousChar` - which is the evidence for this.
- **There is no `composedTextRange` to read**, so upstream's "a composition the editor already shows
  has to go through" cannot be asked. It does not need to be: **the decision is taken at
  `compositionStart` and held to `compositionEnd`**, so whichever side a composition starts on owns
  it for its whole length and a mode change in the middle - which is exactly what `<Esc>` is -
  cannot split it and strand a preview. The bit is exact rather than believed, because this host sees
  every start and every end.
- **The committed text arrives before `compositionEnd`.** `onCompositionEnd` fires `_onType` and
  *then* `_onCompositionEnd`, so the recording already holds what the user committed and nothing has
  to be read back.

The command line keeps composed text out as well, which is a divergence and is forced: IdeaVim's ex
field is a Swing text field that draws the composition itself (`ExDocument.addInputMethodAttributes`)
while this prompt is a status bar item that cannot, so the committed text is typed into it instead.

**Two residuals, both named rather than fixed.** An insert session does not see composed text it
handed to VS Code, so `.` repeats an insert without it - that is the cost of upstream's "left alone",
and the buffer catches up through `syncIfDocumentMoved` the way it does after a formatter. And a
composition in Replace mode inserts rather than overwrites, because `default:` is what performs it.

**`paste` and `cut` are the two of the seven still unclaimed**, and they edit as well. Nothing has
reported them, and `Cmd+V` reaches `editor.action.clipboardPasteAction` rather than the core command,
which is why - but they are the same shape as this and worth knowing about before the next report.

**The trace had no line for a document change, which is why this took forensics.** Every *selection*
change was reported in detail and a change to the text was reported not at all, so a report of text
disappearing arrived with no line for whatever removed it - the same hole `traceLine` filled for a
key handed to `default:type`, one event over. `onDidChangeTextDocument` now writes offset, length
removed and text added, and skips the `output` scheme for the reason the selection listener does:
the trace is written there, and tracing a write to it writes another line.

### The second pass over upstream's commits, and the two numbers that decided it

**42 commits in `upstream-master..upstream/master`, 12 touching the engine, 3 taken.** The recipe is
the one above and it held; what follows is only what was new about this range, because the four
reasons to refuse are already written down and three of them applied again unchanged.

**The one taken for this fork's own sake is the langmap fix**, and it is worth knowing why it
matters more here than upstream. When a mapping's prefix matches and the next key spoils it,
`MappingProcessor` replays the buffered keys - and replayed them as `KeySource.TYPED`, which is the
one source `'langmap'` translates. So a key was langmapped on the way in and again on the way out.
`MAPPING_REPLAY` is the new source and it is not translated.

**This fork's three layout tables cannot produce that bug, and that is the rule paying for itself a
third time.** `'keyboardlayout'` reads `'langmap'`, so the path is shared - but **no ASCII character
is a source in any of the tables**, so a translated key is never a source for a second translation.
It takes a hand-written `'langmap'` whose target is also a source - `langmap=ig,gE`, where `i`
becomes `g` and `g` becomes `E` - to reach it, which is what the test uses. Upstream's own test is
the same shape, and the symptom is that `gg` ran as `gE`.

**`'scrolloff'` does not pull the view on this host, which the port of VIM-4329 found rather than
fixed.** Upstream's fix is right and is taken - `cc` walked the caret to the previous line's end with
`moveToOffset`, which calls `scrollCaretIntoView` on purpose, and with `scrolloff=999` that
recentred the window on a line the caret only passed through. It cannot be observed here:
`scrollCaretIntoView` returns as soon as the caret is anywhere inside the window -
`position.line >= top && position.line <= top + height - 1` - and never consults `scrollOffset()`.
So `'scrolloff'` clamps the caret when the view moves (`caretLineForView`) and sets a floor under
`H` and `L`, and does **not** scroll the view to keep lines around the cursor, which is what Vim's
`'scrolloff'` is. `j` onto the last visible line scrolls here only because the caret would otherwise
leave the window. That is a real gap and is not fixed; the three tests are guards that will catch
the `cc` scroll if it is ever reachable. All three pass ablated, which is how the gap was found.

**`zf` excluding its trailing newline is taken and is unobservable**, for a reason the refusal list
already covers from the other side: `VsCodeEditor.createFoldRegion` answers null because VS Code
exposes no API for making a fold region, so the corrected offset is handed to a function that does
nothing. It adds no seam, which is why it is taken rather than refused - the engine is the thing
being kept right.

**`clipboard=autoselect` is refused and the engine already had it.** Upstream's commit adds one
constant to `OptionConstants` and implements the feature in IntelliJ's clipboard manager, over X11's
primary selection. `Options.clipboard` here already *defaults* to `"autoselect"`, so the value
parses and always has; what it cannot do is mean anything, because VS Code has no primary selection
and no API for one. Taking the constant would add dead code naming a value nothing reads.

**And the newline cluster is the real content of this range** - seven commits removing the rule that
a characterwise Visual selection may not include the end-of-line character. One line in
`charToNativeSelection` does it and six more follow it, and the comment above that line had been
asking for it for years, naming the other hack that would have to go with it. What makes it worth
taking is what upstream deleted along with it: `@VimBehaviorDiffers` blocks whose own descriptions
say *"Off by one because IdeaVim does not allow selecting a newline char"*. So this is Vim
compatibility, which is this fork's stated goal.

**The empty line is where the old rule bit hardest**: there the caret already sits at the line's
end, so the inclusive adjustment was dropped and `v` selected **nothing at all**. Ablated, that test
reports `Expected <(4, 5)>, actual <(4, 4)>`.

**It is the one change in the range that moves the replayed corpus, and the corpus was stale rather
than right.** That matters, because the rule written down here is the opposite - "when a fix makes
the corpus worse, the corpus is usually right" - and this is the exception, with a test for telling
which case you are in. Taking the engine half alone cost 18 fixtures. **Every one of the 18 was in a
test file upstream had changed in the same cluster**, which is the check: ten files, and the list
upstream touched is a strict superset. `src/test` is a snapshot of IdeaVim's tests, so when upstream
changes the behaviour *and* its own expectations, our copy asserts a behaviour that no longer exists
anywhere.

So the ten files were refreshed from `upstream/master`, which is the move `visual-multi` and
`clever-f` already established - copying IdeaVim's own tests in so the corpus can check the
behaviour. **Eight of the ten were byte-identical to the snapshot beforehand**, so for those the
refresh is exactly this range's change and nothing else; the other two also gained a regression test
upstream had added since the fork. Check that before refreshing a file - a file that has drifted for
other reasons will import expectations for engine changes that were not taken.

The corpus went from **2,472 of 2,478 to 2,488 of 2,494**: sixteen fixtures more, the same six
failures. The gain is the `@VimBehaviorDiffers` annotations going away, because the harness refuses
those - so a behaviour upstream has stopped diverging on becomes testable here for the first time.

**One of this fork's own tests was wrong, and it was wrong in its reasoning rather than only in its
expectation.** `PortedExtensionsTest.test it composes with an operator` asserted that `d}` leaves
the newline of the line it empties, and argued it from `:h exclusive`: "an exclusive motion whose end
lands in column 1 has that end pulled back to the end of the previous line, and becomes inclusive".
That rule is real and it is not the only one. Vim's own words, in order:

1. "If the motion is exclusive and the end of the motion is in column 1, the end of the motion is
   moved to the end of the previous line and the motion becomes inclusive."
2. `*exclusive-linewise*` - "If the motion is exclusive, the end of the motion is in column 1 **and
   the start of the motion was at or before the first non-blank in the line**, the motion becomes
   linewise."

The caret was at column 0, which is at or before the first non-blank, so the second applies on top
of the first and a linewise `d` takes the newline. Vim's example for that rule says it outright:
"If a paragraph begins with some blanks and you do `d}` while standing on the first non-blank, all
the lines of the paragraph are deleted, including the blanks." The test had even warned that it was
"the kind of thing a later change would fix" - and the warning was pointing the wrong way. **Cite
the whole of a rule before asserting the behaviour it implies**, and when upstream changes a
behaviour this fork has a comment defending, read the documentation rather than the comment.

### `_moveTo` pads its reveal, and `zt` under sticky scroll has no good answer yet

**Two true findings and a reverted fix.** `zt` in a markdown file puts the caret's line five rows
below the top instead of at the top, and the attempt to correct it is in `68c8b0d5b`, reverted by the
commit after. What follows is why, because the next attempt will start here.

**The reveal this host performs after every scroll is padded, and the comment on `revealLikeAClick`
said it was not.** `revealLikeAClick` exists *because* `revealRange` pads vertically, and it claimed
`_moveTo`'s reveal is "the minimal one - no padding". It is not.
`_computeScrollTopToRevealRange` drops the padding for one condition only:

```js
let g = (e === "mouse" || t) && this._cursorSurroundingLinesStyle === "default";
if (g) { t || (f = this._lineHeight); }
else {
  let y = Math.max(this._cursorSurroundingLines, this._stickyScrollEnabled ? this._maxNumberStickyLines : 0),
      w = Math.min(c / this._lineHeight / 2, y);
  f = w * this._lineHeight;                     // kept above
  v = Math.max(0, w - 1) * this._lineHeight;    // kept below
}
```

`e` is the command's `source`, and this host passes `source: "vimperor.reveal"` on purpose so that VS
Code attributes the selection change to nobody. **That is the same flag**: asking for a source VS Code will not blame on the user gives up the
minimal reveal. A real click is `"mouse"` and still gets one line; `minimalReveal` is not reachable
from any command an extension can send. So `zt` asks for a top and the reveal afterwards pulls the
window back by `max(cursorSurroundingLines, stickyScroll.maxLineCount)` - five by default, and zero
with sticky scroll off, which is why this only shows in a file that has a scope to pin.

**What that trade no longer buys is the suppression**, which is worth knowing before weighing it
again. The unattributed source was how the reveal's own step was kept out of `selectionChanged`, and
it was never able to do that job - a user's `cursorWordLeft` is unattributed too, which is the bug
in the section above. The step is recognised by `VsCodeEditor.cursorMovesAsked` now, so the source is
carrying one thing instead of two.

**Why the correction was reverted: it makes the caret's line invisible.** Undoing the padding exactly
puts the caret's line at `scrollTop`, and the sticky widget *overlays* the top rows - so the line
`zt` was aimed at is the line you cannot see. That is worse than being five rows out, and it was
reported as such within a day.

**And the number that would be right cannot be read.** "The caret's line, first row below the sticky
widget" needs the widget's *current* line count, which is the nesting depth at that scroll position.
VS Code exposes `stickyScroll.maxLineCount` - the maximum, 5 - and nothing about how many lines are
showing now: the widget is an overlay added with `addOverlayWidget`, it does not affect the view
layout, and no API or context key reports its height. So the three reachable behaviours are "five
rows down" (what the padding gives), "behind the widget" (what undoing it gives), and a guess in
between. **`editor.stickyScroll.maxLineCount: 1` is the user-side mitigation** and makes the padding
exactly right for a single heading.

**The fake modelled the belief rather than the editor, and that correction is kept.**
`FakeEditor.moveCursor` said "the minimal reveal of the line, with no padding" - the same sentence as
the production comment - so every test agreed with the host and none of them agreed with a window.
It now models `_computeScrollTopToRevealRange`, and the first thing the correction bought was the
reproduction: `Expected <18>, actual <13>`, five lines, exactly the margin. That is the `'wrap'`
lesson for the second time.

**One thing that measurement settled and is worth keeping**: a reveal driven by the *selections*
rather than by a range does not scroll at all when the padded range - `2 * margin + 1` lines, eleven
by default - is taller than the window. Every test in `RevealLikeAClickTest` uses a ten-row window,
so the reveal has never been able to move the view in a test, and any future test for this needs a
window taller than eleven rows before it needs a heading.

### A column is revealed, not visited, because a cursor move is painted

**The caret was seen stepping ten columns out and back on every keystroke**, reported twice. It only
happens with `'sidescrolloff'` set - the option defaults to 0 - and the trace reads straight off the
mechanism once you know what to look for: four selection reports per key, `(N,10)`, `(N,0)`,
`(N,1)`, `(N,0)`. The first pair is the right-hand margin being *visited*; the second step asks for
column `0 - 10`, which clamps to the caret's own column and so fires no event at all; the last pair
is the caret's own one-column detour.

`revealLikeAClick` honours `'sidescrolloff'` by sending the cursor to `caret ± margin` and back,
under a comment saying both commands "arrive in the same task, before the editor paints, so the step
is never drawn". **Each `executeCommand` is a separate RPC and the main thread is free to paint
between them**, so the step is drawn whenever it feels like it. One column was never noticed; ten
are. The assumption had been load-bearing and wrong since the mechanism was written.

`revealRange` moves no cursor and reveals horizontally, so the margins use it, and its one cost is
the vertical padding this file keeps meeting - so it is asked for only where
`revealCannotScrollVertically` says a reveal cannot move the view at all, which is what
`revealCaretColumn` already does with it. **The caret's own step still goes one column along and
back**, and has to: it is the only way to make VS Code reveal a point the cursor is already on, and
`revealRange` at the caret is what the vertical guard would refuse near an edge.

**The residual is that `'sidescrolloff'` goes unhonoured within the reveal margin of the window's top
or bottom row** - five rows by default - because that is where the guard refuses. A caret that stops
jumping is the better trade, and the alternative was worse: gating the margins on the caret's
absolute column instead, with `getApproximateScreenWidth`'s 80, would have switched the option off
for every line shorter than that.

Of ten tests five discriminate. The guards are `zs`/`ze`, which reach the edge by their own path, the
two cancellation tests - `zl` and Insert mode, which assert that a step did *not* happen and so hold
either way - and two matched only by the word "margin".

### `.` is a keystroke replay now, and it changed nothing here

**VIM-1153 was ported and the measurement says it is behaviour-neutral in this host.** That is worth
writing down, because the commit is ~400 lines of engine and the obvious assumption is that it fixed
something.

`.` used to keep the last change as a `Command` and repeat it by handing that command back to the
action executor. It now keeps the **keys that were typed** (`VimRedoBuffer`, Vim's `redobuff`) and
feeds them back through the key handler, the way `@` replays a macro. The rendering rules Vim keeps
in `prep_redo` - a count on the `.` replacing the original, `2d3w` coming back as `6dw`, a numbered
register walking on, `1v` reselecting an area the same size - live in one place instead of being
special cases around the command.

**Upstream's motivation does not reach this host, and that is the whole of why nothing moved.**
IdeaVim wanted `.` to work when the *IDE* contributed part of a change: an auto-closed bracket, a
reformat on type, the closing tag `XmlTagNameSynchronizer` renames. A `Command` is only the engine's
half of that, so the repeat produced different text from the original; replaying keys asks the IDE to
do its part again. Vimperor **intercepts `type`**, so VS Code's own typing features never fire during
a change - there is no second contributor to ask again.

Measured rather than assumed, both ways: the replayed corpus is unchanged at 2421 of 2427 with the
same six failures, and eight hand-built `.` sequences - `vjd.`, `veUw.`, `viwUw.`, `2dw.`, `dd.`,
`rz0.`, `"adw".`, and an `i<C-O>` insert - give byte-identical results with the change and with it
reverted. Of the eight tests in `DotRepeatReplayTest`, **three discriminate and all three are about
what gets recorded** rather than what the editor ends up holding.

**One trap, and it is the reason the first attempt failed seven fixtures.** `isDotRepeatInProgress`
must be set for the extension-handler branch and *not* for the keystroke replay. A handler is a
Kotlin callback being run a second time and several read that flag to know not to ask the user for
input again; an insert session that knows it is being repeated **re-inserts its own text**, on top of
the text the replayed keys just typed. `cwbar<Esc>w.` came out as `bar bbarar`.

**And the redo buffer is an object, so it outlives both a host and a test.** `VimHost.start` resets
it beside `forgetWordWraps`, for the same reason - a new host is a new session - and the fixture
replay resets it in `resetEngineState`, which is what IdeaVim's own `VimTestCase.setUp` does. Without
that a fixture typing `.` repeats whatever its neighbour last changed.

### `:help` is rendered from the commands, not kept in a file

**Every command describes itself now** - 691 of them, in a `description` on `@CommandOrMotion` or
`@ExCommand` - and `:help` lays those out in the format of Vim's own help files, a `*tag*` per
command. It used to open Vim's website through `VimExternalOpener`, on the reasoning that "there is
no help file to open in an IDE"; that stopped being true once the commands could say what they do.

**Rendered on demand rather than generated into a resource, which is the one divergence from
upstream and is forced.** IdeaVim writes `help/ideavim.txt` with a Gradle task, commits it, and has
a workflow to regenerate it when a description changes. `commonMain` compiles for JS, where there is
no classpath to read a resource from - so the help is built from the live registries in `HelpText`
instead. Nothing to commit, nothing to keep in step, and **one** copy of the tag-naming rule rather
than upstream's two (the generator's and the command's, each with a comment asking that they agree).

**Where a description lives, and the two places that are easy to miss.** The annotation is the source;
KSP carries it into `engine_commands.json` and `engine_ex_commands.json`; `generateJsCommandRegistry`
puts it in the generated Kotlin, and the two JVM readers put it on the same holders. A command the
*host* registers has no annotation at all - `VsCodeExCommandProvider` passes the line to
`LazyExCommandInstance` directly, and `:tutor`, `:actionlist`, `:setfiletype` and `:menu` were found
missing by the test below rather than by reading.

**One test is there to keep it honest: every registered ex command must describe itself.** A missing
description shows up in the help as an *absence*, which is the kind of hole nobody notices, so a new
command with no line fails the suite instead. Three of the 479 descriptions taken from upstream were
wrong before that: keying them by `(kind, keys)` alone collided wherever upstream has two handlers
for one key in different modes, and `X` was documented as the Visual-mode delete. The modes are part
of the key now, and `action/lookup/LookupActions.kt` is skipped, because its six handlers share their
keys with the commands they stand in for while a completion popup is open - a popup this host cannot
see.

### How an extension reaches VS Code

This section used to say the host half was missing and that writing it was "the
next piece of work, and the gate for all eight". It was written, and everything
below it is now description rather than plan.

An extension is a function annotated `@VimPlugin`, written against
`com.intellij.vim.api.VimInitApi`, found by the KSP `ExtensionsProcessor` and
emitted as JSON. `VsCodeJsonExtensionProvider` reads it, `VsCodeExtensionLoader`
loads it, `VsCodeExtensionRegistrator` is what `:Plug` calls, and
`VsCodeExtensions.BUNDLED` lists the twenty-nine that ship. The engine's own
machinery - `ExtensionHandler.kt`, `ExtensionLoader.kt`, `ExtensionBean.kt`,
`JsonExtensionProvider.kt` - is what both ends were built on.

Three ways in, and a config may use any of them: `:Plug 'tpope/vim-surround'`
resolves through `VsCodeExtensionRegistrator.ALIASES`, `:packadd` reaches
`enableExtension` directly, and `set surround` sets a toggle option registered
per extension by `registerExtensionOptions`. All three have been broken at some
point and each break was silent, because a config runs with `indicateErrors =
false`. If an extension is not turning on, check that it can be reached all three
ways before looking at the extension itself.

`textobj-user` is the one that needs a real teardown: it registers Vimscript
*function handlers*, and the loader removes mappings and listeners by owner but
knows nothing about functions. `VsCodeExtensions.TEARDOWN` is where anything else
that registers by name will need an entry.

**The `.` mark was set past the change rather than at it**, and the shape of that bug is worth
keeping. `replaceText` ended with
`setMark(caret, LAST_CHANGE_MARK, newEnd)` where `newEnd` is `start + str.length` - correct for
the `]` end of a range, which is exclusive, and wrong for a position. `rA` on the first character
left `.` at offset 1.

It survived because the two hosts reach the change list by different routes. IntelliJ feeds its
own from the platform's `RecentPlacesListener`, so IdeaVim's `g;` never consulted this mark and
none of IdeaVim's tests covered it; a host with no such listener gets Vim's own definition -
the change list is where `.` has been - and inherits the error once per change. **A bug can sit
in shared code for as long as only one host's path reaches it**, which is an argument for the
replayed corpus rather than against the engine.

## Packages

**New code goes in `com.github.neshkeev.vimperor`.** So does anything this fork
authored, which is what the `Copyright 2026 Nikita Eshkeev` header marks;
inherited files keep `com.maddyhome.idea.vim` along with their own header. That
rule is now applied everywhere it can be seen: 213 fork-authored files, and every
one of them has its path equal to its package.

The eighty-two that moved in the last pass came in two shapes, and the second was
free. Sixty-six were in `com/maddyhome/idea/vim/` and moved. The other sixteen -
`diff`, `directory`, `highlight`, `match`, `message`, `path`, `profile`,
`redirect`, `script`, `sign`, `tags`, `tutor` - were **already** in
`com/github/neshkeev/vimperor/` on disk while declaring `com.maddyhome.idea.vim`,
which Kotlin permits and nothing had noticed.

**Twelve packages moved whole; ten split**, and a split package is the part that
costs. `com.maddyhome.idea.vim.vimscript.model.commands` holds 136 files of which
20 are this fork's, so a same-package reference that needed no import before needs
one now - in both directions, since a moved file also loses its free access to
what stayed. That is 270 imports, and it is why this is a mechanical pass and not
a `sed`.

**`kspKotlinJvm --rerun-tasks` is the check that matters.** The `@ExCommand` and
`@VimscriptFunction` registries name every class by its full package, they are
committed under `vim-engine/src/main/resources/ksp-generated/`, and KSP writes
them into the source tree rather than into `build/`. Regenerate and compare
byte-for-byte rather than trusting the rewrite - and confirm the mixed state is
what you meant: `engine_ex_commands.json` now names 60 classes under the new root
and 341 under the old.

`src/test` is left alone. It is IdeaVim's tests as IdeaVim wrote them, compiled by
nothing and read as text, and it names engine classes in strings no compiler
checks.

### The header is not the same thing as the authorship

**146 files carry `Copyright 2003-2026 The IdeaVim authors` and IdeaVim never had
them.** They were written here and inherited the header by copy-paste. The test is
whether the filename appears in `upstream/master` at all: 870 of the fork's
IdeaVim-headered files sit at exactly their upstream path, 70 more have moved but
keep their name, and the remaining 146 are nowhere in IdeaVim under any name.

**The Maven rename is what makes the path half of that usable.** While the engine
was in `src/commonMain` every path differed from upstream's `src/main` and a path
comparison said nothing at all - the filename was the only handle. The layouts
line up again now, which is worth knowing for more than this: `git log
upstream/master -- <path>` is what the read-only `upstream` remote is *for*, and
it works on a path taken straight from this tree.

The clearest case is `com.maddyhome.idea.vim.host`: 43 files, the whole headless
host and its tests, none of which exist upstream - `upstream/master` has no
`vim-engine/src/test/kotlin` at all, nor a `commonTest` under any name.
Thirty-one of them carry this fork's header and have moved; the twelve that hold `HeadlessInjector`, `TestVimEditor` and
`TestVimCaret` do not, and stayed. So a package IdeaVim never wrote is now split
down the middle on the strength of which header got pasted into which file, and
the other large buckets are `helper` (32) and 29 more ex commands.

Nothing is wrong with the code. But **the header is the criterion and on those
files the header is wrong**, so before moving any of them, fix the notice - that
is a decision about a copyright statement, not a refactor.

## Layout

**Maven's layout and nothing else.** Every source tree in this repository is
exactly `src/main/kotlin`, `src/test/kotlin`, `src/main/resources`,
`src/test/resources` - there is no directory inside one of them that is not a
package, and no filename convention doing any work.

A target with code of its own gets a *whole tree*, laid out the same way:

| Source set   | Directory                    |
|--------------|------------------------------|
| `commonMain` | `vim-engine/src/main/kotlin` |
| `commonTest` | `vim-engine/src/test/kotlin` |
| `jvmMain`    | `vim-engine/jvm/src/main/kotlin` |
| `jvmTest`    | `vim-engine/jvm/src/test/kotlin` |
| `jsMain`     | `vim-engine/js/src/main/kotlin`  |
| `jsTest`     | `vim-engine/js/src/test/kotlin`  |

`api` does the same with `api/jvm` and `api/js`. `vscode-extension` has one
target and so is just `src/main/kotlin` and `src/test/kotlin`. Resources stay with
the parent rather than moving into `jvm/`, because they are not JVM-only:
`ascii-art` and `messages` are read by generators that emit for both targets, and
`ksp-generated` feeds the JVM registry and the JS one.

The pay-off is that an `actual` sits at the same path as its `expect`, one tree
over - `src/main/kotlin/com/maddyhome/idea/vim/helper/Time.kt` and
`jvm/src/main/kotlin/com/maddyhome/idea/vim/helper/Time.kt`. They are read
together and were three directories apart for most of this port.

### `@file:JvmName`, and why the filenames are identical

Fifteen files exist under both a common tree and a `jvm/` tree with the same name,
which is the point - but on the JVM a file's top-level declarations land in a
facade class named after the file, so `Characters.kt` twice means `CharactersKt`
twice and **the compilation fails**: `Duplicate JVM class name`.

That is what a `.jvm.kt` / `.js.kt` filename convention is normally for, and this
repository used one. It is gone. Each of those fifteen JVM files carries
`@file:JvmName("<Name>Jvm")` instead, so the *facade* moves and the filename does
not. JS has no facade classes and needs nothing.

### What cannot be done

**These trees cannot become Gradle modules.** It is the obvious next step and it
does not work: `expect`/`actual` is matched inside a single Kotlin module, so an
`actual` in a separate Gradle project is not seen at all. Verified rather than
assumed - a two-module probe fails with `Expected currentTimeMillis has no actual
declaration in module <commonMain> for JVM`. Making them real modules means giving
up `expect`/`actual` for all seventeen pairs and routing each through an interface
and a global assigned at startup, which is a worse trade than it looks: see
`DeferredVimLogger` below for what a `lateinit` global read from an initialiser
costs.

**`jvm` and `js` cannot share one tree** either. A source set is a compilation
unit, and the two hold an `actual` for the same seventeen `expect` declarations -
`currentTimeMillis`, `formatVimFloat`, `engineCommandProvider` and the rest - so
one compilation would declare each of them twice. Renaming their packages cannot
route around it: Kotlin requires an `actual` to be in the *same* package as its
`expect`.

### The rename broke seven tests, and what it exposed is worth keeping

Not one line of engine code changed, and `jsNodeTest` went from green to seven
failures - all of them `Cannot read properties of undefined` on a *logger*,
thousands of lines from anything to do with logging.

The cause is that renaming directories changes the order the Kotlin/JS compiler
emits files in, and Kotlin/JS initialises a top-level `val` at module load, in
that order. `vimLogger()` was `injector.getLogger(T::class)` called eagerly, and
the near-universal call site is `companion object { private val logger =
vimLogger<X>() }`. On the JVM that is safe by accident - a companion initialises
on first use, long after a host has installed its injector. On JS it depends
entirely on emission order, and `EditorActionHandlerBase`'s companion moved from
after a test's setup to module load, where `injector` is a `lateinit` that nobody
has assigned yet. The failing initialiser left the companion half-built, and JS
caches that: every later read of `logger` returned `undefined`.

`vimLogger()` returns a `DeferredVimLogger` now, which resolves on first write.
Three call sites had already been patched with `by lazy` - the fix belongs at the
source, because patching a call site fixes whichever one is being debugged and
leaves the other forty-eight armed.

**The general rule: nothing in the engine may read `injector` from a top-level or
companion initialiser.** It is a `lateinit` global, so whether it is set depends
on emission order, which is not something anyone controls or can test for.

## Quick Reference

**Java 25 is required; the build refuses anything else:**

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
```

```bash
# Everything, both modules and both of the engine's targets. Takes about 25 seconds.
./gradlew test --console=plain

# The extension alone: its tests, the fixture replay, the stub-host smoke test,
# and both API guards
./gradlew :vscode-extension:check --console=plain

# The engine alone, one target at a time
./gradlew :vim-engine:jvmTest --console=plain
./gradlew :vim-engine:jsNodeTest --console=plain

# One class, on the JVM
./gradlew :vim-engine:jvmTest --tests "VimPathExpansionTest" --console=plain

# The extension, built into dist/ - what `--extensionDevelopmentPath` loads
./gradlew :vscode-extension:assembleExtension

# ...and as a .vsix. See vscode-extension/PUBLISHING.md
./gradlew :vscode-extension:packageExtension
```

Use `--console=plain` for gradle.

**Two traps.** `jsNodeTest` accepts no `--tests` - it runs every JS test - and a
Kotlin/JS test's `println` never reaches the console, so read
`vscode-extension/build/test-results/jsNodeTest/*.xml` instead. The fixture
replay writes `vscode-extension/build/fixture-failures.txt` on every run, with
the current list and a count of what was refused and why; regenerating the
baseline is a copy from there rather than a transcription out of a failure.

**`./gradlew build` does not work**, and did not before the plugin was deleted
either: `:api:compileCommonMainKotlinMetadata` fails for want of a stdlib, which
`kotlin.stdlib.default.dependency=false` withholds - it is off because the engine
supplies its own collection shims. Use `test` and `check`, which is what
everything above does.

See `vscode-extension/DEVELOPMENT.md` for the port's architecture.

## Notes

- Use `<Action>` in mappings, not `:action`
- Config file: Vimperor's own is `~/.vimperorrc`; it falls back to `~/.ideavimrc`, then Vim's
  `~/.vimrc`. Three families in that order, XDG and `_name` included, a whole family before the
  next one starts, and all three are read with the last winning. Host-local, in
  `NodeFileSystem.vimRcFilesToLoad`
- A config runs with `indicateErrors = false`, so a line it cannot execute fails *silently*.
  That is IdeaVim's behaviour and why startup names the file it loaded
- Goal: match Vim's functionality and architecture
- `commonMain` cannot use JVM APIs (`String.format`, `Character`, `Integer`,
  `java.*`, reflection). They compile for the JVM target and break the JS one, and
  most of them need no import, so only compiling for JS will say so.
- Moving or adding an `@ExCommand` or `@VimscriptFunction` class needs
  `:vim-engine:kspKotlinJvm` re-run and the generated JSON committed, or it is
  silently unregistered - the registries name every class by its full package.

## Issue tracking

There isn't one. `VIM-XXXX` tickets belong to IdeaVim's own issue tracker and are
not this fork's to close; no GitHub issues have been filed on `neshkeev/vimperor`. Bugs are
recorded in commit bodies, in comments at the code, and in
`vscode-extension/src/test/fixtures/known-fixture-failures.txt`.

## Commit messages

A subject that says what changed, in plain words. **No ticket prefix.** The body
carries the reasoning - what was wrong, what Vim does, what was measured. See the
`git-workflow` skill.

## Automation

Every workflow inherited from IdeaVim was **deleted**, not disabled - twenty-eight
of them, in commit `146db64f5`. They tested IntelliJ versions this fork does not
track, closed tickets in a tracker that is not ours, and published documentation
to a site that is not ours. `git show 146db64f5` if one is ever wanted back.

There is one live workflow, written for this fork:
`.github/workflows/publish-vimperor.yml`, which packages the VS Code extension on
a `vimperor-v*` tag and publishes it to **two** registries. See
`vscode-extension/PUBLISHING.md`.

Two, because a VS Code fork cannot install from Microsoft's Marketplace - the
terms limit it to Microsoft's products and since 2025 that is enforced. Cursor,
Windsurf and VSCodium search **Open VSX**, which is a separate service with a
separate account, token and namespace: `OVSX_PAT`, and `publishToOpenVsx`. Both
registries are handed the *same* `.vsix`, the one `checkPackagedExtension`
unpacked and ran, rather than each building its own from the manifest.

Nothing in the extension was ever fork-specific - `&ide` is `env.appName` and
answers "Cursor" as readily as "Visual Studio Code" - so this was a distribution
gap and not a portability one. Worth knowing before anyone goes looking for
compatibility code to write: there is none, and `engines.vscode` is `^1.85.0`,
below every current fork.
