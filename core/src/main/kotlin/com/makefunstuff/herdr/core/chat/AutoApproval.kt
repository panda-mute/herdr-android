package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.api.AgentStatus
import kotlinx.coroutines.delay

/**
 * Which of an agent's questions the app may answer Yes by itself, for an agent the person turned that on
 * for. It only ever presses a plain, one-time Yes, on a question whose whole text it has read. It never
 * allows anything for good, answers a question about what to do, starts a plan or trusts a folder.
 *
 * Commands that delete, publish, install or reach keys are left to the person unless they said
 * `everything`. That is told from the command's words, so it catches what is written plainly and
 * not what is hidden (a script's insides, a program with an innocent name): it saves taps, and is no sandbox.
 */
object AutoApproval {
    sealed interface Verdict {
        /** Press [option]; [what] it allows, for the list of what was approved. */
        data class Approve(val option: Int, val what: String) : Verdict
        /** The person's to answer, and [why], in a few words. */
        data class Leave(val why: String) : Verdict
    }

    private val I = setOf(RegexOption.IGNORE_CASE)
    private fun r(p: String) = Regex(p, I)

    /** A Yes to this one request and nothing more: "Yes, and switch to auto mode" or "Yes, I trust this folder" is not. */
    private val PLAIN_YES = r("^(yes|allow|approve|accept|proceed|allow once|yes, (proceed|approve|allow|allow once|allow creation|run( this| the)? command|accept this change))$")
    private val KEY = r("\\s*\\((?:[a-z]|enter|esc|tab)\\)$")

    /** Asking to write a file: Claude names it in the question, agy in the diff's header over it. */
    private val EDIT_NAMED = r("^do you want to (make this edit to|create|overwrite)\\s+(\\S.*)\\?$")
    private val EDIT = r("^(accept this file edit|allow creation of this file)\\?$")
    private val DIFF_HEADER = Regex("^(?=\\S*[/.])(\\S+)\\s+[+-]\\d+(?:\\s+[+-]\\d+)?$")
    /** Claude's dialog names the file without its folder: these could be anyone's, or a tool's settings, so the folder has to show. */
    private val AMBIGUOUS = r("^\\.|^[^.]+$|^(settings|config)\\b|\\.(ya?ml|toml|ini|conf|cfg|service)$")

    /**
     * What each CLI writes over a command. The screen is read upwards from the menu without a gap, so
     * finding it means the whole command was read; a line in a command that looks like the dialog's edge
     * ("• …", "> …") ends the reading early, and then it is missing.
     */
    private val HEADING = r("^bash command\\b|^fetch$|^would you like to run the following command\\?$|^requesting permission for:")

    /** Text the CLI left out of the question. */
    private val HIDDEN = r("\\b(more|hidden)\\s+lines?\\b|\\blines?\\s+(hidden|omitted|truncated)\\b|(…|(?<!/)\\.{3})\\s*$|^\\s*(…|\\.{3})")

    /** What [PromptTag] shows no warning for and still shouldn't pass unseen. */
    private val HOLD = listOf(
        r("\\|\\s*(sudo\\s+)?(ba|z|da|fi|k)?sh\\b|\\beval\\b|\\bbase64\\s+(-d|-D|--decode)\\b|\\bsource\\s+<\\(") to "runs code it doesn't show",
        r("(^|[\\s;&|(`])rm\\b|\\btruncate\\b|\\bmkfs|\\bwipefs\\b|\\bfdisk\\b|\\bdd\\b[^\\n]*\\bof=|>\\s*/dev/(sd|nvme|disk)") to "deletes files",
        r("\\b(kill|pkill|killall|shutdown|reboot|poweroff|halt)\\b|\\b(systemctl|service|launchctl)\\b") to "stops programs",
        r("\\bch(mod|own)\\b[^\\n]*(\\s-R\\b|\\s--recursive\\b|\\b777\\b)|\\bsetfacl\\b") to "changes permissions",
        r("\\b(ssh|scp|sftp|rsync|nc|ncat|telnet)\\s") to "reaches another machine",
        r("\\b(curl|wget)\\b[^\\n]*\\s(-d|-F|-T|-X|--data\\S*|--form|--upload-file|--request|--post-\\S+)\\b") to "sends data out",
        r("--no-verify\\b|--dangerously|--yolo\\b|--privileged\\b|--break-system-packages\\b") to "skips a check",
    )
    private val SENSITIVE = r(
        "\\.ssh\\b|authorized_keys|\\bid_(rsa|ed25519|ecdsa)|(^|[\\s/'\"=])\\.env\\b|\\.netrc|\\.npmrc|\\.pypirc|\\.aws\\b|\\.gnupg|\\.kube\\b|credentials?\\b|\\bsecrets?\\b|" +
            "(^|[\\s'\"=>])/(etc|boot|usr|bin|sbin|lib|sys|proc)/|crontab|\\.(bash|zsh)(rc|env|_profile)|(^|[\\s/])\\.profile\\b|\\.git/(hooks|config)|\\.gitconfig|" +
            "\\.claude/|\\.codex/|\\.gemini/|\\.github/workflows|\\.pem\\b|\\.(jks|keystore)\\b",
    )

