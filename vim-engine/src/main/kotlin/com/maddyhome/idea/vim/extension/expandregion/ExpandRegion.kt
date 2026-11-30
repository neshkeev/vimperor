/*
 * Copyright 2003-2026 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.extension.expandregion

import com.intellij.vim.api.VimApi
import com.intellij.vim.api.VimInitApi
import com.intellij.vim.api.VimPlugin
import com.intellij.vim.api.getVariable
import com.intellij.vim.api.models.Mode
import com.intellij.vim.api.models.Range
import com.intellij.vim.api.models.TextType
import com.intellij.vim.api.scopes.get
import com.intellij.vim.api.scopes.nmapPluginAction
import com.intellij.vim.api.scopes.set
import com.intellij.vim.api.scopes.vmapPluginAction

/**
 * Port of [vim-expand-region](https://github.com/terryma/vim-expand-region).
 *
 * `+` selects the smallest region around the caret and grows it with each press. `_` shrinks it back. The regions
 * come from text objects, so a text object another extension mapped takes part too. IdeaVim registers this as a
 * `VimExtension`; here it is a `@VimPlugin` function, which is what this host can load.
 *
 * `expand_region#custom_text_objects()` and the filetype dictionaries are not supported. There is no autoload
 * function for a plugin to fill, and a filetype dictionary has nothing to key on.
 */
@VimPlugin(name = EXPAND_REGION)
public fun VimInitApi.init() {
  mappings {
    nmapPluginAction("+", EXPAND, keepDefaultMapping = true) { step(1, fromVisual = false) }
    vmapPluginAction("+", EXPAND, keepDefaultMapping = true) { step(1, fromVisual = true) }
    vmapPluginAction("_", SHRINK, keepDefaultMapping = true) { step(-1, fromVisual = true) }
  }
}

/** Public because the VS Code host names it in `VsCodeExtensions.BUNDLED`. */
public const val EXPAND_REGION: String = "expand-region"

private fun VimApi.step(direction: Int, fromVisual: Boolean) {
  val useSelectMode = useSelectMode()
  // With selectmode=cmd, `v` would start Select mode instead of Visual mode.
  val selected = withOption("selectmode", "") {
    // Measuring leaves Normal mode, so the selection has to be read before that.
    val saved = if (fromVisual && isVisualOrSelect()) visualSelection() else null
    val kept = if (fromVisual) continuedState() else null
    val state = kept ?: computeState(caretOffset())
    val chosen = select(state, nextIndex(state, direction, saved))
    // Measuring has already left Visual mode. With nothing larger to take, put the selection back.
    if (!chosen && kept == null && saved != null && direction > 0) restoreSelection(saved)
    chosen
  }
  if (selected && useSelectMode) normal("<C-G>")
}

/**
 * The region after [state]'s current one, in [direction].
 *
 * A fresh selection is grown from what is on screen. The smallest text object at the caret can sit
 * inside that selection — `V` on a line puts the caret on the indent, and `iw` there is the indent —
 * so the first region that covers the whole selection is the expansion. A region the same size does
 * not cover it, which is why `ve` then `+` steps past the word. A later `+` keeps walking the list:
 * the regions are ordered by size, and a larger one does not always contain the previous.
 */
private fun nextIndex(state: ExpandRegionState, direction: Int, saved: VisualSelection?): Int {
  var index = state.index + direction
  if (direction > 0 && saved != null && state.index < 0) {
    while (index in state.regions.indices && !state.regions[index].covers(saved.start, saved.end)) {
      index += 1
    }
  }
  return index
}

private fun VimApi.continuedState(): ExpandRegionState? {
  return storage { getWindowData<ExpandRegionState>(STATE_KEY) }
    ?.takeIf { it.currentRegion() == currentSelection() }
}

private fun VimApi.select(state: ExpandRegionState, index: Int): Boolean {
  if (index > state.regions.lastIndex) return false
  if (index < 0) {
    if (isVisualOrSelect()) normal("<Esc>")
    return false
  }

  storage { putWindowData(STATE_KEY, state.copy(index = index)) }
  selectTextObject(state.caretOffset, state.regions[index].textObject)
  return true
}

private fun VimApi.computeState(caretOffset: Int): ExpandRegionState {
  val measured = mutableListOf<Region>()
  // Text objects that select nothing are expected here, so they must not beep.
  withOption("visualbell", true) {
    withOption("wrapscan", false) {
      for ((textObject, recursive) in configuredTextObjects()) {
        measured += measure(caretOffset, textObject, recursive)
      }
    }
  }
  val regions = measured
    .sortedBy { it.size }
    .filter { it.size > 1 && caretOffset >= it.start && caretOffset < it.end }
    .distinctBy { it.start to it.end }
  return ExpandRegionState(caretOffset, regions, -1)
}

