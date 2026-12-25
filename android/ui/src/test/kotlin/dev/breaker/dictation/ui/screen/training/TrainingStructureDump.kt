package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.BackArrow
import dev.breaker.dictation.ui.screen.BottomStripes
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.CollapsibleText
import dev.breaker.dictation.ui.screen.Dot
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.LinkedText
import dev.breaker.dictation.ui.screen.MenuIcon
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Rule
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.SegmentedRow
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.Switch
import dev.breaker.dictation.ui.screen.SwitchRow
import dev.breaker.dictation.ui.screen.TagPill
import dev.breaker.dictation.ui.screen.TouchGap
import dev.breaker.dictation.ui.screen.TrimStripe
import dev.breaker.dictation.ui.screen.ValueField
import dev.breaker.dictation.ui.screen.flatten

/*
 * The looks one tree uses, one set per kind of look, and the text dump and JSON of a tree.
 *
 * A dump prints one line per node, depth first, with the fields the node carries. The SUMMARY
 * line holds the sorted sets of the tree; the VS settings line holds the looks the tree uses that
 * the baseline does not. The fields of a node are read once, here, for the text and the JSON alike.
 *
 * The VS settings line is checked against the looks of all four existing screens: Settings, Home,
 * History and About. The slots and spaces of the training screens are checked against Settings and
 * Home only, in the vocabulary pin test.
 */

/** The looks a tree uses, one sorted set per kind of look. */
internal data class ScreenVocabulary(
    val kinds: Set<String>,
    val slots: Set<String>,
    val spaces: Set<String>,
    val spacerSizes: Set<String>,
    val roles: Set<String>,
    val kits: Set<String>,
    val emphases: Set<String>,
    val aligns: Set<String>,
    val flags: Set<String>,
) {
    /** The looks of this vocabulary that [baseline] does not hold, one set per kind; a set with nothing new is empty. */
    fun newTokens(baseline: ScreenVocabulary): Map<String, Set<String>> = linkedMapOf(
        "kinds" to kinds - baseline.kinds,
        "slots" to slots - baseline.slots,
        "spaces" to spaces - baseline.spaces,
        "spacerSizes" to spacerSizes - baseline.spacerSizes,
        "roles" to roles - baseline.roles,
        "kits" to kits - baseline.kits,
        "emphases" to emphases - baseline.emphases,
        "aligns" to aligns - baseline.aligns,
        "flags" to flags - baseline.flags,
    )

    /** Every set of this vocabulary and of [other], set by set. */
    fun union(other: ScreenVocabulary): ScreenVocabulary = ScreenVocabulary(
        kinds = kinds + other.kinds,
        slots = slots + other.slots,
        spaces = spaces + other.spaces,
        spacerSizes = spacerSizes + other.spacerSizes,
        roles = roles + other.roles,
        kits = kits + other.kits,
        emphases = emphases + other.emphases,
        aligns = aligns + other.aligns,
        flags = flags + other.flags,
    )
}

/** The looks of [screen], read from every node of its tree. */
internal fun vocabularyOf(screen: Screen): ScreenVocabulary {
    val kinds = mutableSetOf<String>()
    val slots = mutableSetOf<String>()
    val spaces = mutableSetOf<String>()
    val spacerSizes = mutableSetOf<String>()
    val roles = mutableSetOf<String>()
    val kits = mutableSetOf<String>()
    val emphases = mutableSetOf<String>()
    val aligns = mutableSetOf<String>()
    val flags = mutableSetOf<String>()
    for (node in screen.nodes.flatMap { it.flatten() }) {
        kinds += kindOf(node)
        when (node) {
            is Box -> {
                slots += node.background.name
                node.outline?.let { slots += it.name }
                node.edge?.let { slots += it.name }
                spaces += node.pad.name
                spaces += node.gap.name
                if (node.horizontal) flags += "horizontal"
                if (node.spread) flags += "spread"
            }
            is Label -> {
                slots += node.color.name
                roles += node.role.name
                aligns += node.align.name
                if (node.caps) flags += "caps"
                if (node.italic) flags += "italic"
            }
            is Action -> {
                node.kit?.let { kits += it.name }
                emphases += node.emphasis.name
                if (node.compact) flags += "compact"
            }
            is TagPill -> slots += node.color.name
            is CollapsibleText -> slots += node.color.name
            is Rule -> slots += node.color.name
            is Dot -> slots += node.color.name
            is LinkedText -> slots += node.color.name
            is Spacer -> {
                spaces += node.size.name
                spacerSizes += node.size.name
            }
            is BottomStripes, is TrimStripe, is SegmentedRow, is SwitchRow, is MenuIcon,
            is Switch, is ValueField, is BackArrow, is TouchGap -> Unit
        }
    }
    return ScreenVocabulary(kinds, slots, spaces, spacerSizes, roles, kits, emphases, aligns, flags)
}

