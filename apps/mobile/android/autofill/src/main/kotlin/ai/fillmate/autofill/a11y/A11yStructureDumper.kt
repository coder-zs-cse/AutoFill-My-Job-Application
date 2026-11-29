package ai.fillmate.autofill.a11y

import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.lang.reflect.Method

/**
 * PHASE 1 SPIKE TOOL. Recursively logs every public AccessibilityNodeInfo property (via
 * reflection) so we can compare Chrome's a11y tree to AssistStructure for Google Forms.
 * Save logcat to docs/spikes/a11y-structure/<site>.txt:
 *   adb logcat -s FillmateA11y
 */
object A11yStructureDumper {
    private const val TAG = "FillmateA11y"
    /** Logcat truncates ~4k; leave headroom and continue on the next line. */
    private const val MAX_LOG_CHARS = 3500

    private val skipMethodNames = setOf(
        "getClass",
        "getChild", // needs index; children are walked explicitly
    )

    private val nodeAccessors: List<Method> by lazy {
        AccessibilityNodeInfo::class.java.methods
            .filter { m ->
                m.parameterCount == 0 &&
                    (m.name.startsWith("get") || m.name.startsWith("is")) &&
                    m.name !in skipMethodNames
            }
            .sortedBy { it.name }
    }

    fun dumpWindows(windows: List<AccessibilityWindowInfo>?) {
        if (windows.isNullOrEmpty()) {
            Log.d(TAG, "windows=empty")
            return
        }
        Log.d(TAG, "windows=${windows.size}")
        windows.forEachIndexed { index, window ->
            val bounds = Rect()
            window.getBoundsInScreen(bounds)
            Log.d(
                TAG,
                "window[$index] type=${window.type} title=${window.title} " +
                    "active=${window.isActive} focused=${window.isFocused} " +
                    "pkg=${window.root?.packageName} bounds=$bounds",
            )
            window.root?.let { dumpNode(it, depth = 0) }
                ?: Log.d(TAG, "window[$index] root=null")
        }
    }

    fun dumpRoot(root: AccessibilityNodeInfo?) {
        if (root == null) {
            Log.d(TAG, "root=null")
            return
        }
        Log.d(TAG, "root package=${root.packageName} class=${root.className}")
        dumpNode(root, depth = 0)
    }

    private fun dumpNode(n: AccessibilityNodeInfo, depth: Int) {
        val indent = "  ".repeat(depth)
        val props = LinkedHashMap<String, String>()

        for (method in nodeAccessors) {
            val key = accessorKey(method.name)
            val value = runCatching { method.invoke(n) }.getOrElse { "ERR:${it.javaClass.simpleName}" }
            props[key] = stringify(value)
        }

        val bounds = Rect()
        n.getBoundsInScreen(bounds)
        props["boundsInScreen"] = bounds.toShortString()

        logChunked("$indent${props.entries.joinToString(" ") { "${it.key}=${it.value}" }}")

        for (i in 0 until n.childCount) {
            val child = n.getChild(i) ?: continue
            dumpNode(child, depth + 1)
        }
    }

    private fun accessorKey(methodName: String): String = when {
        methodName.startsWith("get") && methodName.length > 3 ->
            methodName[3].lowercaseChar() + methodName.substring(4)
        methodName.startsWith("is") && methodName.length > 2 ->
            methodName[2].lowercaseChar() + methodName.substring(3)
        else -> methodName
    }

    private fun stringify(value: Any?): String = when (value) {
        null -> "null"
        is Array<*> -> value.joinToString(prefix = "[", postfix = "]") { stringify(it) }
        is BooleanArray -> value.contentToString()
        is IntArray -> value.contentToString()
        is LongArray -> value.contentToString()
        is FloatArray -> value.contentToString()
        is DoubleArray -> value.contentToString()
        is CharArray -> value.concatToString()
        is CharSequence -> value.toString().replace('\n', ' ').replace('\r', ' ')
        is List<*> -> value.joinToString(prefix = "[", postfix = "]") { stringify(it) }
        else -> value.toString().replace('\n', ' ').replace('\r', ' ')
    }

    private fun logChunked(message: String) {
        if (message.length <= MAX_LOG_CHARS) {
            Log.d(TAG, message)
            return
        }
        var offset = 0
        var part = 0
        while (offset < message.length) {
            val end = (offset + MAX_LOG_CHARS).coerceAtMost(message.length)
            val suffix = if (end < message.length) " …" else ""
            val prefix = if (part == 0) "" else "…cont[$part] "
            Log.d(TAG, prefix + message.substring(offset, end) + suffix)
            offset = end
            part++
        }
    }
}
