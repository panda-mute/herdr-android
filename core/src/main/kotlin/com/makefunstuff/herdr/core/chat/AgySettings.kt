package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.ssh.HerdrCommands
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException

/** The CLI is the authority for available models, modes and account quotas. */
object AgySettings {
    fun supports(kind: String?) = kind in setOf("agy", "antigravity", "antigravity-cli", "antigravity_cli")
    data class Model(val id: String, val name: String)
    data class ModelGroup(
        val name: String,
        val baseId: String,
        val defaultId: String,
        val variants: Map<String, String>,
    ) {
        val efforts: List<String> get() = EFFORTS.filter { it in variants }
        fun idFor(effort: String?): String =
            effort?.trim()?.lowercase()?.let { variants[it] } ?: variants["high"] ?: defaultId
    }

    val EFFORTS = listOf("low", "medium", "high", "xhigh", "max")
    private val ALL_EFFORTS = listOf("none") + EFFORTS
    private val NAME_EFFORT = Regex("^(.*\\S)\\s*\\(([A-Za-z]+)\\)$")
    private val ID_EFFORT = Regex("^(.+)-([a-z]+)$")
    private val ID = Regex("[A-Za-z0-9._:/@+-]{1,200}")
    val COMMAND = "sh -c " + HerdrCommands.quote("""
        for p in "${'$'}(command -v agy 2>/dev/null)" "${'$'}HOME/.local/bin/agy" /opt/homebrew/bin/agy /usr/local/bin/agy; do
          if [ -n "${'$'}p" ] && [ -x "${'$'}p" ]; then exec "${'$'}p" models; fi
        done
        exit 127
    """.trimIndent())
    fun models(text: String): List<Model> = text.lineSequence().mapNotNull { line ->
        val fields = line.split('\t', limit = 2)
        if (fields.size != 2 || !ID.matches(fields[0]) || fields[1].isBlank()) null
        else Model(fields[0], fields[1].trim())
    }.distinctBy { it.id }.toList()

    fun stripEffort(id: String): String {
        val m = ID_EFFORT.matchEntire(id.trim())
        return if (m != null && m.groupValues[2] in ALL_EFFORTS) m.groupValues[1] else id.trim()
    }

    /** Groups flat `agy models` variants (e.g. `gemini-4-neon-high`, `gemini-4-neon-low`) by base model and effort. */
    fun groupModels(models: List<Model>): List<ModelGroup> {
        class Acc(val name: String, val baseId: String, val defaultId: String, val variants: LinkedHashMap<String, String> = linkedMapOf())
        val groups = linkedMapOf<String, Acc>()
        for (model in models) {
            val nameMatch = NAME_EFFORT.matchEntire(model.name)
            val nameEffort = nameMatch?.groupValues?.get(2)?.lowercase()?.takeIf { it in ALL_EFFORTS }
            val idMatch = ID_EFFORT.matchEntire(model.id)
            val idEffort = idMatch?.groupValues?.get(2)?.takeIf { it in ALL_EFFORTS }
            val baseName = if (nameEffort != null) nameMatch!!.groupValues[1].trim() else model.name
            val effort = nameEffort ?: idEffort
            val key = baseName.lowercase()
            val acc = groups.getOrPut(key) { Acc(baseName, stripEffort(model.id), model.id) }
            if (effort != null) acc.variants.putIfAbsent(effort, model.id)
        }
        return groups.values.map { ModelGroup(it.name, it.baseId, it.defaultId, it.variants.toMap()) }
    }

    /** Matches the active model group and effort level from transcript metadata (`model` / `effort`). */
    fun currentSelection(groups: List<ModelGroup>, modelId: String?, effort: String?): Pair<ModelGroup?, String?> {
        val cleanModel = modelId?.trim()?.ifEmpty { null }
        val resolvedEffort = effort?.trim()?.lowercase()?.takeIf { it in ALL_EFFORTS }
            ?: cleanModel?.let { ID_EFFORT.matchEntire(it)?.groupValues?.get(2)?.takeIf { e -> e in ALL_EFFORTS } }
        val stripped = cleanModel?.let(::stripEffort)
        val group = if (cleanModel == null) null else groups.firstOrNull { g ->
            g.variants.values.any { it.equals(cleanModel, ignoreCase = true) } ||
                g.defaultId.equals(cleanModel, ignoreCase = true) ||
                g.baseId.equals(cleanModel, ignoreCase = true) ||
                g.name.equals(cleanModel, ignoreCase = true) ||
                (stripped != null && g.baseId.equals(stripped, ignoreCase = true))
        }
        return group to resolvedEffort
    }

