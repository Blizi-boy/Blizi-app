package ai.blizi.feature.tools.control

/** Detects changes between two screen snapshots. */
object PageChanges {
    fun note(before: ScreenSnapshot?, after: ScreenSnapshot?): String? {
        if (before == null || after == null) return null
        val beforeElements = before.elements
        val afterElements = after.elements
        if (beforeElements.size == afterElements.size && beforeElements == afterElements) return null
        val changed = afterElements.size - beforeElements.size
        return when {
            changed > 0 -> "+$changed element(s) appeared"
            changed < 0 -> "$changed element(s) disappeared"
            else -> "Screen elements changed"
        }
    }

    fun address(elements: List<ScreenElement>): String? {
        val addressLike = elements.filter { it.label.contains("@", ignoreCase = true) || it.label.contains("http", ignoreCase = true) }
            .take(3)
            .map { it.label }
        return if (addressLike.isNotEmpty()) addressLike.joinToString(", ") else null
    }

    fun title(elements: List<ScreenElement>): String? {
        val first = elements.firstOrNull { it.clickable && it.label.isNotEmpty() }
        return first?.label
    }
}

/** Renders screen descriptions as human-readable text. */
object ScreenText {
    /** Enough to include a full feed screen's top bar and bottom navigation in one read. */
    private const val MAX_LISTED_ELEMENTS = 120

    fun describe(
        packageName: String?,
        screenWidth: Int,
        screenHeight: Int,
        cutouts: List<ScreenBox>,
        elements: List<ScreenElement>,
        hidden: Int,
        detailed: Boolean,
        find: ElementSelector?,
        appLabel: String?,
        keyboardTop: Int?,
    ): String {
        val lines = mutableListOf<String>()
        appLabel?.let { lines.add("App: $it") }
        lines.add("Screen: ${screenWidth}x$screenHeight")
        keyboardTop?.let { lines.add("Keyboard covers bottom from y=$it") }
        if (elements.isEmpty()) {
            lines.add("No readable elements on screen.")
        } else {
            lines.add("Elements:")
            val toShow = if (find != null) elements.filter { it.matches(find) } else elements
            toShow.take(MAX_LISTED_ELEMENTS).forEach { el ->
                val flags = buildString {
                    if (el.clickable) append(" tapable")
                    if (el.editable) append(" editable")
                    if (el.scrollable) append(" scrollable")
                    if (el.checked != null) append(" checked=${el.checked}")
                    if (el.focused) append(" focused")
                }
                lines.add("  [${el.number}] ${el.role}: \"${el.label}\" at ${el.bounds.centerX},${el.bounds.centerY}$flags")
            }
            if (toShow.size < elements.size) lines.add("  ... and ${elements.size - toShow.size} more")
            if (hidden > 0) lines.add("  ($hidden elements hidden)")
        }
        return lines.joinToString("\n")
    }

    fun appName(packageName: String?, appLabel: String?): String = appLabel ?: packageName ?: "unknown"

    fun line(element: ScreenElement, detailed: Boolean): String =
        "[${element.number}] ${element.role}: \"${element.label}\""

    private fun ScreenElement.matches(selector: ElementSelector): Boolean {
        if (selector.text != null) {
            val text = label
            val matchText = if (selector.exact) text == selector.text else text.contains(selector.text, ignoreCase = true)
            if (!matchText) return false
        }
        if (selector.id != null && viewId != selector.id) return false
        if (selector.role != null && role != selector.role) return false
        if (selector.index != null && number != selector.index) return false
        return true
    }
}