/** The kind of [node] as the dump names it: a rule names its colour, and the stripes name their look. */
internal fun kindOf(node: Node): String = when (node) {
    is Box -> "Box"
    is Label -> "Label"
    is Action -> "Action"
    is TrimStripe -> "TrimStripe"
    is TagPill -> "TagPill"
    is CollapsibleText -> "CollapsibleText"
    is SegmentedRow -> "SegmentedRow"
    is SwitchRow -> "SwitchRow"
    is MenuIcon -> "MenuIcon"
    is Switch -> "Switch"
    is ValueField -> "ValueField"
    is Rule -> "Rule(${node.color.name})"
    is BottomStripes -> if (node.plain) "BottomStripes(plain)" else "BottomStripes(bars)"
    is BackArrow -> "BackArrow"
    is Spacer -> "Spacer"
    is Dot -> "Dot"
    is LinkedText -> "LinkedText"
    is TouchGap -> "TouchGap"
}

private const val NONE_TEXT = "none"

private fun quoted(text: String): String = "\"$text\""

private fun quotedOrNone(text: String?): String = text?.let { quoted(it) } ?: NONE_TEXT

/** The printed fields of [node], in print order. A value the node does not hold prints as none. */
private fun fieldsOf(node: Node): List<Pair<String, String>> = when (node) {
    is Box -> listOf(
        "background" to node.background.name,
        "outline" to (node.outline?.name ?: NONE_TEXT),
        "edge" to (node.edge?.name ?: NONE_TEXT),
        "pad" to node.pad.name,
        "gap" to node.gap.name,
        "horizontal" to node.horizontal.toString(),
        "spread" to node.spread.toString(),
        "intent" to (node.onClick?.toString() ?: NONE_TEXT),
    )
    is Label -> listOf(
        "text" to quoted(node.text),
        "role" to node.role.name,
        "color" to node.color.name,
        "align" to node.align.name,
        "caps" to node.caps.toString(),
        "italic" to node.italic.toString(),
    )
    is Action -> listOf(
        "text" to quoted(node.text),
        "kit" to (node.kit?.name ?: NONE_TEXT),
        "emphasis" to node.emphasis.name,
        "enabled" to node.enabled.toString(),
        "compact" to node.compact.toString(),
        "intent" to node.intent.toString(),
        "description" to quotedOrNone(node.description),
    )
    is TrimStripe -> emptyList()
    is TagPill -> listOf("text" to quoted(node.text), "color" to node.color.name)
    is CollapsibleText -> listOf(
        "text" to quoted(node.text),
        "color" to node.color.name,
        "opened" to node.opened.toString(),
    )
    is SegmentedRow -> listOf(
        "cells" to node.cells.joinToString(" | ") { "${quoted(it.text)} ${it.selected} ${it.intent}" },
    )
    is SwitchRow -> listOf(
        "label" to quoted(node.label),
        "help" to quoted(node.help),
        "on" to node.on.toString(),
        "intent" to node.intent.toString(),
    )
    is MenuIcon -> listOf("intent" to node.intent.toString(), "description" to quotedOrNone(node.description))
    is Switch -> listOf(
        "on" to node.on.toString(),
        "intent" to node.intent.toString(),
        "description" to quotedOrNone(node.description),
    )
    is ValueField -> listOf(
        "text" to quoted(node.text),
        "muted" to node.muted.toString(),
        "entryKey" to (node.entryKey ?: NONE_TEXT),
    )
    is Rule -> listOf("color" to node.color.name)
    is BottomStripes -> listOf("plain" to node.plain.toString())
    is BackArrow -> listOf("intent" to node.intent.toString(), "description" to quotedOrNone(node.description))
    is Spacer -> listOf("size" to node.size.name)
    is Dot -> listOf("color" to node.color.name)
    is LinkedText -> listOf(
        "text" to quoted(node.text),
        "color" to node.color.name,
        "linkStart" to node.linkStart.toString(),
        "linkLength" to node.linkLength.toString(),
        "intent" to node.intent.toString(),
    )
    is TouchGap -> emptyList()
}

