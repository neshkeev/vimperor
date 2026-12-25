/*
 * Copyright 2003-2023 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.intellij.vim.annotations

/**
 * [command] is formatted the same way it is formatted in Vim (with optional part in square brackets).
 *
 * [barSeparates] and [delimitedSections] say how a `|` in the argument is treated, which is the job Vim's command
 * table does with its `TRLBAR` flag. Repeat the annotation when the names one class declares need different answers -
 * `:s` takes two delimited sections and its `~` and `&` synonyms take none.
 *
 * [fileArgument] and [shellCommandArgument] are what Tab on the command line reads. A shell command argument is
 * `:write !{cmd}` and `:read !{cmd}`: the `!` starts a program, and a `|` inside it is passed to the shell.
 *
 * See `CommandVisitor.splitOffNextCommand` and `:help :bar`.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
@Repeatable
annotation class ExCommand(
  val command: String,
  /** One line saying what the command does, as [CommandOrMotion.description] describes. */
  val description: String = "",
  /** `false` when the command takes a `|` as part of its argument, so it can never be followed by another command */
  val barSeparates: Boolean = true,
  /** The number of delimiter-wrapped sections the argument holds, like the pattern and replacement of `:s/pat/sub/` */
  val delimitedSections: Int = 0,
  /** `true` when the argument is a file name, so Tab completes it as a path. `:e!` and `:w!` included. */
  val fileArgument: Boolean = false,
  /**
   * `true` when an argument that starts with `!` is a shell command, like `:read !ls` and `:write !ls`.
   * A `|` in that argument is passed to the shell. The bang glued to the name (`:w!`) is the command's own
   * modifier and is not this, except for `:read!`, whose bang form is the shell form.
   */
  val shellCommandArgument: Boolean = false,
)
