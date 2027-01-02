package ai.blizi.feature.tools.control

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction

/** A captured screen: numbered elements, geometry, and a probe for change detection. */
data class ScreenSnapshot(
    val packageName: String?,
    val elements: List<ScreenElement>,
    val hidden: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val cutouts: List<ScreenBox>,
    val probe: ScreenProbe,
    internal val nodes: Map<Int, UiNode>,
    val appLabel: String? = null,
    val webEmpty: Boolean = false,
    val keyboardTop: Int? = null,
) {
    val address: String? by lazy { PageChanges.address(elements) }

    val pageTitle: String? by lazy { PageChanges.title(elements) }

    /** True when very few elements were exposed (games, maps, custom views). */
    val isSparse: Boolean get() = elements.size < SPARSE_ELEMENTS

    /** True when the screen may need a retry read. */
    val needsRetry: Boolean get() = isSparse || webEmpty

    val appName: String get() = ScreenText.appName(packageName, appLabel)

    fun describe(detailed: Boolean = false, find: ElementSelector? = null): String =
        ScreenText.describe(packageName, screenWidth, screenHeight, cutouts, elements, hidden, detailed, find, appLabel, keyboardTop)
}

private const val SPARSE_ELEMENTS = 3

/** One element in a screen snapshot. */
data class ScreenElement(
    val number: Int,
    val role: String,
    val label: String,
    val bounds: ScreenBox,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean?,
    val focused: Boolean,
    val viewId: String?,
    val className: String?,
    val partial: Boolean,
    val scrollMoves: String = "",
)

/** How to find an element by text, id, or role. */
data class ElementSelector(
    val text: String?,
    val id: String?,
    val role: String?,
    val exact: Boolean = false,
    val index: Int? = null,
) {
    fun describe(): String = buildString {
        append("target ")
        if (text != null) append("text \"$text\"")
        if (id != null) { if (text != null) append(" / "); append("id \"$id\"") }
        if (role != null) { if (text != null || id != null) append(" / "); append("role $role") }
        if (!exact && text != null) append(" (substring)")
        if (index != null) append(" #$index")
    }
}

/** Result of picking an element from a list. */
sealed interface Pick {
    data class Found(val element: ScreenElement) : Pick
    data class Ambiguous(val candidates: List<ScreenElement>) : Pick
    data object Missing : Pick
}

/** Picks elements from a snapshot. */
object ElementPicker {
    fun pick(selector: ElementSelector, elements: List<ScreenElement>): Pick {
        val matches = elements.filter { it.matches(selector) }
        return when {
            matches.isEmpty() -> Pick.Missing
            matches.size == 1 -> Pick.Found(matches[0])
            else -> {
                val candidates = matches.take(8)
                if (selector.index != null) {
                    val exactIndex = matches.firstOrNull { it.number == selector.index }
                    if (exactIndex != null) Pick.Found(exactIndex) else Pick.Ambiguous(candidates)
                } else {
                    Pick.Ambiguous(candidates)
                }
            }
        }
    }

    fun relocate(element: ScreenElement, freshElements: List<ScreenElement>): ScreenElement? {
        return freshElements.firstOrNull { e ->
            e.label == element.label && e.role == element.role && e.bounds == element.bounds
        }
    }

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

/** Builds the accessibility tree into a ScreenSnapshot. */
object ScreenTree {
    private const val MAX_ELEMENTS = 160
    private const val MAX_LABEL_CHARS = 120
    private const val MAX_DEPTH = 40
    private const val MAX_NODES = 800
    private const val WEB_CLASS = "WebView"
    private const val GECKO_CLASS = "GeckoView"
    private const val PROGRESS_CLASS = "ProgressBar"
    private val WHITESPACE = Regex("""\s+""")
    private const val FINGERPRINT_SEED = 1125899906842597L
    private const val FINGERPRINT_PRIME = 31L

    fun capture(
        root: UiNode?,
        screenWidth: Int,
        screenHeight: Int,
        cutouts: List<ScreenBox> = emptyList(),
        appLabel: String? = null,
        keyboardTop: Int? = null,
    ): ScreenSnapshot {
        val elements = mutableListOf<ScreenElement>()
        val nodes = mutableMapOf<Int, UiNode>()
        val labels = mutableListOf<String>()
        var hidden = 0
        var webEmpty = false
        var fingerprint = FINGERPRINT_SEED

        walk(root, Rect(0, 0, screenWidth, screenHeight)) { node, full, clipped ->
            if (isProgress(node)) { /* loading indicator, skip counting */ }
            if (isWebHost(node) && node.childCount == 0) webEmpty = true
            val label = labelOf(node)
            if (label.isNotEmpty()) labels += label
            fingerprint = mix(fingerprint, label.hashCode(), clipped.left, clipped.top, clipped.right, clipped.bottom, flagsOf(node))
            val interactive = node.isClickable || node.isLongClickable || node.isEditable || node.isScrollable || node.isCheckable
            if (label.isEmpty() && !interactive) return@walk
            if (elements.size >= MAX_ELEMENTS) {
                hidden++
                return@walk
            }
            val number = elements.size + 1
            elements += ScreenElement(
                number = number,
                role = roleOf(node),
                label = label,
                bounds = ScreenBox(clipped.left, clipped.top, clipped.right, clipped.bottom),
                clickable = node.isClickable || node.isLongClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                checked = if (node.isCheckable) node.isChecked else null,
                focused = node.isFocused,
                viewId = node.viewId?.substringAfter(":id/"),
                className = node.className,
                partial = clipped != full,
                scrollMoves = if (node.isScrollable) scrollMovesOf(node) else "",
            )
            nodes[number] = node
        }

        val packageName = root?.packageName
        return ScreenSnapshot(
            packageName, elements, hidden, screenWidth, screenHeight, cutouts,
            ScreenProbe(packageName, fingerprint, labels, loading = false),
            nodes, appLabel, webEmpty, keyboardTop,
        )
    }