/** The header line, then one line per node, depth first, two spaces of indent for each level below the top. */
internal fun nodeLines(screen: Screen): List<String> {
    val lines = mutableListOf("SCREEN ${screen.id}  title=${quoted(screen.title)}")
    fun walk(node: Node, depth: Int) {
        val fields = fieldsOf(node).joinToString("") { "  ${it.first}=${it.second}" }
        lines += "${"  ".repeat(depth + 1)}${kindOf(node)}  ${node.id}$fields"
        if (node is Box) node.children.forEach { walk(it, depth + 1) }
    }
    screen.nodes.forEach { walk(it, 0) }
    return lines
}

/** A set in braces, sorted, with its members separated by commas. */
internal fun braces(values: Set<String>): String = values.sorted().joinToString(", ", "{", "}")

/** The SUMMARY line: every set of [vocabulary], each sorted. */
internal fun summaryLine(vocabulary: ScreenVocabulary): String =
    "SUMMARY  slots=${braces(vocabulary.slots)}  roles=${braces(vocabulary.roles)}  " +
        "spaces=${braces(vocabulary.spaces)}  kits=${braces(vocabulary.kits)}  " +
        "emphases=${braces(vocabulary.emphases)}  aligns=${braces(vocabulary.aligns)}  " +
        "flags=${braces(vocabulary.flags)}  kinds=${braces(vocabulary.kinds)}"

/**
 * The whole dump of [screen]: the node lines, the SUMMARY line, and the VS settings line, which lists
 * the looks of [screen] that [baseline] does not hold, set by set.
 */
internal fun dumpText(screen: Screen, baseline: ScreenVocabulary): String {
    val vocabulary = vocabularyOf(screen)
    val added = vocabulary.newTokens(baseline).entries.joinToString("  ", "VS settings  ") {
        "new${it.key.replaceFirstChar { c -> c.uppercase() }}=${braces(it.value)}"
    }
    return (nodeLines(screen) + summaryLine(vocabulary) + added).joinToString("\n", postfix = "\n")
}

/** The nodes of [screen] as a JSON array, depth first; each object carries its depth, kind, id and printed fields. */
internal fun jsonOf(screen: Screen): String {
    val items = mutableListOf<String>()
    fun walk(node: Node, depth: Int) {
        val fields = fieldsOf(node).joinToString(",") { "${jsonString(it.first)}:${jsonString(it.second)}" }
        items += "{\"depth\":$depth,\"kind\":${jsonString(kindOf(node))},\"id\":${jsonString(node.id)},\"fields\":{$fields}}"
        if (node is Box) node.children.forEach { walk(it, depth + 1) }
    }
    screen.nodes.forEach { walk(it, 0) }
    return "[" + items.joinToString(",") + "]"
}

/** [text] as a JSON string literal, with quotes, backslashes and line breaks escaped. */
private fun jsonString(text: String): String = buildString {
    append('"')
    for (c in text) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            else -> append(c)
        }
    }
    append('"')
}