    fun modelCommand(id: String): String {
        require(ID.matches(id))
        return "/model $id"
    }

    fun effortCommand(level: String): String {
        val clean = level.trim().lowercase()
        require(clean in ALL_EFFORTS)
        return "/effort $clean"
    }

    private val MENU_HINT = Regex("(?i)(↑/↓|↑↓)\\s*(navigate|select)|\\benter\\s+(?:to\\s+)?(confirm|save|select|submit)\\b")

    /** Only explicit CLI menus, never an ordinary `> prompt`, quota viewer or model output. */
    fun prompt(screen: String): BlockedPrompt? = prompt(screen, BlockedPrompt.parse(screen))

    /** The same for a [menu] read off [screen] already. */
    internal fun prompt(screen: String, menu: BlockedPrompt?): BlockedPrompt? {
        if (screen.lineSequence().any { it.trim().removePrefix("└").trim() in setOf("Settings", "Switch Model", "Models & Quota") } || modes(screen) != null) return null
        if (menu == null) return null
        // Check the menu's own footer (immediately beneath the options), never a global `esc to cancel` status bar.
        return menu.takeIf { it.options.size >= 2 && it.hint?.let(MENU_HINT::containsMatchIn) == true }
    }

    fun modes(screen: String): BlockedPrompt? = BlockedPrompt.parse(screen)?.takeIf { p ->
        screen.contains("Agent Mode") && screen.contains("enter Save") &&
            p.options.size >= 2 && p.options.all { it.label.removeSuffix(" (current)") in setOf("default", "accept-edits", "auto", "plan") }
    }

    private suspend fun waitScreen(api: AgentPort, pane: String, accepts: (String) -> Boolean): String {
        repeat(20) {
            val text = api.read(pane, 160, visible = true)
            if (accepts(text)) return text
            delay(150)
        }
        throw IOException("The agy menu didn't open. Check its terminal.")
    }

    /** Opens the actual picker; no guessed /mode command or blind Shift+Tab cycling. */
    suspend fun openModes(api: AgentPort, pane: String): BlockedPrompt {
        api.type(pane, "/config")
        waitScreen(api, pane) { it.contains("Settings") && Regex("(?m)^\\s*> Agent Mode\\s+").containsMatchIn(it) }
        api.keys(pane, listOf("enter"), false)
        return modes(waitScreen(api, pane) { modes(it) != null })!!
    }

    suspend fun openModels(api: AgentPort, pane: String): BlockedPrompt {
        api.type(pane, "/model")
        val screen = waitScreen(api, pane) { it.contains("Switch Model") && it.contains("enter Select") }
        return BlockedPrompt.parse(screen)?.takeIf { it.options.size >= 2 }
            ?: throw IOException("Couldn't read agy's model picker. Check its terminal.")
    }

    /** Copies every page of the quota viewer; does not infer limits from token counts. */
    suspend fun usage(api: AgentPort, pane: String): String {
        api.type(pane, "/usage")
        var page = waitScreen(api, pane) { it.contains("Models & Quota") }
        val pages = mutableListOf<String>()
        try {
            repeat(32) {
                val content = page.substringAfter("Models & Quota", page).substringBefore("↑/↓").lines()
                    .filterNot { it.trim().startsWith("Account:") || it.contains("? for shortcuts") ||
                        Regex("\\(\\d+[–-]\\d+ of \\d+ lines\\)").containsMatchIn(it) }.joinToString("\n").trim()
                if (content !in pages) pages += content
                val range = Regex("\\((\\d+)[–-](\\d+) of (\\d+) lines\\)").find(page)
                if (range == null || range.groupValues[2] == range.groupValues[3]) return pages.joinToString("\n\n")
                api.keys(pane, listOf("pgdn"), false)
                val previousRange = range.value
                page = waitScreen(api, pane) { next ->
                    val nextRange = Regex("\\(\\d+[–-]\\d+ of \\d+ lines\\)").find(next)?.value
                    nextRange != null && nextRange != previousRange
                }
            }
            throw IOException("The agy quota viewer has too many pages. Check its terminal.")
        } finally {
            withContext(NonCancellable) {
                try {
                    val visible = api.read(pane, 160, visible = true)
                    if (visible.contains("Models & Quota") || visible.contains("pgup/pgdown Page"))
                        api.keys(pane, listOf("esc"), false)
                } catch (_: Exception) { }
            }
        }
    }
}