    fun probe(root: UiNode?, screenWidth: Int, screenHeight: Int): ScreenProbe {
        val labels = mutableListOf<String>()
        var fingerprint = FINGERPRINT_SEED
        walk(root, Rect(0, 0, screenWidth, screenHeight)) { node, _, clipped ->
            val label = labelOf(node)
            if (label.isNotEmpty()) labels += label
            fingerprint = mix(fingerprint, label.hashCode(), clipped.left, clipped.top, clipped.right, clipped.bottom, flagsOf(node))
        }
        return ScreenProbe(root?.packageName, fingerprint, labels, loading = false)
    }

    private fun walk(
        node: UiNode?,
        rect: Rect,
        depth: Int = 0,
        visited: IntArray = intArrayOf(0),
        callback: (UiNode, Rect, Rect) -> Unit,
    ) {
        if (node == null || depth > MAX_DEPTH || visited[0] >= MAX_NODES) return
        visited[0]++
        val nodeRect = node.bounds.toRect()
        val clipped = Rect(rect).apply { intersect(nodeRect) }
        val visible = node.isVisible && !clipped.isEmpty()
        if (visible) {
            callback(node, nodeRect, clipped)
        }
        // Always descend into children up to childCount even if a container has no text or empty own rect.
        val count = node.childCount.coerceIn(0, 200)
        for (i in 0 until count) {
            if (visited[0] >= MAX_NODES) break
            val childNode = node.child(i) ?: continue
            walk(childNode, if (!clipped.isEmpty()) clipped else rect, depth + 1, visited, callback)
        }
    }

    private fun isProgress(node: UiNode): Boolean = node.className == PROGRESS_CLASS

    private fun isWebHost(node: UiNode): Boolean =
        node.className == WEB_CLASS || node.className == GECKO_CLASS

    private fun labelOf(node: UiNode): String {
        val label = node.label.take(MAX_LABEL_CHARS)
        return WHITESPACE.replace(label, " ").trim()
    }

    private fun roleOf(node: UiNode): String {
        return when {
            node.isEditable -> "Input"
            node.isCheckable -> "Switch"
            node.isClickable || node.isLongClickable -> "Button"
            node.isScrollable -> "List"
            node.className?.contains("Image") == true -> "Image"
            else -> "Text"
        }
    }

    private fun flagsOf(node: UiNode): Int {
        var flags = 0
        if (node.isClickable) flags = flags or 1
        if (node.isEditable) flags = flags or 2
        if (node.isScrollable) flags = flags or 4
        if (node.isCheckable) flags = flags or 8
        return flags
    }

    private fun scrollMovesOf(node: UiNode): String = ""

    private fun mix(seed: Long, vararg values: Any): Long {
        var result = seed
        for (v in values) {
            result = result * FINGERPRINT_PRIME + v.hashCode().toLong()
        }
        return result
    }

    fun findAnywhere(root: UiNode?, text: String): List<UiNode> {
        val found = mutableListOf<UiNode>()
        collectMatches(root, text, found)
        return found
    }

    private fun collectMatches(
        node: UiNode?,
        text: String,
        found: MutableList<UiNode>,
        depth: Int = 0,
        visited: IntArray = intArrayOf(0),
    ) {
        if (node == null || depth > MAX_DEPTH || visited[0] >= MAX_NODES) return
        visited[0]++
        if (node.label.contains(text, ignoreCase = true)) found += node
        val count = node.childCount.coerceIn(0, 200)
        for (i in 0 until count) {
            if (visited[0] >= MAX_NODES) break
            collectMatches(node.child(i), text, found, depth + 1, visited)
        }
    }

    fun insideWeb(node: UiNode): Boolean {
        var current: UiNode? = node
        while (current != null) {
            if (current.className == WEB_CLASS || current.className == GECKO_CLASS) return true
            current = current.parent
        }
        return false
    }
}

/** Converts a Rect to a ScreenBox. */
private fun Rect.toScreenBox() = ScreenBox(left, top, right, bottom)

/** Converts a Rect to a ScreenBox (internal). */
internal fun ScreenBox.of(rect: Rect): ScreenBox = ScreenBox(rect.left, rect.top, rect.right, rect.bottom)