    private val SPACE = Regex("\\s+")
    /** The commands worth stopping for with every space taken out: a narrow terminal cuts "git pu|sh" anywhere. */
    private val PACKED = r(
        "gitpush|gitreset--hard|gitclean-|gitrebase|gitmerge|sudo|rm-[a-z]*[rf]|\\|(ba|z)?sh\\b|(npm|pnpm|yarn|bun|cargo)(publish|install|add)|pip3?install|apt(-get)?install|" +
            "kubectl(delete|apply)|terraform(apply|destroy)|gh(pr|release|issue)(merge|create)|dropdatabase|droptable|--no-verify|\\.ssh/|authorized_keys",
    )

    /** How [prompt] is answered; [everything]: also what can't be taken back or isn't recognised. */
    fun decide(prompt: BlockedPrompt, everything: Boolean): Verdict {
        if (prompt.steps.isNotEmpty() || prompt.multiSelect || prompt.customIndex != null) return Verdict.Leave("asks you to choose")
        val yes = prompt.options.indices.filter { PLAIN_YES.matches(label(prompt, it)) && prompt.role(it) == OptionRole.Yes }
        if (yes.size != 1 || prompt.denyIndex == null) return Verdict.Leave("isn't a plain yes or no")
        // Where the cursor is counts the keys to the Yes.
        if (prompt.cursor !in prompt.options.indices) return Verdict.Leave("isn't a plain yes or no")
        val lines = listOf(prompt.question) + prompt.details
        // A command may have a line that reads like the question of an edit: its heading tells.
        val command = lines.any { HEADING.containsMatchIn(it) }
        val named = if (command) null else EDIT_NAMED.matchEntire(prompt.question)?.groupValues?.get(2)
        val diff = !command && EDIT.matches(prompt.question)
        if (named != null || diff) {
            // The whole path, when its line shows: "src/a.kt" over a question about "a.kt".
            val file = if (diff) prompt.details.firstNotNullOfOrNull { DIFF_HEADER.matchEntire(it)?.groupValues?.get(1) }
            else prompt.details.firstOrNull { it == named || it.endsWith("/$named") } ?: named?.takeUnless { '/' !in it && AMBIGUOUS.containsMatchIn(it) }
            // An edit isn't run, and a long one is never shown whole: where it goes is what counts.
            if (file == null) return Verdict.Leave("doesn't show which file")
            if (!everything && SENSITIVE.containsMatchIn(file)) return Verdict.Leave("changes keys or settings")
            return Verdict.Approve(yes.single(), "Edit $file".take(WHAT))
        }
        if (prompt.cut || lines.any { HIDDEN.containsMatchIn(it) }) return Verdict.Leave("doesn't show all of it")
        if (!everything) {
            warning(prompt, lines)?.let { return Verdict.Leave(it) }
            if (!command) return Verdict.Leave("isn't a command or an edit")
        }
        return Verdict.Approve(yes.single(), what(prompt))
    }

    /** What would make a person look twice. Read as shown, on one line, and with no spaces at all, in case the screen wrapped a word or an option. */
    private fun warning(prompt: BlockedPrompt, lines: List<String>): String? {
        for (text in listOf(lines.joinToString("\n"), lines.joinToString(" "))) {
            PromptTag.of(prompt.copy(question = text, details = emptyList()))?.takeIf { it.risk != PromptTag.Risk.Plain }?.let { return it.text }
            HOLD.firstOrNull { it.first.containsMatchIn(text) }?.let { return it.second }
            if (SENSITIVE.containsMatchIn(text)) return "touches keys or settings"
        }
        if (PACKED.containsMatchIn(lines.joinToString("").replace(SPACE, ""))) return "may change more than this folder"
        return null
    }

