package ai.fillmate.autofill.a11y

import ai.fillmate.autofill.di.AutofillGraph
import ai.fillmate.core.model.FieldQuery
import ai.fillmate.core.model.MatchResult
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.lang.reflect.Method

/**
 * Notification-tap autofill for web forms in Chrome via AccessibilityService.
 * This is a best-effort spike path: scan editable nodes, derive labels, resolve via the same
 * Resolver + snapshot used by AutofillService, then write values with ACTION_SET_TEXT.
 */
class A11yAutofillEngine(private val graph: AutofillGraph) {
    fun run(service: FillmateAccessibilityService): A11yAutofillSummary {
        val snapshot = graph.snapshotStore.current()
            ?: return A11yAutofillSummary(message = "No local answer snapshot yet", fieldsSeen = 0, filled = 0)

        val fields = A11yFieldScanner.scan(service.windows, service.rootInActiveWindow)
        if (fields.isEmpty()) {
            return A11yAutofillSummary(message = "No editable Chrome fields found", fieldsSeen = 0, filled = 0)
        }

        val traces = graph.resolver.resolve(
            fields.map { FieldQuery(key = it.key, label = it.label) },
            snapshot,
        )

        var filled = 0
        var matched = 0
        fields.forEach { field ->
            val trace = traces[field.key] ?: return@forEach
            val answer = when (val result = trace.result) {
                is MatchResult.Alias -> {
                    matched++
                    result.answer
                }
                is MatchResult.Semantic -> {
                    matched++
                    result.answer
                }
                MatchResult.NoMatch -> null
            } ?: return@forEach

            if (field.trySetText(answer)) filled++
        }

        fields.forEach { it.recycle() }
        val msg = "A11y autofill tried $matched matches across ${fields.size} fields; filled $filled"
        return A11yAutofillSummary(message = msg, fieldsSeen = fields.size, filled = filled)
    }
}

data class A11yAutofillSummary(
    val message: String,
    val fieldsSeen: Int,
    val filled: Int,
)

private data class A11yEditableField(
    val key: String,
    val label: String,
    val node: AccessibilityNodeInfo,
) {
    fun trySetText(value: String): Boolean {
        if (value.isBlank()) return false
        val current = node.text?.toString()?.trim().orEmpty()
        if (current.isNotEmpty()) return false

        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun recycle() = node.recycle()
}

private object A11yFieldScanner {
    private const val CHROME_PACKAGE = "com.android.chrome"
    private const val MAX_LABEL_GAP_Y = 220

    fun scan(
        windows: List<AccessibilityWindowInfo>?,
        activeRoot: AccessibilityNodeInfo?,
    ): List<A11yEditableField> {
        val roots = chromeRoots(windows, activeRoot)
        if (roots.isEmpty()) return emptyList()

        val anchors = mutableListOf<TextAnchor>()
        val fields = mutableListOf<A11yEditableField>()
        var sequence = 0

        roots.forEach { root ->
            walk(root) { node ->
                sequence++
                addAnchor(node, anchors)
                if (!isEditableInput(node)) return@walk

                val label = nodeLabel(node) ?: nearestAnchorLabel(node, anchors) ?: return@walk
                val copy = AccessibilityNodeInfo.obtain(node)
                val key = readStringProp(node, "getUniqueId") ?: "node-$sequence-${copy.hashCode()}"
                fields += A11yEditableField(key = key, label = cleanLabel(label), node = copy)
            }
        }
        return fields
    }

    private fun chromeRoots(
        windows: List<AccessibilityWindowInfo>?,
        activeRoot: AccessibilityNodeInfo?,
    ): List<AccessibilityNodeInfo> {
        val fromWindows = windows
            ?.asSequence()
            ?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.mapNotNull { it.root }
            ?.filter { it.packageName?.toString() == CHROME_PACKAGE }
            ?.toList()
            .orEmpty()
        if (fromWindows.isNotEmpty()) return fromWindows

        return activeRoot
            ?.takeIf { it.packageName?.toString() == CHROME_PACKAGE }
            ?.let { listOf(it) }
            .orEmpty()
    }

    private fun walk(node: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Unit) {
        visit(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            walk(child, visit)
            child.recycle()
        }
    }

    private fun isEditableInput(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser || !node.isEditable || !node.isEnabled) return false
        val hasSetText = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        return hasSetText
    }

    private fun addAnchor(
        node: AccessibilityNodeInfo,
        anchors: MutableList<TextAnchor>,
    ) {
        val label = textualNodeLabel(node) ?: return
        val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        anchors += TextAnchor(label = cleanLabel(label), bounds = bounds)
    }

    private fun textualNodeLabel(node: AccessibilityNodeInfo): String? {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return null
        if (text.length > 120) return null
        if (text == "*" || text.equals("This is a required question", ignoreCase = true)) return null
        return text
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String? {
        val supplemental = readStringProp(node, "getSupplementalDescription").orEmpty()
        if (supplemental.isNotBlank()) return supplemental

        val hint = node.hintText?.toString()?.trim().orEmpty()
        if (hint.isNotBlank() && !hint.equals("This is a required question", ignoreCase = true)) return hint

        val description = node.contentDescription?.toString()?.trim().orEmpty()
        if (description.isNotBlank()) return description

        return null
    }

    private fun nearestAnchorLabel(
        node: AccessibilityNodeInfo,
        anchors: List<TextAnchor>,
    ): String? {
        val nodeBounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        val candidate = anchors
            .asReversed()
            .firstOrNull { anchor ->
                val dy = nodeBounds.top - anchor.bounds.bottom
                dy in 0..MAX_LABEL_GAP_Y && horizontallyOverlaps(nodeBounds, anchor.bounds)
            }
        return candidate?.label
    }

    private fun horizontallyOverlaps(a: android.graphics.Rect, b: android.graphics.Rect): Boolean {
        val overlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
        return overlap > 24
    }

    private fun cleanLabel(raw: String): String =
        raw.replace(Regex("\\s+"), " ").trim().removeSuffix("*").trim()

    private fun readStringProp(node: AccessibilityNodeInfo, methodName: String): String? {
        val method: Method = runCatching { AccessibilityNodeInfo::class.java.getMethod(methodName) }.getOrNull()
            ?: return null
        val value = runCatching { method.invoke(node) }.getOrNull() as? CharSequence ?: return null
        return value.toString().trim().takeIf { it.isNotBlank() }
    }

    private data class TextAnchor(
        val label: String,
        val bounds: android.graphics.Rect,
    )
}
