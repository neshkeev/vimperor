/*
 * Copyright 2003-2026 The IdeaVim authors
 *
 * Use of this source code is governed by an MIT-style
 * license that can be found in the LICENSE.txt file or at
 * https://opensource.org/licenses/MIT.
 */

package com.maddyhome.idea.vim.api

interface VimFile {
  companion object {
    /**
     * Sentinel [selectFile] count value meaning "select the last open file" (used by `:last`).
     *
     * This value must stay in sync between every caller and every implementation. It was previously
     * a bare magic number that drifted apart (`:last` passed `999` while the implementations checked
     * for `99`), which silently broke the `:last` command. Naming it keeps the two ends from diverging.
     */
    const val LAST_FILE_SENTINEL: Int = 99
  }

  /**
   * Builds the `:file` / Ctrl-G message string for the given editor.
   * @return the message to display, or null if no info is available
   */
  fun displayFileInfo(vimEditor: VimEditor, fullPath: Boolean): String?
  fun displayHexInfo(editor: VimEditor)
  fun displayLocationInfo(editor: VimEditor)

  /**
   * The buffers open in this window, in the order Vim would number them from 1.
   *
   * `:ls` and `:buffer name` are the only two callers, and both of them need the *list* rather than
   * a way to reach one - which is why this is here and not on [VimEditor]. Neither host has buffers:
   * IntelliJ has the files open in a project and VS Code has the tabs in the workbench, and each
   * answers with what it has.
   *
   * Only buffers the host can say something about are listed. Vim numbers every buffer it has ever
   * loaded, including ones with nothing but a name, and neither host keeps that list.
   */
  fun getBuffers(context: ExecutionContext): List<VimBuffer>

  /**
   * The current buffer's name, as Vim's `%` register and `%` on the command line report it.
   *
   * Vim's is the name *as typed*, which is a path relative to the current directory rather than a bare file name.
   * Neither host has a current directory, so each answers with the nearest thing it does have - IdeaVim the content
   * root, this fork the workspace folder - which is also what `<C-G>` reports for the same file.
   *
   * Null when the buffer has no name at all. `%` then does not exist, rather than existing and being empty.
   */
  fun bufferName(editor: VimEditor): String? = null

  /** The same buffer's full path on disk, for `%:p`. Null when it is not a file. */
  fun fullPathBufferName(editor: VimEditor): String? = null

  /**
   * The alternate buffer's name, as Vim's `#` register reports it: the buffer that was current before this one.
   *
   * Null when nothing has been left yet, which is the whole of a session that has opened one file.
   */
  fun alternateBufferName(editor: VimEditor): String? = null

  /**
   * Selects the previous (alternate) tab/buffer.
   * @return true on success, false if there is no previous tab (caller should indicate error)
   */
  fun selectPreviousTab(context: ExecutionContext): Boolean
  fun saveFile(editor: VimEditor, context: ExecutionContext)
  fun saveFiles(editor: VimEditor, context: ExecutionContext)
  fun closeFile(editor: VimEditor, context: ExecutionContext)
  fun closeFile(number: Int, context: ExecutionContext)
  fun selectFile(count: Int, context: ExecutionContext): Boolean
  fun selectNextFile(count: Int, context: ExecutionContext)
  fun createFile(filename: String, context: ExecutionContext, content: String?, editor: VimEditor)

  /**
   * Opens a file by name or path.
   * @return null on success, or an error message string on failure
   */
  fun openFile(filename: String, context: ExecutionContext, focusEditor: Boolean = true): String?

  /**
   * Finds a file by name or path, searching home directory, absolute path, content roots, and PSI index.
   * Returns the absolute file path as a String, or null if not found.
   *
   * In split (Remote Development) mode this goes via RPC to the backend where
   * ProjectRootManager and FilenameIndex are available.
   */
  fun findFile(filename: String, context: ExecutionContext): String? = null

  /**
   * Lists files and directories matching a partial path prefix for command-line completion.
   *
   * @param pathPrefix The partial path typed by the user (may be empty, relative, absolute, or start with ~/)
   * @param context Execution context for project resolution
   * @return List of matching file/directory paths (directories end with '/'), sorted alphabetically
   */
  fun listFilesForCompletion(pathPrefix: String, context: ExecutionContext): List<String> = emptyList()

  /**
   * The programs on `PATH`, and the directories of the project, matching a partial shell command.
   *
   * Tab after `:!` and after `:write !` / `:read !`. Directories end with `/`, the same way
   * [listFilesForCompletion] spells them, so a second Tab can carry on into one. Empty where the
   * host has no process environment to read, which is every host until it says otherwise.
   */
  fun listShellCommandsForCompletion(commandPrefix: String, context: ExecutionContext): List<String> = emptyList()

  /**
   * The directory a relative path is resolved against, as `:pwd` prints it.
   *
   * Vim's current directory is a real one that `:cd` moves; neither host has that. IntelliJ has the
   * project's base directory and VS Code has the workspace folder, and each is the thing relative
   * paths are already resolved against here - so `:pwd` prints what the host means, and `:cd` is
   * the command neither can honour.
   *
   * Null when there is no folder open, which is a window VS Code will happily give you.
   */
  fun getWorkingDirectory(context: ExecutionContext): String? = null

  fun getProjectId(project: Any): String

  /**
   * Focuses or opens a new VimEditor by [documentPath]
   */
  fun selectEditor(projectId: String, documentPath: String, protocol: String): VimEditor?
}
