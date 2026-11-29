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
import com.maddyhome.idea.vim.api.options
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `%` is a bracket jump, and a counted `%` is a jump to a line.
 *
 * The two are one action, and the action remembers which one it just was. A counted `%` leaves it
 * linewise. The next `d%` is a bracket jump and has to be inclusive, or it deletes the whole line
 * the caret is on. `d100%` is the other way round: the count belongs to the operator's command, and
 * that delete stays linewise.
 */
class PercentMotionTest {

  private class Session(text: String) {
    val fake = FakeEditor(text)
    val host = VimHost().also { it.start() }

    init {
      KeyHandler.getInstance().fullReset(host.editorFor(fake))
    }

    fun type(text: String) = text.forEach { host.type(fake, it.toString()) }

    val content: String get() = fake.document.content
  }

  /** `$` lands on the closing bracket. `d%` then deletes the pair and leaves the text in front. */
  @Test
  fun `test d percent deletes a bracket pair`() {
    val session = Session("Foo[Bar]")

    session.type("\$d%")

    assertEquals("Foo", session.content)
  }

  /**
   * `25%` on one line does not move, and it used to leave the next `d%` linewise.
   *
   * `'nostartofline'` keeps the caret on the bracket, which is where the counted `%` left it. A
   * linewise `d%` deletes `Foo[Bar]` outright.
   */
  @Test
  fun `test d percent after a counted percent deletes the bracket pair`() {
    val session = Session("Foo[Bar]")
    injector.options(session.host.editorFor(session.fake)).startofline = false

    session.type("\$25%d%")

    assertEquals("Foo", session.content)
  }

  /** The count is on the operator, so this delete is the whole file, not a characterwise span. */
  @Test
  fun `test d with a count percent deletes every line`() {
    val session = Session("one\ntwo\nthree\nfour\nfive\nsix\nseven\neight")

    session.type("d100%")

    assertEquals("", session.content)
  }
}
