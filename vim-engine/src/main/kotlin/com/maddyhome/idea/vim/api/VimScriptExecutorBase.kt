/*
 * Copyright 2003-2026 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.api

import com.github.neshkeev.vimperor.match.Matches
import com.github.neshkeev.vimperor.script.SourcedScripts
import com.maddyhome.idea.vim.diagnostic.vimLogger
import com.maddyhome.idea.vim.ex.ExException
import com.maddyhome.idea.vim.ex.FinishException
import com.maddyhome.idea.vim.helper.exitVisualMode
import com.maddyhome.idea.vim.history.VimHistory
import com.maddyhome.idea.vim.register.RegisterConstants.LAST_COMMAND_REGISTER
import com.maddyhome.idea.vim.state.mode.inVisualMode
import com.maddyhome.idea.vim.vimscript.model.CommandLineVimLContext
import com.maddyhome.idea.vim.vimscript.model.ExecutionResult
import com.maddyhome.idea.vim.vimscript.model.VimLContext
import com.maddyhome.idea.vim.vimscript.model.commands.Command
import com.maddyhome.idea.vim.vimscript.model.commands.RepeatCommand

abstract class VimScriptExecutorBase : VimscriptExecutor {
  private val logger = vimLogger<VimScriptExecutorBase>()
  override var executingVimscript = false
  override var executingIdeaVimRcConfiguration = false
  override var executingFile = false

  @Throws(ExException::class)
  override fun execute(
    script: String,
    editor: VimEditor,
    context: ExecutionContext,
    skipHistory: Boolean,
    indicateErrors: Boolean,
    vimContext: VimLContext?,
  ): ExecutionResult {
    try {
      injector.vimscriptExecutor.executingVimscript = true
      var finalResult: ExecutionResult = ExecutionResult.Success

      val myScript = injector.vimscriptParser.parse(script)
      myScript.units.forEach { it.vimContext = vimContext ?: myScript }

      // Surface syntax errors from parsing. The parser recovers from these (dropping the offending lines) instead
      // of throwing, so the executor is the place to report them. Only shown when the caller asks for it; otherwise
      // the parser has already logged them as warnings.
      val parseErrors = injector.vimscriptParser.lastParseErrors
      if (parseErrors.isNotEmpty()) {
        finalResult = ExecutionResult.Error
        if (indicateErrors) {
          parseErrors.forEach { injector.messages.appendErrorMessage(editor, it) }
        }
      }

      // Record the command in the history before executing it
      if (!skipHistory) {
        injector.historyGroup.addEntry(VimHistory.Type.Command, script)
      }

      for (unit in myScript.units) {
        try {
          val result = unit.execute(editor, context)
          if (result is ExecutionResult.Error) {
            finalResult = ExecutionResult.Error
            if (indicateErrors) {
              injector.messages.indicateError()
            }
          }
        } catch (e: ExException) {
          if (e is FinishException) {
            break
          }
          finalResult = ExecutionResult.Error
          if (indicateErrors) {
            injector.messages.appendErrorMessage(editor, e.message)
          } else {
            logger.warn("Failed while executing $unit. " + e.message)
          }
        } catch (e: NotImplementedError) {
          if (indicateErrors) {
            injector.messages.appendErrorMessage(editor, "Not implemented yet :(")
          }
        } catch (e: Exception) {
          logger.warn(e.toString())
          if (injector.application.isUnitTest()) {
            throw e
          }
        }
      }

      // The second of `:match`'s two repaint hooks. The key handler covers what a reader types; a
      // `:s` from a script or a mapping never goes through it, and a standing highlight that only
      // followed typed edits would be exactly as wrong as one that followed none.
      Matches.repaint(editor)

      if (!skipHistory && myScript.units.size == 1 && myScript.units[0] is Command && myScript.units[0] !is RepeatCommand) {
        injector.registerGroup.storeTextSpecial(LAST_COMMAND_REGISTER, script)
      }
      return finalResult
    } finally {
      injector.vimscriptExecutor.executingVimscript = false

      // Initialize any extensions that were enabled during execution of this vimscript
      // See the doc of this function for details
      enableDelayedExtensions()
    }
  }

  protected open fun enableDelayedExtensions() {
    injector.extensionRegistrator.enableDelayedExtensions()
  }

  override fun executeFile(path: String, editor: VimEditor, fileIsIdeaVimRcConfig: Boolean, indicateErrors: Boolean) {
    val context = injector.executionContextManager.getEditorExecutionContext(editor)
    val wasExecutingFile = injector.vimscriptExecutor.executingFile
    injector.vimscriptExecutor.executingFile = true
    try {
      if (fileIsIdeaVimRcConfig) {
        injector.vimscriptExecutor.executingIdeaVimRcConfiguration = true
      }
      ensureFileIsSaved(path)
      // Before the file runs, not after, so that a script that fails half way through is still
      // listed - which is exactly when someone types `:scriptnames` to find out what ran.
      SourcedScripts.record(path)
      execute(injector.fileSystem.readText(path), editor, context, skipHistory = true, indicateErrors)
    } catch (e: VimFileReadException) {
      if (indicateErrors) {
        injector.messages.showErrorMessage(editor, e.message!!)
      } else {
        logger.warn("Failed to read file ${e.path}: ${e.reason}")
      }
    } finally {
      // Save/restore (not just reset) so a nested `:source` inside a sourced file doesn't clear the flag too early.
      injector.vimscriptExecutor.executingFile = wasExecutingFile
      if (fileIsIdeaVimRcConfig) {
        injector.vimrcFileState.saveFileState(path)
        injector.vimscriptExecutor.executingIdeaVimRcConfiguration = false
      }
    }
  }

  protected abstract fun ensureFileIsSaved(path: String)

  @Throws(ExException::class)
  override fun executeLastCommand(editor: VimEditor, context: ExecutionContext): Boolean {
    val reg = injector.registerGroup.getRegister(editor, context, ':') ?: return false
    val text = reg.text ?: return false
    if (editor.inVisualMode) {
      // The marks are the selection that is on screen now, taken as Visual exits. A command that
      // already starts with `'<,'>` keeps that range, and the line is not stored again: repeating
      // `s/^/-/` has to stay `s/^/-/`.
      editor.exitVisualMode()
      val command = VISUAL_RANGE + text.removePrefix(VISUAL_RANGE)
      execute(command, editor, context, skipHistory = true, indicateErrors = true, CommandLineVimLContext)
    } else {
      execute(text, editor, context, skipHistory = false, indicateErrors = true, CommandLineVimLContext)
    }
    return true
  }

  private companion object {
    const val VISUAL_RANGE = "'<,'>"
  }
}
