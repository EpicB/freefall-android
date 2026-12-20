package freefall.core

import kotlin.math.floor

/**
 * Where a frame came from: `region` is `[x, y, w, h]` in screen pixels, `frame` the
 * frame's size. A frame pixel maps to the screen at its centre.
 */
data class Mapping(val region: List<Double>, val frameW: Int, val frameH: Int) {
    fun inside(px: Int, py: Int) = px in 0 until frameW && py in 0 until frameH
    fun toScreenX(px: Int) = region[0] + (px + 0.5) * region[2] / frameW
    fun toScreenY(py: Int) = region[1] + (py + 0.5) * region[3] / frameH
    fun toFrameX(sx: Double) = floor((sx - region[0]) * frameW / region[2]).toInt()
    fun toFrameY(sy: Double) = floor((sy - region[1]) * frameH / region[3]).toInt()
}

/**
 * One accessibility node of the bound target as the device reads it, rect `[x, y, w, h]`
 * in screen pixels. `handle` is the device's own object (an `AccessibilityNodeInfo`),
 * handed back in [Accessibility.act]; `:core` never looks inside it.
 */
data class AxNode(
    /** button, field, link, tab, menuitem, cell, row, checkbox, radio, combobox, slider, document, terminal, text, image, or anything else (not listed). */
    val role: String,
    val title: String? = null,
    val label: String? = null,
    val placeholder: String? = null,
    val id: String? = null,
    val value: String? = null,
    val enabled: Boolean = true,
    /** A password field: never listed, nor anything under it. */
    val secure: Boolean = false,
    /** False for a node of another app (or of this app's own overlay): dropped with its subtree. */
    val ofTarget: Boolean = true,
    val rect: List<Int>,
    /** A dialog: its title and text become the `dialog` of every element under it. */
    val dialog: Boolean = false,
    val children: List<AxNode> = emptyList(),
    val handle: Any? = null,
)

/** Longest `dialog` text, in characters, and nodes read under a dialog for it. */
const val DIALOG_LIMIT = 200
private const val DIALOG_NODES = 80
private val CONTROLS = setOf("button", "field", "link", "tab", "menuitem", "cell", "row", "checkbox", "radio", "combobox", "slider", "document", "terminal")
private val CONTENT = setOf("text", "image")

/** A dialog's title (else its label), then its text nodes: collapsed, repeats dropped, capped. */
fun dialogText(d: AxNode): String {
    val parts = mutableListOf<String>()
    (d.title?.takeIf { it.isNotBlank() } ?: d.label)?.let(parts::add)
    val stack = ArrayDeque(d.children.reversed())
    var seen = 0
    while (stack.isNotEmpty() && seen < DIALOG_NODES) {
        val n = stack.removeLast()
        seen++
        if (n.secure || !n.ofTarget) continue // and nothing under it
        if (n.role == "text") (n.title ?: n.value)?.let(parts::add)
        n.children.reversed().forEach(stack::addLast)
    }
    val out = LinkedHashSet<String>()
    parts.map { it.split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ") }.filter { it.isNotEmpty() }.forEach(out::add)
    return out.joinToString(" ").take(DIALOG_LIMIT)
}

/** One listed element with the node it came from (for the re-check and the action). */
data class Listed(val element: AxElement, val node: AxNode)

/**
 * The numbered element table (privacy.rs `element_table`): enabled controls, then disabled
 * ones, then text and images, each by (y, x); at most [MAX_ELEMENTS], `truncated` when more.
 * Other apps' nodes, password fields and their subtrees, and nodes whose centre is outside
 * the frame are dropped. Rects are converted to frame pixels through `m`.
 */
fun elementTable(roots: List<AxNode>, m: Mapping): Pair<List<Listed>, Boolean> {
    data class Found(val group: Int, val rect: List<Int>, val node: AxNode, val dialog: String?)
    val found = mutableListOf<Found>()
    fun walk(n: AxNode, dialog: String?) {
        if (n.secure || !n.ofTarget) return
        val x = m.toFrameX(n.rect[0].toDouble())
        val y = m.toFrameY(n.rect[1].toDouble())
        val r = listOf(x, y, m.toFrameX((n.rect[0] + n.rect[2]).toDouble()) - x, m.toFrameY((n.rect[1] + n.rect[3]).toDouble()) - y)
        val group = when (n.role) {
            in CONTROLS -> if (n.enabled) 0 else 1
            in CONTENT -> 2
            else -> null
        }
        if (group != null && m.inside(r[0] + r[2] / 2, r[1] + r[3] / 2)) found += Found(group, r, n, dialog)
        val inner = (if (n.dialog) dialogText(n).ifEmpty { null } else null) ?: dialog
        n.children.forEach { walk(it, inner) }
    }
    roots.forEach { walk(it, null) }
    found.sortWith(compareBy({ it.group }, { it.rect[1] }, { it.rect[0] }))
    val table = found.take(MAX_ELEMENTS).mapIndexed { i, f ->
        val n = f.node
        Listed(
            AxElement(
                n = i + 1, role = n.role, title = n.title, label = n.label, placeholder = n.placeholder, id = n.id,
                value = n.value, enabled = if (n.enabled) null else false, dialog = f.dialog,
                x = f.rect[0], y = f.rect[1], w = f.rect[2], h = f.rect[3],
            ),
            n,
        )
    }
    return table to (found.size > MAX_ELEMENTS)
}

/** The same element: role, names and id equal, frame within one pixel (session.rs `run_element`). */
fun sameElement(a: AxElement, b: AxElement) =
    a.role == b.role && a.title == b.title && a.label == b.label && a.placeholder == b.placeholder && a.id == b.id &&
        kotlin.math.abs(a.x - b.x) <= 1 && kotlin.math.abs(a.y - b.y) <= 1 &&
        kotlin.math.abs(a.w - b.w) <= 1 && kotlin.math.abs(a.h - b.h) <= 1
