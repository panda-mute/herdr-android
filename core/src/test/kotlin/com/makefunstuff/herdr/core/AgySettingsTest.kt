package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.chat.*
import kotlin.test.*

class AgySettingsTest {
    @Test fun readsCatalogAndRejectsMultilineCommands() {
        val models = AgySettings.models("Fetching available models...\ngemini-4-neon-high\tGemini 4 Neon (High)\n")
        assertEquals("gemini-4-neon-high", models.single().id)
        assertEquals("/model gemini-4-neon-high", AgySettings.modelCommand(models.single().id))
        assertFailsWith<IllegalArgumentException> { AgySettings.modelCommand("test\n/exit") }
    }
    @Test fun recognizesActualEditApprovalWithoutServerBlockedStatus() {
        val screen = """
Create file
──────────────────────────────────────────
/tmp/test.txt  +1
  1  +  TEST

Allow creation of this file?
> 1. Yes, allow creation
  2. No, deny creation

  ↑/↓ Navigate · f full diff
esc to cancel                           Gemini 4 Neon · high
""".trimIndent()
        val p = assertNotNull(AgySettings.prompt(screen))
        assertEquals("Allow creation of this file?", p.question)
        assertEquals(2, p.options.size)
        assertEquals(listOf("down", "enter"), p.keysFor(1))
        assertNull(AgySettings.prompt("> Explain this code\nSome output\n? for shortcuts"))
    }
    @Test fun choosingAgyApprovalStepsNavigationKeysBeforeEnter() = kotlinx.coroutines.runBlocking {
        val screen = """
            Run this command?
            Requesting permission for:
            python3 - <<'EOF'

            > 1. Yes, run command
              2. Always allow in this conversation
              3. Always allow for commands matching this pattern
              4. No, cancel

              ↑/↓ Navigate · enter select · esc cancel
        """.trimIndent()
        val p = assertNotNull(AgySettings.prompt(screen))
        val sent = mutableListOf<List<String>>()
        val port = object : AgentPort {
            override suspend fun read(paneId: String, lines: Int, visible: Boolean, ansi: Boolean) = screen
            override suspend fun status(paneId: String) = com.makefunstuff.herdr.core.api.AgentStatus.Blocked
            override suspend fun keys(paneId: String, keys: List<String>, named: Boolean) { sent += keys }
            override suspend fun type(paneId: String, text: String) {}
            override suspend fun prompt(paneId: String, text: String) = true
        }
        AgentInput.choose(port, "p1", p, 0, named = true)
        assertEquals(listOf(listOf("enter")), sent)
        sent.clear()
        AgentInput.choose(port, "p1", p, 1, named = true)
        assertEquals(listOf(listOf("down"), listOf("enter")), sent)
        sent.clear()
        AgentInput.choose(port, "p1", p, 2, named = true)
        assertEquals(listOf(listOf("down"), listOf("down"), listOf("enter")), sent)
    }
    @Test fun readsAvailableModesWithoutInventingAuto() {
        val screen = """
Settings
  Agent Mode
  > default (current)
    accept-edits
    plan
  Animation Speed               medium

Keyboard: ↑/↓ Navigate  enter Save  esc Cancel
""".trimIndent()
        val modes = assertNotNull(AgySettings.modes(screen))
        assertEquals(listOf("default (current)", "accept-edits", "plan"), modes.options.map { it.label })
        assertNull(AgySettings.prompt(screen))
    }
    @Test fun modelPickerIsNotAnApprovalAndKeepsItsRows() {
        val screen = "Switch Model\n\n> Gemini 4 Neon (current)\n  Claude Sonnet 5.5\n\nKeyboard: ↑/↓ Navigate  ←/→ Effort  enter Select  esc Go Back"
        assertNull(AgySettings.prompt(screen))
        assertEquals(listOf("down", "enter"), BlockedPrompt.parse(screen)!!.keysFor(1))
        val usage = "└ Models & Quota\n> GEMINI MODELS\n  Weekly Limit Remaining\n↑/↓ Scroll · esc Close"
        assertNull(AgySettings.prompt(usage))
    }
    @Test fun requestCountsDoNotInventContextWindowOrAccumulateReplays() {
        val t = AgyTranscript()
        val record = """{"step_index":1,"type":"PLANNER_RESPONSE","model":"claude-sonnet-5-5","input_tokens":1000,"cache_read_tokens":9000,"output_tokens":120}"""
        t.feed(record); t.feed(record)
        // agy counts what came from the cache apart: the request filled both.
        assertEquals(10000L, t.use?.used)
        assertEquals(9000L, t.use?.cacheReadTokens)
        assertEquals(120L, t.use?.outputTokens)
        assertNull(t.use?.window)
        assertNull(t.use?.percent)
    }
    @Test fun parsesNarrowTerminalWrappedAgyApprovalOptionsAndHint() {
        val screen = """
Command
────────────────────────────────────────────────────
Requesting permission for:
  go vet ./... && go test -v ./... && make build

Run this command?
> 1. Yes, run command
  2. Yes, and always allow in this conversation for
commands that start with 'go test -v ./...'
  3. Yes, and always allow for commands that start
with 'go test -v ./...' (Persist to settings.json)
  4. No, cancel

  ↑/↓ Navigate · tab Amend · ctrl+g edit/expand comm
esc to cancel                  Gemini 4 Neon · high
""".trimIndent()
        val p = assertNotNull(AgySettings.prompt(screen))
        assertEquals("Run this command?", p.question)
        assertEquals(
            listOf(
                "Yes, run command",
                "Yes, and always allow in this conversation for commands that start with 'go test -v ./...'",
                "Yes, and always allow for commands that start with 'go test -v ./...' (Persist to settings.json)",
                "No, cancel",
            ),
            p.options.map { it.label },
        )
        assertEquals(0, p.selected)
        assertEquals(listOf("enter"), p.keysFor(0))
        assertEquals(listOf("down", "down", "down", "enter"), p.keysFor(3))
        assertTrue(p.hintKeys.any { it.key == "tab" && it.label == "Amend" })

        // Cursor on option 3 after a col-0 wrapped option 2 must still recover options 1..4.
        val onThree = screen
            .replace("> 1. Yes, run command", "  1. Yes, run command")
            .replace("  3. Yes, and always allow", "> 3. Yes, and always allow")
        val p3 = assertNotNull(AgySettings.prompt(onThree))
        assertEquals(p.options.map { it.label }, p3.options.map { it.label })
        assertEquals(2, p3.selected)
        assertEquals(listOf("up", "up", "enter"), p3.keysFor(0))
    }
    @Test fun choosingAgyCardOptionWorksWithoutServerBlockedStatus() = kotlinx.coroutines.runBlocking {
        val screen = """
Run this command?
Requesting permission for:
  cargo test

> 1. Yes, run command
  2. No, cancel

  ↑/↓ Navigate · enter select · esc cancel
""".trimIndent()
        val p = assertNotNull(AgySettings.prompt(screen))
        val sent = mutableListOf<Pair<List<String>, Boolean>>()
        val port = object : AgentPort {
            override suspend fun read(paneId: String, lines: Int, visible: Boolean, ansi: Boolean) = screen
            override suspend fun status(paneId: String) = com.makefunstuff.herdr.core.api.AgentStatus.Working
            override suspend fun keys(paneId: String, keys: List<String>, named: Boolean) { sent += keys to named }
            override suspend fun type(paneId: String, text: String) {}
            override suspend fun prompt(paneId: String, text: String) = true
        }
        AgentInput.choose(port, "p1", p.question, 0, p.options[0].label, p.details, named = false)
        assertEquals(listOf(listOf("enter") to false), sent)
    }
    @Test fun sameToleratesLineWrapReflowAndRetriesTransientRepaint() = kotlinx.coroutines.runBlocking {
        val wide = """
Command
────────────────────────────────────────────────────────────────────────
Requesting permission for:
  go vet ./... && go test -v ./... && make build

Run this command?
> 1. Yes, run command
  2. Yes, and always allow in this conversation for commands that start with 'go test'
  3. No, cancel

  ↑/↓ Navigate · tab Amend · esc to cancel
""".trimIndent()
        val narrow = """
Command
────────────────────────────────────────────────────
Requesting permission for:
  go vet ./... && go test -v ./... &&
make build

Run this command?
> 1. Yes, run command
  2. Yes, and always allow in this conversation for
commands that start with 'go test'
  3. No, cancel

  ↑/↓ Navigate · tab Amend · esc to cancel
""".trimIndent()
        val asked = assertNotNull(AgySettings.prompt(wide))
        val reflowed = assertNotNull(AgySettings.prompt(narrow))
        assertTrue(asked.same(reflowed))

        // First read catches a blank mid-repaint frame; second read returns the reflowed prompt and succeeds.
        var reads = 0
        val sent = mutableListOf<List<String>>()
        val port = object : AgentPort {
            override suspend fun read(paneId: String, lines: Int, visible: Boolean, ansi: Boolean) =
                if (reads++ == 0) "Command\n" else narrow
            override suspend fun status(paneId: String) = com.makefunstuff.herdr.core.api.AgentStatus.Blocked
            override suspend fun keys(paneId: String, keys: List<String>, named: Boolean) { sent += keys }
            override suspend fun type(paneId: String, text: String) {}
            override suspend fun prompt(paneId: String, text: String) = true
        }
        AgentInput.choose(port, "p1", asked, 0, named = false)
        assertEquals(2, reads)
        assertEquals(listOf(listOf("enter")), sent)

        // A genuinely different command still rejects with the exact mismatch reason.
        val different = wide.replace("make build", "rm -rf /tmp/x")
        val changedPort = object : AgentPort {
            override suspend fun read(paneId: String, lines: Int, visible: Boolean, ansi: Boolean) = different
            override suspend fun status(paneId: String) = com.makefunstuff.herdr.core.api.AgentStatus.Blocked
            override suspend fun keys(paneId: String, keys: List<String>, named: Boolean) {}
            override suspend fun type(paneId: String, text: String) {}
            override suspend fun prompt(paneId: String, text: String) = true
        }
        val err = assertFailsWith<AgentInput.Changed> { AgentInput.choose(changedPort, "p1", asked, 0, named = false) }
        assertTrue(err.message!!.contains("(details)"), "Expected details mismatch reason: ${err.message}")
    }
    @Test fun stripsAntigravityBannerAndMatchesTruncatedDetailsAcrossWidths() {
        val wide = """
Antigravity CLI   v1.2.3
Requesting permission for:
  go vet ./... && go test -v ./... && make build && scp bin/server host:/tmp/server
  ... (10 lines hidden)

Run this command?
> 1. Yes, run command
  2. No, cancel

  ↑/↓ Navigate · tab Amend · esc to cancel
""".trimIndent()
        val narrower = """
Antigravity CLI   v1.2.3
Requesting permission for:
  go vet ./... && go test -v ./... && make build && scp bin/server...

Run this command?
> 1. Yes, run command
  2. No, cancel

  ↑/↓ Navigate · tab Amend · esc to cancel
""".trimIndent()
        val pWide = assertNotNull(AgySettings.prompt(wide))
        val pNarrow = assertNotNull(AgySettings.prompt(narrower))
        assertFalse(pWide.details.any { it.startsWith("Antigravity CLI") })
        assertTrue(pWide.same(pNarrow))
        assertTrue(pNarrow.same(pWide))

        val differentTruncated = narrower.replace("go vet ./... && go test", "rm -rf /var/data && echo")
        val pDiff = assertNotNull(AgySettings.prompt(differentTruncated))
        assertFalse(pWide.same(pDiff))
    }
    @Test fun groupsAgyModelsByBaseNameAndEffort() {
        val catalog = AgySettings.models(
            """
            gemini-4-neon-low	Gemini 4 Neon (Low)
            gemini-4-neon-medium	Gemini 4 Neon (Medium)
            gemini-4-neon-high	Gemini 4 Neon (High)
            claude-sonnet-5-5-medium	Claude Sonnet 5.5 (Medium)
            claude-sonnet-5-5-high	Claude Sonnet 5.5 (High)
            gemini-flash	Gemini Flash
            """.trimIndent(),
        )
        val groups = AgySettings.groupModels(catalog)
        assertEquals(listOf("Gemini 4 Neon", "Claude Sonnet 5.5", "Gemini Flash"), groups.map { it.name })
        assertEquals(listOf("low", "medium", "high"), groups[0].efforts)
        assertEquals("gemini-4-neon-high", groups[0].idFor(null))
        assertEquals("gemini-4-neon-low", groups[0].idFor("low"))
        assertEquals("claude-sonnet-5-5-high", groups[1].idFor("low")) // falls back to high when low unavailable
        assertEquals(emptyList(), groups[2].efforts)

        val (activeGroup, activeEffort) = AgySettings.currentSelection(groups, "gemini-4-neon-medium", null)
        assertEquals("Gemini 4 Neon", activeGroup?.name)
        assertEquals("medium", activeEffort)
        assertEquals("/effort high", AgySettings.effortCommand("HIGH"))
        assertFailsWith<IllegalArgumentException> { AgySettings.effortCommand("turbo") }
    }
    @Test fun ignoresMultilineUserPromptEchoWhenWorkingStatusShowsEscToCancel() {
        val workingScreen = """
────────────────────────────────────────────────────────────
> @/home/xuwei/.cache/herdr-android/uploads/20261223-052043-2106/1000089236.jpg
  @/home/xuwei/.cache/herdr-android/uploads/20261223-052043-6f30/1000089235.jpg
  @/home/xuwei/.cache/herdr-android/uploads/20261223-052043-bbeb/1000089234.jpg 点击三次，还是同一个change

○ Thought for 5m 45s (Tracing user interaction flows...)
● Explored 3 files
esc to cancel                                              Gemini Neon · high
""".trimIndent()
        assertNull(AgySettings.prompt(workingScreen))

        // Even right above an `esc to cancel` status bar with no thought lines in between.
        val rightAboveEsc = """
────────────────────────────────────────────────────────────
> @/tmp/a.jpg
  @/tmp/b.jpg
  @/tmp/c.jpg

esc to cancel                                              Gemini Neon · high
""".trimIndent()
        assertNull(AgySettings.prompt(rightAboveEsc))
    }
    @Test fun matchesAgyFileEditDiffWithMoreLinesTruncationAcrossHeights() {
        val tall = """
────────────────────────────────────────────────────────────
/home/xuwei/workspace/repo/telegram/internal/store/store.go  +53
  30  +          return err
  31  +      }
  32  +      return nil
  33  +  }
  34  +
  35  +  func (s *Store) ensureColumn(table, column, colDef string) error {
  36  +      rows, err := s.db.Query(fmt.Sprintf("PRAGMA table_info(%s)", table))
  37  +      if err != nil {
  38  +          return fmt.Errorf("pragma table_info(%s): %w", table, err)
  39  +      }
  … 22 more lines (f for full diff)

  shift+tab to auto-approve file edits
Accept this file edit?
> 1. Yes, accept this change
  2. No, reject this change

  ↑/↓ Navigate · f full diff · ctrl+r Review
esc to cancel                                              Gemini Neon · high
""".trimIndent()
        val shorter = """
────────────────────────────────────────────────────────────
/home/xuwei/workspace/repo/telegram/internal/store/store.go  +53
  35  +  func (s *Store) ensureColumn(table, column, colDef string) error {
  36  +      rows, err := s.db.Query(fmt.Sprintf("PRAGMA table_info(%s)", table))
  37  +      if err != nil {
  38  +          return fmt.Errorf("pragma table_info(%s): %w", table, err)
  39  +      }
  … 27 more lines (f for full diff)

  shift+tab to auto-approve file edits
Accept this file edit?
> 1. Yes, accept this change
  2. No, reject this change

  ↑/↓ Navigate · f full diff · ctrl+r Review
esc to cancel                                              Gemini Neon · high
""".trimIndent()
        val pTall = assertNotNull(AgySettings.prompt(tall))
        val pShort = assertNotNull(AgySettings.prompt(shorter))
        assertTrue(pTall.same(pShort))
        assertTrue(pShort.same(pTall))

        val otherFile = shorter.replace("ensureColumn", "deleteColumn")
        val pOther = assertNotNull(AgySettings.prompt(otherFile))
        assertFalse(pTall.same(pOther))
        assertNotNull(pTall.detailsDiffPreview(pOther))
    }
}