    private fun label(prompt: BlockedPrompt, i: Int) = KEY.replace(prompt.options[i].label, "").trim()

    private val NOT_IT = r("^(bash command|environment:.*|reason:.*|would you like to .*|requesting permission for:?|tip:.*|fetch)$")

    private fun what(prompt: BlockedPrompt): String {
        val body = prompt.details.filterNot { NOT_IT.matches(it) }
        return (body.firstOrNull { it.startsWith("$ ") }?.removePrefix("$ ") ?: body.joinToString(" ").ifBlank { prompt.question }).take(WHAT)
    }

    private const val WHAT = 300

    /** The question on [screen], with all of what it is about that shows. */
    fun read(screen: String, agy: Boolean): BlockedPrompt? =
        BlockedPrompt.parse(screen, reach = 200).let { if (agy) AgySettings.prompt(screen, it) else it }
}

/**
 * Answers one agent's plain questions as they come ([AutoApproval]). [allowed] is asked again right before
 * the keys go, so turning it off counts at once.
 */
class AutoApprover(
    private val paneId: String,
    /** agy's questions aren't reported as blocked: its screen is what tells. */
    private val agy: Boolean,
    private val everything: () -> Boolean,
    private val allowed: () -> Boolean,
) {
    sealed interface Step {
        data object Nothing : Step
        data class Approved(val what: String) : Step
        data class Left(val why: String) : Step
    }

    private var pressed: BlockedPrompt? = null
    /** What [pressed] allowed, until its question was seen gone. */
    private var due: String? = null
    private var presses = 0

    /** One look at the agent, and the Yes when it is due. */
    suspend fun step(port: AgentPort): Step {
        val first = look(port)
        // The Yes before took a while to show: it counts now.
        due?.takeIf { pressed?.let { p -> !alike(p, first) } != false }?.let { due = null; pressed = null; return Step.Approved(it) }
        if (first == null) return Step.Nothing
        when (val v = AutoApproval.decide(first, everything())) {
            is AutoApproval.Verdict.Leave -> return Step.Left(v.why)
            is AutoApproval.Verdict.Approve -> {}
        }
        if (alike(first, pressed) && presses >= TRIES) return Step.Left("stays after a Yes")
        // A screen still being drawn, or a person answering it themselves, shows as a difference.
        delay(SETTLE_MS)
        val now = AgentInput.alone(paneId) { press(port, first) } ?: return Step.Nothing
        repeat(GONE_LOOKS) {
            delay(GONE_MS)
            if (!alike(now, look(port))) return Step.Approved(due.orEmpty()).also { due = null; pressed = null }
        }
        return Step.Nothing
    }

    /** Presses the Yes of [first] if it is still what the screen asks; the question answered, or null when it isn't. */
    private suspend fun press(port: AgentPort, first: BlockedPrompt): BlockedPrompt? {
        val now = look(port) ?: return null
        if (!alike(first, now)) return null
        val yes = AutoApproval.decide(now, everything()) as? AutoApproval.Verdict.Approve ?: return null
        if (!allowed()) return null
        if (!alike(now, pressed)) presses = 0
        pressed = now
        due = yes.what
        presses++
        AgentInput.press(port, paneId, now, yes.option, named = !agy)
        return now
    }

    private suspend fun look(port: AgentPort): BlockedPrompt? {
        if (!agy && port.status(paneId) != AgentStatus.Blocked) return null
        return AutoApproval.read(port.read(paneId, lines = 200, visible = true), agy)
    }

    private fun alike(a: BlockedPrompt, b: BlockedPrompt?) =
        b != null && a.question == b.question && a.details == b.details && a.options.map { it.label } == b.options.map { it.label }

    private companion object {
        const val SETTLE_MS = 700L
        const val GONE_MS = 300L
        const val GONE_LOOKS = 8
        /** The same question still there after this many: something else is wrong. */
        const val TRIES = 2
    }
}
