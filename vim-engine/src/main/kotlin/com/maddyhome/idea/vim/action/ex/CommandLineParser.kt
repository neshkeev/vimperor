/*
 * Copyright 2003-2026 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.action.ex

import com.maddyhome.idea.vim.vimscript.model.commands.ExCommandTree

/**
 * Parsed completion context for a partially-typed ex command line. Used for Tab completion
 * context detection.
 *
 *  - [CommandNameCompletionContext]: the user is still typing the command name
 *    (e.g. `:vs` -> complete to `:vsplit`).
 *  - [ArgumentCompletionContext]: a command name plus a separator has been typed,
 *    so completion targets the argument (e.g. `:edit foo` -> complete file paths).
 *  - [ShellProgramCompletionContext]: the first word of a `:!`, `:read !` or `:write !`
 *    shell command, and it is not a path (e.g. `:!gi` -> `:!git`).
 */
internal sealed interface CommandLineCompletionContext {
  val completionStart: Int
}

internal data class CommandNameCompletionContext(
  val prefix: String,
  override val completionStart: Int,
) : CommandLineCompletionContext

internal data class ArgumentCompletionContext(
  val commandName: String,
  val argumentPrefix: String,
  override val completionStart: Int,
  /**
   * The parser already knows this word is a path: the command declares a file argument, or it is
   * an argument of a shell command (`:!cat fo`). A shell command's program name is
   * [ShellProgramCompletionContext] instead.
   */
  val fileArgument: Boolean = false,
) : CommandLineCompletionContext

internal data class ShellProgramCompletionContext(
  val prefix: String,
  override val completionStart: Int,
) : CommandLineCompletionContext

/**
 * Returns what to complete at the end of [text], or null when there is nothing to complete.
 *
 * [exCommands] say which commands take a file or a shell command. An empty tree still recognises
 * `:!` itself, because that command is the bang and has no name in front of it.
 */
internal fun parseCommandLineForCompletion(
  text: String,
  exCommands: ExCommandTree = ExCommandTree(),
): CommandLineCompletionContext? {
  val trimmed = text.trimStart()
  if (trimmed.isEmpty()) return null

  val leadingSpacesLength = text.length - trimmed.length
  findShellCommandBang(trimmed, exCommands)?.let { return parseShellCommand(trimmed, it, leadingSpacesLength) }

  val commandName = extractCommandName(trimmed) ?: return null

  return if (isCommandNameOnly(trimmed, commandName)) {
    parseCommandNameContext(commandName, leadingSpacesLength)
  } else {
    parseArgumentContext(trimmed, commandName, leadingSpacesLength, exCommands)
  }
}

private fun isCommandNameOnly(trimmed: String, commandName: String): Boolean =
  commandName.length == trimmed.length

private fun parseCommandNameContext(commandName: String, leadingSpacesLength: Int): CommandNameCompletionContext? {
  if (isExplicitBangForm(commandName)) return null
  return CommandNameCompletionContext(commandName, leadingSpacesLength)
}

private fun parseArgumentContext(
  trimmed: String,
  commandName: String,
  leadingSpacesLength: Int,
  exCommands: ExCommandTree,
): ArgumentCompletionContext? {
  val commandLength = commandName.length
  if (!hasArgumentSeparator(trimmed, commandLength)) return null

  // `:e! file` has committed to `:edit`. The bang is the modifier, and the name Tab looks up is
  // `edit` - `edit!` is not a command in the table.
  val lookupName = commandName.removeSuffix("!")
  val argStart = skipSpaces(trimmed, commandLength)
  val argPrefix = trimmed.substring(argStart)
  val fileArgument = exCommands.getCommand(lookupName)?.fileArgument == true
  return ArgumentCompletionContext(lookupName, argPrefix, leadingSpacesLength + argStart, fileArgument)
}

/**
 * The index of a `!` that introduces a shell command, or null when the line is not one.
 *
 * `:!ls` has no command name. `:read !ls` and `:write !ls` do, and only a command that declares a
 * shell-command argument is one of them. A bang glued to the name is that command's own modifier:
 * `:w! file` forces the write, `:r!ls` runs the shell, because `:read`'s bang form is the shell form.
 */
private fun findShellCommandBang(trimmed: String, exCommands: ExCommandTree): Int? {
  val commandEnd = trimmed.indexOfFirst { !it.isLetter() }.let { if (it == -1) trimmed.length else it }
  val commandName = trimmed.substring(0, commandEnd)
  val command = if (commandName.isEmpty()) null else exCommands.getCommand(commandName)
  if (commandName.isNotEmpty() && command?.shellCommandArgument != true) return null
  val bang = skipSpaces(trimmed, commandEnd)
  if (bang >= trimmed.length || trimmed[bang] != '!') return null
  val attachedToName = commandName.isNotEmpty() && bang == commandEnd
  if (attachedToName && exCommands.getFullCommandName(commandName) != "read") return null
  return bang
}

/**
 * The program name is looked up on `PATH`, unless it is a path. Its arguments are files, and only
 * the word being typed: `:!diff /tmp/a /tmp/b` completes `b`, not the whole command.
 */
private fun parseShellCommand(
  trimmed: String,
  bang: Int,
  leadingSpacesLength: Int,
): CommandLineCompletionContext {
  val programStart = skipSpaces(trimmed, bang + 1)
  val wordStart = maxOf(trimmed.lastIndexOf(' ') + 1, programStart)
  val word = trimmed.substring(wordStart)
  val start = leadingSpacesLength + wordStart
  val programIsPath = wordStart == programStart && '/' in word
  return if (wordStart == programStart && !programIsPath) {
    ShellProgramCompletionContext(word, start)
  } else {
    ArgumentCompletionContext("", word, start, fileArgument = true)
  }
}

/**
 * A trailing bang means the user has committed to a specific command form;
 * completing the name (e.g. `vs!` -> `vsplit`) would silently change their intent.
 */
private fun isExplicitBangForm(commandName: String): Boolean = commandName.endsWith('!')

private fun extractCommandName(text: String): String? {
  var end = 0
  while (end < text.length && (text[end].isLetter() || text[end] == '!')) {
    end++
  }
  if (end == 0) return null
  return text.substring(0, end)
}

private fun hasArgumentSeparator(text: String, offset: Int): Boolean {
  return offset < text.length && text[offset] == ' '
}

private fun skipSpaces(text: String, from: Int): Int {
  var i = from
  while (i < text.length && text[i] == ' ') i++
  return i
}
