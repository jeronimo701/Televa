package ru.jeronimo701.evatv

internal object GuideCachePolicy {
    private val offset = Regex("""(?:^|[\s(\[])(([+\-\u2212])\s*\d{1,2})(?=$|[\s)\]])""")
    private fun offsets(labels: List<String>) = labels.flatMap { name ->
        // Match explicitly marked offsets only; quality suffixes are not offsets.
        offset.findAll(name).mapNotNull { match ->
            match.groupValues[1].replace('−', '-').filterNot(Char::isWhitespace).toIntOrNull()
        }.toList()
    }.filter { it != 0 }.toSet()

    fun sameOffset(channel: TvChannel, guideNames: List<String>): Boolean {
        val wanted = offsets(listOfNotNull(channel.name, channel.tvgName))
        val found = offsets(guideNames)
        return wanted.size <= 1 && wanted == found
    }

    /** Keep active sources, then the most recently downloaded backups. */
    fun evictFeeds(selected: List<String>, newest: List<String>, limit: Int): List<String> {
        val capacity = (limit - selected.distinct().size).coerceAtLeast(0)
        return newest.distinct().filterNot(selected.toSet()::contains).drop(capacity)
    }
}
