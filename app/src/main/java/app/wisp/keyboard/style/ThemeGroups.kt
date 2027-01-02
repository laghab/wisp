package app.wisp.keyboard.style

/** One selectable look inside a [ThemeGroup]. */
data class ThemeVariant(val id: String, val label: String)

/** A pair or set of related themes shown as one card in the theme picker. */
data class ThemeGroup(val key: String, val name: String, val variants: List<ThemeVariant>)

/** One card in the theme picker grid: either a standalone theme or a grouped family. */
data class ThemePickerEntry(
    val key: String,
    val name: String,
    val primary: Theme,
    val members: List<Theme>,
    val group: ThemeGroup?,
) {
    val isGrouped: Boolean get() = group != null && members.size > 1
}

/**
 * Groups variant theme pairs under a single picker card so the grid stays uncluttered.
 * The underlying theme IDs remain independent in assets, favorites, and settings.
 */
object ThemeGroups {
    val all: List<ThemeGroup> = listOf(
        ThemeGroup(
            key = "frieren",
            name = "Frieren",
            variants = listOf(
                ThemeVariant("frieren-a", "Flowers"),
                ThemeVariant("frieren-b", "Zoltraak"),
            ),
        ),
        ThemeGroup(
            key = "eminence",
            name = "Eminence in Shadow",
            variants = listOf(
                ThemeVariant("atomic-a", "I Am Atomic"),
                ThemeVariant("shadow-garden", "Shadow Garden"),
            ),
        ),
        ThemeGroup(
            key = "star-trek",
            name = "Star Trek",
            variants = listOf(
                ThemeVariant("lcars", "LCARS"),
                ThemeVariant("starfleet", "Starfleet Bridge"),
            ),
        ),
        ThemeGroup(
            key = "code-geass",
            name = "Code Geass",
            variants = listOf(
                ThemeVariant("code-geass", "Zero"),
                ThemeVariant("lelouch", "Britannia"),
            ),
        ),
    )

    private val byThemeId: Map<String, ThemeGroup> = buildMap {
        for (group in all) {
            for (v in group.variants) put(v.id, group)
        }
    }

    private val labelByThemeId: Map<String, String> = buildMap {
        for (group in all) {
            for (v in group.variants) put(v.id, v.label)
        }
    }

    fun groupFor(themeId: String): ThemeGroup? = byThemeId[themeId]

    fun variantLabel(themeId: String): String? = labelByThemeId[themeId]

    /**
     * Collapses [themes] into picker entries while preserving their order.
     * For grouped families, [ThemePickerEntry.primary] prefers [activeThemeId] when present.
     */
    fun entries(themes: List<Theme>, activeThemeId: String): List<ThemePickerEntry> {
        val byId = themes.associateBy { it.id }
        val seenGroups = HashSet<String>()
        val result = ArrayList<ThemePickerEntry>(themes.size)
        for (t in themes) {
            val group = byThemeId[t.id]
            if (group == null) {
                result += ThemePickerEntry(
                    key = t.id,
                    name = t.name,
                    primary = t,
                    members = listOf(t),
                    group = null,
                )
            } else if (seenGroups.add(group.key)) {
                val members = group.variants.mapNotNull { byId[it.id] }
                if (members.isNotEmpty()) {
                    val primary = members.firstOrNull { it.id == activeThemeId } ?: members.first()
                    result += ThemePickerEntry(
                        key = group.key,
                        name = group.name,
                        primary = primary,
                        members = members,
                        group = group,
                    )
                }
            }
        }
        return result
    }
}
