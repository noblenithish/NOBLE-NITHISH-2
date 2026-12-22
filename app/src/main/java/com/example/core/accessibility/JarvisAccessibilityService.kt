package com.example.core.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.Locale

data class ScreenNodeInfo(
    val index: Int,
    val text: String,
    val contentDescription: String,
    val viewId: String,
    val className: String,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isPassword: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val label: String
        get() = when {
            isPassword -> "[password field masked]"
            text.isNotBlank() -> text
            contentDescription.isNotBlank() -> contentDescription
            viewId.isNotBlank() -> viewId.substringAfterLast("/")
            else -> className.substringAfterLast(".")
        }

    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class ScreenSnapshot(
    val packageName: String,
    val timestampMillis: Long,
    val nodes: List<ScreenNodeInfo>,
    val summaryText: String
)

object JarvisAccessibilityBridge {
    private const val MAX_NODES = 80
    private const val MAX_SUMMARY_CHARS = 3000
    const val SENSITIVE_PREFIX = "SENSITIVE_ACTION_REQUIRES_CONFIRMATION:"

    private val sensitiveKeywords = listOf(
        "pay now",
        "proceed to pay",
        "submit payment",
        "complete purchase",
        "place order",
        "confirm order",
        "confirm booking",
        "confirm payment",
        "buy now",
        "checkout",
        "check out",
        "book now",
        "send email",
        "send message",
        "delete",
        "remove account",
        "transfer",
        "authorize payment",
        "pay ",
        "send"
    )

    private val exactSensitiveWords = setOf(
        "pay",
        "send",
        "buy",
        "purchase",
        "checkout",
        "delete",
        "confirm",
        "order"
    )

    private var serviceRef: WeakReference<JarvisAccessibilityService>? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _latestSnapshot = MutableStateFlow<ScreenSnapshot?>(null)
    val latestSnapshot: StateFlow<ScreenSnapshot?> = _latestSnapshot.asStateFlow()

    fun attach(service: JarvisAccessibilityService) {
        serviceRef = WeakReference(service)
        _connected.value = true
    }

    fun detach(service: JarvisAccessibilityService) {
        if (serviceRef?.get() === service) {
            serviceRef = null
            _connected.value = false
            _latestSnapshot.value = null
        }
    }

    fun clearSnapshot() {
        _latestSnapshot.value = null
    }

    fun isSensitiveLabel(rawLabel: String): Boolean {
        val normalized = rawLabel.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return false
        if (normalized in exactSensitiveWords) return true
        return sensitiveKeywords.any { keyword ->
            if (keyword == "send") {
                Regex("""\bsend\b""").containsMatchIn(normalized) &&
                    !normalized.contains("sender") &&
                    !normalized.contains("resend code")
            } else {
                normalized.contains(keyword)
            }
        }
    }

    fun captureSnapshot(privacyKillSwitchActive: Boolean = false): ScreenSnapshot? {
        if (privacyKillSwitchActive) {
            _latestSnapshot.value = null
            return null
        }
        val service = serviceRef?.get() ?: return null
        val root = service.rootInActiveWindow ?: return null
        return try {
            val packageName = root.packageName?.toString().orEmpty()
            val collected = mutableListOf<ScreenNodeInfo>()
            traverseNodes(root, collected)
            val summary = buildSummary(packageName, collected)
            ScreenSnapshot(
                packageName = packageName,
                timestampMillis = System.currentTimeMillis(),
                nodes = collected,
                summaryText = summary
            ).also { _latestSnapshot.value = it }
        } finally {
            runCatching { root.recycle() }
        }
    }

    fun readScreenSummary(privacyKillSwitchActive: Boolean = false): Result<String> {
        if (privacyKillSwitchActive) {
            return Result.failure(IllegalStateException("Privacy Kill-Switch is active. Disable it before reading the screen."))
        }
        val snap = captureSnapshot(privacyKillSwitchActive = false)
            ?: return Result.failure(IllegalStateException("Accessibility Agent is not connected or no active window is visible."))
        return Result.success(snap.summaryText)
    }

    fun clickNode(
        query: String,
        allowSensitive: Boolean = false,
        privacyKillSwitchActive: Boolean = false
    ): Result<String> {
        if (privacyKillSwitchActive) {
            return Result.failure(IllegalStateException("Privacy Kill-Switch is active."))
        }
        val service = serviceRef?.get()
            ?: return Result.failure(IllegalStateException("Accessibility Agent is not enabled."))
        val root = service.rootInActiveWindow
            ?: return Result.failure(IllegalStateException("No active screen window found."))

        return try {
            val targetQuery = query.trim()
            if (targetQuery.isBlank()) {
                return Result.failure(IllegalArgumentException("Please specify what button or item to tap."))
            }
            val match = findMatchingNode(root, targetQuery)
                ?: return Result.failure(IllegalStateException("Could not find \"$targetQuery\" on the current screen."))

            val nodeLabel = listOfNotNull(
                match.text?.toString()?.takeIf { it.isNotBlank() },
                match.contentDescription?.toString()?.takeIf { it.isNotBlank() },
                match.viewIdResourceName?.substringAfterLast("/")?.takeIf { it.isNotBlank() }
            ).firstOrNull().orEmpty()

            if (!allowSensitive && (isSensitiveLabel(nodeLabel) || isSensitiveLabel(targetQuery))) {
                return Result.failure(
                    IllegalStateException(
                        "$SENSITIVE_PREFIX Pausing before tapping \"$nodeLabel\". Please confirm before proceeding."
                    )
                )
            }

            val clickable = findClickableAncestor(match)
            val clicked = clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            if (clicked) {
                captureSnapshot(false)
                Result.success("Tapped \"${nodeLabel.ifBlank { targetQuery }}\".")
            } else {
                val rect = Rect()
                match.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    val dispatched = service.tapAt(rect.exactCenterX(), rect.exactCenterY())
                    if (dispatched) {
                        Result.success("Tapped \"${nodeLabel.ifBlank { targetQuery }}\".")
                    } else {
                        Result.failure(IllegalStateException("Failed to dispatch tap on \"$nodeLabel\"."))
                    }
                } else {
                    Result.failure(IllegalStateException("Element \"$nodeLabel\" is not clickable."))
                }
            }
        } finally {
            runCatching { root.recycle() }
        }
    }

    fun typeText(
        targetQuery: String,
        text: String,
        privacyKillSwitchActive: Boolean = false
    ): Result<String> {
        if (privacyKillSwitchActive) {
            return Result.failure(IllegalStateException("Privacy Kill-Switch is active."))
        }
        val service = serviceRef?.get()
            ?: return Result.failure(IllegalStateException("Accessibility Agent is not enabled."))
        val root = service.rootInActiveWindow
            ?: return Result.failure(IllegalStateException("No active screen window found."))

        return try {
            val editableNode = findEditableNode(root, targetQuery.trim())
                ?: return Result.failure(IllegalStateException("No editable text field found on screen."))
            if (editableNode.isPassword) {
                return Result.failure(IllegalStateException("Refusing to type into a password field for safety."))
            }
            editableNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val success = editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (success) {
                captureSnapshot(false)
                Result.success("Typed text into the active input field.")
            } else {
                Result.failure(IllegalStateException("The current app rejected text input."))
            }
        } finally {
            runCatching { root.recycle() }
        }
    }

    fun scroll(
        direction: String,
        privacyKillSwitchActive: Boolean = false
    ): Result<String> {
        if (privacyKillSwitchActive) {
            return Result.failure(IllegalStateException("Privacy Kill-Switch is active."))
        }
        val service = serviceRef?.get()
            ?: return Result.failure(IllegalStateException("Accessibility Agent is not enabled."))
        val root = service.rootInActiveWindow
            ?: return Result.failure(IllegalStateException("No active screen window found."))

        val forward = when (direction.trim().lowercase(Locale.US)) {
            "up", "back", "backward", "previous", "top" -> false
            else -> true
        }
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        val label = if (forward) "down" else "up"

        return try {
            val scrollable = findScrollableNode(root, action)
            val scrolled = scrollable?.performAction(action) == true
            if (scrolled) {
                captureSnapshot(false)
                Result.success("Scrolled $label.")
            } else {
                val swiped = service.swipeVertical(forward)
                if (swiped) Result.success("Scrolled $label.")
                else Result.failure(IllegalStateException("Could not scroll $label on this screen."))
            }
        } finally {
            runCatching { root.recycle() }
        }
    }

    fun performGlobal(
        actionName: String,
        privacyKillSwitchActive: Boolean = false
    ): Result<String> {
        if (privacyKillSwitchActive) {
            return Result.failure(IllegalStateException("Privacy Kill-Switch is active."))
        }
        val service = serviceRef?.get()
            ?: return Result.failure(IllegalStateException("Accessibility Agent is not enabled."))

        val globalAction = when (actionName.trim().lowercase(Locale.US)) {
            "back", "go back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home", "go home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents", "recent", "recent apps", "overview" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications", "notification shade" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick settings", "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> return Result.failure(IllegalArgumentException("Unsupported global action: $actionName"))
        }
        return if (service.performGlobalAction(globalAction)) {
            Result.success("Executed system action: $actionName.")
        } else {
            Result.failure(IllegalStateException("Android declined system action: $actionName."))
        }
    }

    private fun traverseNodes(node: AccessibilityNodeInfo?, out: MutableList<ScreenNodeInfo>) {
        if (node == null || out.size >= MAX_NODES) return
        val isPassword = node.isPassword
        val rawText = if (isPassword) "••••" else node.text?.toString()?.trim().orEmpty()
        val rawDesc = if (isPassword) "" else node.contentDescription?.toString()?.trim().orEmpty()
        val viewId = node.viewIdResourceName?.toString().orEmpty()
        val className = node.className?.toString().orEmpty()
        val isMeaningful = rawText.isNotBlank() || rawDesc.isNotBlank() || node.isClickable ||
            node.isEditable || node.isScrollable

        if (node.isVisibleToUser && isMeaningful) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            out += ScreenNodeInfo(
                index = out.size,
                text = rawText.take(120),
                contentDescription = rawDesc.take(120),
                viewId = viewId,
                className = className,
                isClickable = node.isClickable,
                isEditable = node.isEditable,
                isScrollable = node.isScrollable,
                isPassword = isPassword,
                left = rect.left,
                top = rect.top,
                right = rect.right,
                bottom = rect.bottom
            )
        }

        for (i in 0 until node.childCount) {
            if (out.size >= MAX_NODES) break
            val child = node.getChild(i)
            traverseNodes(child, out)
        }
    }

    private fun buildSummary(packageName: String, nodes: List<ScreenNodeInfo>): String {
        val sb = StringBuilder()
        sb.appendLine("Active app: ${packageName.ifBlank { "unknown" }}")
        for (node in nodes) {
            if (sb.length >= MAX_SUMMARY_CHARS) break
            val flags = buildList {
                if (node.isClickable) add("clickable")
                if (node.isEditable) add("input")
                if (node.isScrollable) add("scrollable")
                if (node.isPassword) add("password-masked")
            }.joinToString(",")
            val suffix = if (flags.isNotEmpty()) " [$flags]" else ""
            sb.appendLine("#${node.index} ${node.label}$suffix")
        }
        return sb.toString().trim().take(MAX_SUMMARY_CHARS)
    }

    private fun findMatchingNode(root: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        val lower = query.lowercase(Locale.US)
        val indexMatch = Regex("""^#?(\d+)$""").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (indexMatch != null) {
            val snap = _latestSnapshot.value
            val labelHint = snap?.nodes?.firstOrNull { it.index == indexMatch }?.let {
                it.text.ifBlank { it.contentDescription }
            }.orEmpty()
            if (labelHint.isNotBlank()) {
                findByText(root, labelHint.lowercase(Locale.US))?.let { return it }
            }
        }
        return findByText(root, lower)
    }

    private fun findByText(node: AccessibilityNodeInfo?, lowerQuery: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && !node.isPassword) {
            val text = node.text?.toString()?.lowercase(Locale.US).orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase(Locale.US).orEmpty()
            val id = node.viewIdResourceName?.substringAfterLast("/")?.lowercase(Locale.US).orEmpty()
            if (text == lowerQuery || desc == lowerQuery || id == lowerQuery) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            findByText(node.getChild(i), lowerQuery)?.let { return it }
        }
        if (node.isVisibleToUser && !node.isPassword) {
            val text = node.text?.toString()?.lowercase(Locale.US).orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase(Locale.US).orEmpty()
            val id = node.viewIdResourceName?.substringAfterLast("/")?.lowercase(Locale.US).orEmpty()
            if (text.contains(lowerQuery) || desc.contains(lowerQuery) || id.contains(lowerQuery)) {
                return node
            }
        }
        return null
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return node
    }

    private fun findEditableNode(root: AccessibilityNodeInfo, targetQuery: String): AccessibilityNodeInfo? {
        val lower = targetQuery.lowercase(Locale.US)
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectEditable(root, candidates)
        if (candidates.isEmpty()) return null
        if (lower.isNotBlank()) {
            candidates.firstOrNull {
                val hint = it.hintText?.toString()?.lowercase(Locale.US).orEmpty()
                val desc = it.contentDescription?.toString()?.lowercase(Locale.US).orEmpty()
                val id = it.viewIdResourceName?.substringAfterLast("/")?.lowercase(Locale.US).orEmpty()
                hint.contains(lower) || desc.contains(lower) || id.contains(lower)
            }?.let { return it }
        }
        return candidates.firstOrNull { it.isFocused } ?: candidates.first()
    }

    private fun collectEditable(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        if (node.isVisibleToUser && node.isEditable) out += node
        for (i in 0 until node.childCount) {
            collectEditable(node.getChild(i), out)
        }
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?, action: Int): AccessibilityNodeInfo? {
        if (node == null) return null
        val supports = node.actionList.any { it.id == action }
        if (node.isVisibleToUser && (node.isScrollable || supports)) {
            return node
        }
        for (i in 0 until node.childCount) {
            findScrollableNode(node.getChild(i), action)?.let { return it }
        }
        return null
    }
}

class JarvisAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        JarvisAccessibilityBridge.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Snapshot is captured on-demand before UI automation / planning to preserve privacy and battery.
    }

    override fun onInterrupt() {
        JarvisAccessibilityBridge.clearSnapshot()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        JarvisAccessibilityBridge.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        JarvisAccessibilityBridge.detach(this)
        super.onDestroy()
    }

    internal fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    internal fun swipeVertical(scrollDown: Boolean): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val startY = if (scrollDown) dm.heightPixels * 0.72f else dm.heightPixels * 0.28f
        val endY = if (scrollDown) dm.heightPixels * 0.28f else dm.heightPixels * 0.72f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 280L))
            .build()
        return dispatchGesture(gesture, null, null)
    }
}