private fun VimApi.measure(caretOffset: Int, textObject: String, recursive: Boolean): List<Region> {
  val first = measureOne(caretOffset, textObject)
  if (!recursive || first.size <= 1) return listOf(first)

  val regions = mutableListOf(first)
  var count = 2
  while (true) {
    val nested = measureOne(caretOffset, "$count$textObject")
    if (nested.size <= regions.last().size) break
    regions.add(nested)
    count++
  }
  return regions
}

private fun VimApi.measureOne(caretOffset: Int, textObject: String): Region {
  selectTextObject(caretOffset, textObject)
  val (start, end) = currentSelection()
  normal("<Esc>")
  editor { change { withPrimaryCaret { updateCaret(caretOffset) } } }
  return Region(textObject, start, end)
}

private fun VimApi.selectTextObject(caretOffset: Int, textObject: String) {
  if (isVisualOrSelect()) normal("<Esc>")
  editor { change { withPrimaryCaret { updateCaret(caretOffset) } } }
  normal("v")
  // :normal without ! so that text objects mapped by other extensions work.
  execute("normal $textObject")
}

private fun VimApi.configuredTextObjects(): Map<String, Boolean> {
  val configured = runCatching { getVariable<Map<String, Int>>("g:expand_region_text_objects") }.getOrNull()
  return configured?.mapValues { it.value != 0 } ?: DEFAULT_TEXT_OBJECTS
}

private fun VimApi.useSelectMode(): Boolean {
  val enabled = runCatching { getVariable<Int>("g:expand_region_use_select_mode") }.getOrNull() ?: 0
  return enabled != 0 || "cmd" in option { get<String>("selectmode") }.split(",")
}

private inline fun <reified V, T> VimApi.withOption(name: String, value: V, block: () -> T): T {
  val saved = option { get<V>(name) }
  if (saved == value) return block()
  option { set(name, value) }
  try {
    return block()
  } finally {
    option { set(name, saved) }
  }
}

private fun VimApi.caretOffset(): Int = editor { read { withPrimaryCaret { offset } } }

private fun VimApi.currentSelection(): Pair<Int, Int> {
  return when (val selection = editor { read { withPrimaryCaret { selection } } }) {
    is Range.Simple -> selection.start to selection.end
    is Range.Block -> selection.start to selection.end
  }
}

private fun VimApi.visualSelection(): VisualSelection {
  val (start, end) = currentSelection()
  return VisualSelection(start, end, mode)
}

/**
 * Put [saved] back after measuring found nothing that contains it.
 *
 * The caret is moved to the start, Visual is entered, and the caret is moved onto the last
 * character. In Visual mode that move extends the selection, which is how the range comes back.
 */
private fun VimApi.restoreSelection(saved: VisualSelection) {
  if (saved.end <= saved.start) return
  val last = editor { read { (saved.end - 1).coerceIn(0, (textLength - 1).toInt().coerceAtLeast(0)) } }
  editor { change { withPrimaryCaret { updateCaret(saved.start.coerceAtMost(last)) } } }
  val enter = when (saved.mode.selectionType) {
    TextType.LINE_WISE -> "V"
    TextType.BLOCK_WISE -> "<C-V>"
    else -> "v"
  }
  normal(enter)
  editor { change { withPrimaryCaret { updateCaret(last) } } }
  if (saved.mode.isSelect) normal("<C-G>")
}

private fun VimApi.isVisualOrSelect(): Boolean = mode in VISUAL_AND_SELECT_MODES

private data class Region(val textObject: String, val start: Int, val end: Int) {
  val size: Int get() = end - start

  /** True when this region holds [start]..[end] and extends past it. */
  fun covers(start: Int, end: Int): Boolean = this.start <= start && this.end >= end && size > end - start
}

private data class VisualSelection(val start: Int, val end: Int, val mode: Mode)

private data class ExpandRegionState(val caretOffset: Int, val regions: List<Region>, val index: Int) {
  fun currentRegion(): Pair<Int, Int>? = regions.getOrNull(index)?.let { it.start to it.end }
}

private const val EXPAND = "<Plug>(expand_region_expand)"
private const val SHRINK = "<Plug>(expand_region_shrink)"
private const val STATE_KEY = "expand_region_state"

private val VISUAL_AND_SELECT_MODES = setOf(
  Mode.VISUAL_CHARACTER,
  Mode.VISUAL_CHARACTER_FROM_SELECT,
  Mode.VISUAL_LINE,
  Mode.VISUAL_LINE_FROM_SELECT,
  Mode.VISUAL_BLOCK,
  Mode.VISUAL_BLOCK_FROM_SELECT,
  Mode.SELECT_CHARACTER,
  Mode.SELECT_LINE,
  Mode.SELECT_BLOCK,
)

private val DEFAULT_TEXT_OBJECTS = linkedMapOf(
  "iw" to false,
  "iW" to false,
  "i\"" to false,
  "i'" to false,
  "i]" to true,
  "ib" to true,
  "iB" to true,
  "il" to false,
  "ip" to false,
  "ie" to false,
)
