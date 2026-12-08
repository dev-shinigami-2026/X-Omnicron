package xo.core

/**
 * Interface size presets (Settings, Appearance, Interface scaling), shared by both apps.
 * [scale] multiplies every dp and sp of X Omnicron's own interface; the operating system's
 * display scaling is never touched.
 */
enum class UiScale(val id: String, val label: String, val scale: Float) {
    COMPACT("compact", "Compact", 0.85f),
    SMALL("small", "Small", 0.93f),
    MEDIUM("medium", "Medium", 1.0f),
    LARGE("large", "Large", 1.12f),
    EXTRA_LARGE("xl", "Extra large", 1.25f),
    CUSTOM("custom", "Custom", 1.0f);

    companion object {
        const val MIN = 0.75f
        const val MAX = 1.6f
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: MEDIUM
    }
}

/** Light, dark, or follow the operating system (Settings, Appearance). */
enum class ThemeChoice(val id: String, val label: String) {
    SYSTEM("system", "System"), LIGHT("light", "Light"), DARK("dark", "Dark");

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

/**
 * Accent colours. Each is dark enough for white text on it in both themes (at least 4.5:1),
 * and none is green, amber or red, so an accent can never be mistaken for a status.
 */
enum class AccentChoice(val id: String, val label: String, val fill: Long, val onDark: Long, val onLight: Long) {
    ION("ion", "Ion", 0xFF4F5BEA, 0xFF9BA3FF, 0xFF3B46D1),
    TIDE("tide", "Tide", 0xFF0B6E99, 0xFF5CC4F0, 0xFF0A6189),
    ORCHID("orchid", "Orchid", 0xFF8B3FD9, 0xFFCDA8FF, 0xFF7A33C4),
    EMBER("ember", "Ember", 0xFFB93A0B, 0xFFFF9F6B, 0xFFA8350A);

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: ION
    }
}
