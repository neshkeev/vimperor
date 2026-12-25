/*
 * Copyright 2003-2026 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.action.ex

import com.maddyhome.idea.vim.vimscript.model.commands.ExCommandTree
import com.maddyhome.idea.vim.vimscript.model.commands.LazyExCommandInstance
import com.maddyhome.idea.vim.vimscript.model.commands.WriteCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class CommandLineParserTest {

  @Test
  fun `test parse simple command with argument`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("edit foo.txt"))
    assertEquals("edit", result.commandName)
    assertEquals("foo.txt", result.argumentPrefix)
    assertEquals(5, result.completionStart)
  }

  @Test
  fun `test parse abbreviated command`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("e foo.txt"))
    assertEquals("e", result.commandName)
    assertEquals("foo.txt", result.argumentPrefix)
    assertEquals(2, result.completionStart)
  }

  @Test
  fun `test parse command with path argument`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("edit src/main/"))
    assertEquals("edit", result.commandName)
    assertEquals("src/main/", result.argumentPrefix)
    assertEquals(5, result.completionStart)
  }

  @Test
  fun `test parse command with home path`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("e ~/.vim"))
    assertEquals("e", result.commandName)
    assertEquals("~/.vim", result.argumentPrefix)
    assertEquals(2, result.completionStart)
  }

  @Test
  fun `test parse command with empty argument`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("edit "))
    assertEquals("edit", result.commandName)
    assertEquals("", result.argumentPrefix)
    assertEquals(5, result.completionStart)
  }

  @Test
  fun `test parse command with multiple spaces before argument`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("edit   foo"))
    assertEquals("edit", result.commandName)
    assertEquals("foo", result.argumentPrefix)
    assertEquals(7, result.completionStart)
  }

  @Test
  fun `test parse with leading whitespace`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("  edit foo"))
    assertEquals("edit", result.commandName)
    assertEquals("foo", result.argumentPrefix)
    assertEquals(7, result.completionStart)
  }

  @Test
  fun `test parse bang command`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("edit! foo.txt"))
    assertEquals("edit", result.commandName)
    assertEquals("foo.txt", result.argumentPrefix)
    assertEquals(6, result.completionStart)
  }

  @Test
  fun `test parse write command`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("w output.txt"))
    assertEquals("w", result.commandName)
    assertEquals("output.txt", result.argumentPrefix)
    assertEquals(2, result.completionStart)
  }

  @Test
  fun `test parse source command with path`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("source ~/.ideavimrc"))
    assertEquals("source", result.commandName)
    assertEquals("~/.ideavimrc", result.argumentPrefix)
    assertEquals(7, result.completionStart)
  }

  @Test
  fun `test parse command name only returns command-name context`() {
    val result = assertIs<CommandNameCompletionContext>(parseCommandLineForCompletion("edit"))
    assertEquals("edit", result.prefix)
    assertEquals(0, result.completionStart)
  }

  @Test
  fun `test parse single letter abbreviation returns command-name context`() {
    val result = assertIs<CommandNameCompletionContext>(parseCommandLineForCompletion("e"))
    assertEquals("e", result.prefix)
    assertEquals(0, result.completionStart)
  }

  @Test
  fun `test parse partial abbreviation returns command-name context`() {
    val result = assertIs<CommandNameCompletionContext>(parseCommandLineForCompletion("vs"))
    assertEquals("vs", result.prefix)
    assertEquals(0, result.completionStart)
  }

  @Test
  fun `test parse command name with leading whitespace`() {
    val result = assertIs<CommandNameCompletionContext>(parseCommandLineForCompletion("  vs"))
    assertEquals("vs", result.prefix)
    assertEquals(2, result.completionStart)
  }

  @Test
  fun `test parse mixed case command name preserved`() {
    val result = assertIs<CommandNameCompletionContext>(parseCommandLineForCompletion("tabN"))
    assertEquals("tabN", result.prefix)
    assertEquals(0, result.completionStart)
  }

  @Test
  fun `test parse returns null for empty text`() {
    assertNull(parseCommandLineForCompletion(""))
  }

  @Test
  fun `test parse returns null for whitespace only`() {
    assertNull(parseCommandLineForCompletion("   "))
  }

  @Test
  fun `test parse returns null for non-letter start`() {
    assertNull(parseCommandLineForCompletion("123"))
  }

  @Test
  fun `test parse returns null for bang form without space`() {
    assertNull(parseCommandLineForCompletion("vs!"))
    assertNull(parseCommandLineForCompletion("edit!"))
  }

  @Test
  fun `test parse returns null for command followed by non-space chars`() {
    assertNull(parseCommandLineForCompletion("foo123"))
  }

  // The commands that take a file or a shell command. An empty tree, which the tests above use,
  // cannot tell `:w !gi` from a file name.

  private val commands = ExCommandTree().apply {
    addCommand("e[dit]", declared(fileArgument = true))
    addCommand("r[ead]", declared(fileArgument = true, shellCommandArgument = true))
    addCommand("w[rite]", declared(fileArgument = true, shellCommandArgument = true))
    addCommand("nm[ap]", declared())
  }

  private fun declared(fileArgument: Boolean = false, shellCommandArgument: Boolean = false) =
    LazyExCommandInstance(
      WriteCommand::class,
      null,
      fileArgument = fileArgument,
      shellCommandArgument = shellCommandArgument,
    )

  private fun parse(text: String) = parseCommandLineForCompletion(text, commands)

  @Test
  fun `test parse bang edit completes the file`() {
    val result = assertIs<ArgumentCompletionContext>(parse("edit! foo.txt"))
    assertEquals("edit", result.commandName)
    assertEquals("foo.txt", result.argumentPrefix)
    assertEquals(true, result.fileArgument)
  }

  @Test
  fun `test a forced write completes the file and not a program`() {
    val result = assertIs<ArgumentCompletionContext>(parse("w! output.txt"))
    assertEquals("w", result.commandName)
    assertEquals("output.txt", result.argumentPrefix)
    assertEquals(true, result.fileArgument)
  }

  @Test
  fun `test parse shell command program name`() {
    val result = assertIs<ShellProgramCompletionContext>(parse("!gi"))
    assertEquals("gi", result.prefix)
    assertEquals(1, result.completionStart)
  }

  @Test
  fun `test parse shell command without program`() {
    val result = assertIs<ShellProgramCompletionContext>(parse("!"))
    assertEquals("", result.prefix)
    assertEquals(1, result.completionStart)
  }

  @Test
  fun `test parse shell command argument`() {
    val result = assertIs<ArgumentCompletionContext>(parse("!cat fo"))
    assertEquals("fo", result.argumentPrefix)
    assertEquals(5, result.completionStart)
    assertEquals(true, result.fileArgument)
  }

  @Test
  fun `test parse shell command program given as a path`() {
    val result = assertIs<ArgumentCompletionContext>(parse("! /usr/bin/gi"))
    assertEquals("/usr/bin/gi", result.argumentPrefix)
    assertEquals(true, result.fileArgument)
  }

  @Test
  fun `test parse shell command completes only the last argument`() {
    val result = assertIs<ArgumentCompletionContext>(parse("!diff /tmp/a  /tmp/b"))
    assertEquals("/tmp/b", result.argumentPrefix)
    assertEquals(14, result.completionStart)
  }

  @Test
  fun `test parse read shell command program name`() {
    val result = assertIs<ShellProgramCompletionContext>(parse("r !gi"))
    assertEquals("gi", result.prefix)
    assertEquals(3, result.completionStart)
  }

  @Test
  fun `test parse read shell command with bang attached`() {
    val result = assertIs<ShellProgramCompletionContext>(parse("r!gi"))
    assertEquals("gi", result.prefix)
    assertEquals(2, result.completionStart)
  }

  @Test
  fun `test parse write shell command program name`() {
    val result = assertIs<ShellProgramCompletionContext>(parse("w  !gi"))
    assertEquals("gi", result.prefix)
    assertEquals(4, result.completionStart)
  }

  @Test
  fun `test parse write shell command argument`() {
    val result = assertIs<ArgumentCompletionContext>(parse("w !cat fo"))
    assertEquals("fo", result.argumentPrefix)
    assertEquals(7, result.completionStart)
    assertEquals(true, result.fileArgument)
  }

  @Test
  fun `test parse other command with bang argument is not a shell command`() {
    val result = assertIs<ArgumentCompletionContext>(parse("edit !fo"))
    assertEquals("!fo", result.argumentPrefix)
    assertEquals(true, result.fileArgument)
  }

  @Test
  fun `test an option argument is still the whole argument`() {
    val result = assertIs<ArgumentCompletionContext>(parseCommandLineForCompletion("set nu sy"))
    assertEquals("set", result.commandName)
    assertEquals("nu sy", result.argumentPrefix)
    assertEquals(false, result.fileArgument)
  }
}
