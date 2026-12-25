/*
 * Copyright 2026 Nikita Eshkeev
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.github.neshkeev.vimperor.vscode

import com.maddyhome.idea.vim.KeyHandler
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Tab after `:!` completes a program on `PATH`, and the words after it complete files.
 *
 * The parser used to take `!ls` as a command name, so Tab did nothing. The program list cannot
 * live in the engine: it is `java.nio` upstream and this host is Node, and `PATH` is this
 * process's. A file that is not executable is not a program, which is the case the mode bit is for.
 */
class ShellCompletionTest {

  private class RecordingDisplay : CommandLineDisplay {
    var shown: String? = null
      private set

    override fun show(text: String, caret: Int?) { shown = text }
    override fun showMatches(line: String?) {}
    override fun hide() {}
  }

  private class Session {
    val fake = FakeEditor("")
    val display = RecordingDisplay()
    val host = VimHost(commandLineDisplay = display).also { it.start() }

    init {
      KeyHandler.getInstance().fullReset(host.editorFor(fake))
    }

    fun complete(line: String): String? {
      host.key(fake, "<Esc>")
      ":$line".forEach { host.type(fake, it.toString()) }
      host.key(fake, "<Tab>")
      return display.shown
    }
  }

  @Test
  fun `test Tab completes a program on PATH`() {
    val bin = temporaryDirectory()
    val program = "$bin/gitx"
    writeFile(program, "#!/bin/sh\n")
    nodeFs.chmodSync(program, 493)
    writeFile("$bin/gitconfig", "")
    withPath(bin) {
      assertEquals(":!gitx", Session().complete("!gi"))
    }
  }

  @Test
  fun `test Tab after the program completes a file`() {
    val directory = temporaryDirectory()
    writeFile("$directory/notes.md", "")
    val bin = temporaryDirectory()
    writeFile("$bin/catx", "#!/bin/sh\n")
    nodeFs.chmodSync("$bin/catx", 493)
    withPath(bin) {
      assertEquals(":!catx $directory/notes.md", Session().complete("!catx $directory/no"))
    }
  }

  /** `:w !` is the same program completion. `:w!` is a forced write and is not. */
  @Test
  fun `test Tab after write bang completes a program`() {
    val bin = temporaryDirectory()
    writeFile("$bin/gitx", "#!/bin/sh\n")
    nodeFs.chmodSync("$bin/gitx", 493)
    withPath(bin) {
      assertEquals(":w !gitx", Session().complete("w !gi"))
    }
  }
}

private val nodeProcess: dynamic = js("process")

private fun withPath(directory: String, body: () -> Unit) {
  val previous = nodeProcess.env.PATH
  nodeProcess.env.PATH = directory
  try {
    body()
  } finally {
    nodeProcess.env.PATH = previous
  }
}
