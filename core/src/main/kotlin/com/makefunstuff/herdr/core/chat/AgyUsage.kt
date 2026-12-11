package com.makefunstuff.herdr.core.chat

/** Percentages are remaining quota, not consumed tokens or context fill. */
object AgyUsage {
    data class Limit(val group: String, val name: String, val remaining: Double, val reset: String?)
    fun parse(text: String): List<Limit> {
        val result = linkedMapOf<Pair<String, String>, Limit>()
        var group = "agy"
        var name: String? = null
        var current: Pair<String, String>? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.endsWith("MODELS") && line == line.uppercase() -> { group = line; name = null; current = null }
                line.endsWith("Limit Remaining", true) -> { name = line.replace(Regex("\\s+remaining$", RegexOption.IGNORE_CASE), ""); current = null }
                name != null && Regex("([0-9]+(?:\\.[0-9]+)?)%").containsMatchIn(line) -> {
                    val percent = Regex("([0-9]+(?:\\.[0-9]+)?)%").find(line)!!.groupValues[1].toDouble()
                    if (percent in 0.0..100.0) {
                        val key = group to name
                        result[key] = Limit(group, name, percent, null)
                        current = key
                    }
                }
                line.startsWith("Refreshes", true) || line == "Quota available" -> current?.let { key ->
                    result[key]?.let { result[key] = it.copy(reset = line) }
                }
            }
        }
        return result.values.toList()
    }
}
