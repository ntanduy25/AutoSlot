package com.autoregistershift.automation

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.autoregistershift.automation.agents.GrabZoneFilterPolicy
import com.autoregistershift.model.ShiftInfo
import com.autoregistershift.util.ShiftDateParser
import com.autoregistershift.util.TargetDayHelper
import com.autoregistershift.util.TimeRegex
import java.time.LocalDate

class NodeFinder {
    fun allNodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = allNodes(root, parents = null)

    private fun allNodes(
        root: AccessibilityNodeInfo?,
        parents: MutableMap<AccessibilityNodeInfo, AccessibilityNodeInfo>?
    ): List<AccessibilityNodeInfo> {
        if (root == null) return emptyList()
        val result = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            result += node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child ->
                    parents?.put(child, node)
                    queue.addLast(child)
                }
            }
        }
        return result
    }

    fun nodeText(node: AccessibilityNodeInfo): String =
        if (node.isPassword) "" else listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
            .joinToString(" ").trim()

    fun visibleNodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> =
        allNodes(root).filter(::isVisible)

    internal fun visibleNodesWithParents(
        root: AccessibilityNodeInfo?,
        parents: MutableMap<AccessibilityNodeInfo, AccessibilityNodeInfo>
    ): List<AccessibilityNodeInfo> = allNodes(root, parents).filter(::isVisible)

    fun subtreeText(node: AccessibilityNodeInfo, maxNodes: Int = 40): String {
        val text = mutableListOf<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(node)
        var visited = 0
        while (queue.isNotEmpty() && visited < maxNodes) {
            val current = queue.removeFirst()
            visited++
            if (isVisible(current)) text += nodeText(current)
            for (index in 0 until current.childCount) current.getChild(index)?.let(queue::addLast)
        }
        return text.joinToString(" ").trim()
    }

    fun containsAny(root: AccessibilityNodeInfo?, candidates: List<String>): Boolean =
        candidates.any(String::isNotBlank) && containsAny(visibleNodes(root), candidates)

    internal fun containsAny(nodes: List<AccessibilityNodeInfo>, candidates: List<String>): Boolean =
        nodes.any { node ->
            val text = nodeText(node)
            candidates.any { it.isNotBlank() && text.contains(it, ignoreCase = true) }
        }

    fun findByTexts(root: AccessibilityNodeInfo?, candidates: List<String>): AccessibilityNodeInfo? =
        visibleNodes(root).firstOrNull { node ->
            val text = nodeText(node)
            candidates.any { it.isNotBlank() && text.contains(it, ignoreCase = true) }
        }

    fun findRegisterAction(root: AccessibilityNodeInfo?, candidates: List<String>): AccessibilityNodeInfo? =
        findRegisterAction(visibleNodes(root), candidates)

    internal fun findRegisterAction(nodes: List<AccessibilityNodeInfo>, candidates: List<String>): AccessibilityNodeInfo? =
        nodes.firstOrNull { node ->
            node.isEnabled && listOfNotNull(node.text, node.contentDescription).any {
                RegistrationTextPolicy.isRegisterAction(it.toString(), candidates)
            }
        }

    fun findRetryAction(root: AccessibilityNodeInfo?, allowGenericRefresh: Boolean = true): AccessibilityNodeInfo? {
        val visible = visibleNodes(root)
        if (root?.packageName?.toString() == GrabZoneFilterPolicy.PACKAGE &&
            visible.any { it.viewIdResourceName == GrabZoneFilterPolicy.GENERAL_ERROR_ROOT_ID }
        ) {
            // The clickable Grab button is several decorative wrappers above its text.
            return visible.singleOrNull { node ->
                node.viewIdResourceName == GrabZoneFilterPolicy.GENERAL_ERROR_BUTTON_ID &&
                    node.isEnabled && node.isClickable &&
                    visibleNodes(node).any { LoadErrorPolicy.isExplicitRetryAction(nodeText(it)) }
            }
        }
        val explicit = visible.firstOrNull { node ->
            clickable(node) != null && listOfNotNull(node.text, node.contentDescription).any {
                LoadErrorPolicy.isExplicitRetryAction(it.toString())
            }
        }
        if (explicit != null || !allowGenericRefresh) return explicit
        return visible.firstOrNull { node ->
            clickable(node) != null && listOfNotNull(node.text, node.contentDescription).any {
                LoadErrorPolicy.isRetryAction(it.toString(), allowGenericRefresh = true)
            }
        }
    }

    fun clickableActionLabels(root: AccessibilityNodeInfo?): List<String> =
        visibleNodes(root)
            .filter { !it.isPassword && clickable(it) != null }
            .flatMap { listOfNotNull(it.text?.toString(), it.contentDescription?.toString()) }
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()

    fun findExactTextAction(root: AccessibilityNodeInfo?, candidates: List<String>): AccessibilityNodeInfo? {
        val visible = visibleNodes(root)
        for (candidate in candidates) {
            val expected = LoadErrorPolicy.normalize(candidate)
            if (expected.isEmpty()) continue
            val match = visible.firstOrNull { node ->
                clickable(node) != null && listOfNotNull(node.text, node.contentDescription).any { raw ->
                    LoadErrorPolicy.normalize(raw.toString()) == expected
                }
            }
            if (match != null) return match
        }
        return null
    }

    fun findDayTab(
        root: AccessibilityNodeInfo?,
        screenHeight: Int,
        targetDate: LocalDate,
        today: LocalDate = LocalDate.now()
    ): AccessibilityNodeInfo? {
        val visible = visibleNodes(root)
        val visited = mutableSetOf<AccessibilityNodeInfo>()
        val candidates = visible.mapNotNull { node ->
            val target = clickable(node) ?: return@mapNotNull null
            if (!visited.add(target)) return@mapNotNull null
            val bounds = Rect().also(target::getBoundsInScreen)
            if (bounds.isEmpty || (screenHeight > 0 && bounds.centerY() > screenHeight * 0.55f)) {
                return@mapNotNull null
            }
            val label = listOfNotNull(
                target.contentDescription?.toString(),
                target.text?.toString(),
                subtreeText(target, maxNodes = 12)
            ).firstOrNull { it.isNotBlank() } ?: return@mapNotNull null
            if (TimeRegex.findAll(label).isNotEmpty()) return@mapNotNull null
            if (!TargetDayHelper.matchesTabText(label, targetDate, today)) return@mapNotNull null
            target to bounds
        }
        return candidates.minByOrNull { (_, bounds) -> bounds.top }?.first
    }

    fun findBookedShiftCard(
        root: AccessibilityNodeInfo?,
        screenHeight: Int,
        targetDate: LocalDate,
        canonicalRangeId: String,
        defaultDate: LocalDate? = targetDate,
        today: LocalDate = LocalDate.now()
    ): DetectedShift? {
        val detected = detectShifts(root, screenHeight, defaultDate = defaultDate, referenceDate = today)
        return detected.firstOrNull { item ->
            val itemRange = SlotRangePolicy.canonicalKey(item.shift.startTime, item.shift.endTime)
            itemRange == canonicalRangeId && item.shift.date == targetDate.toString()
        }
    }

    fun selectedDateLabels(root: AccessibilityNodeInfo?): List<String> =
        selectedDateLabels(visibleNodes(root))

    fun clickable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? = clickable(node, parents = null)

    internal fun clickable(
        node: AccessibilityNodeInfo?,
        parents: Map<AccessibilityNodeInfo, AccessibilityNodeInfo>?,
        maxNodes: Int = 6
    ): AccessibilityNodeInfo? {
        var current = node
        repeat(maxNodes) {
            if (current?.isClickable == true && current.isEnabled) return current
            current = current?.let { if (parents == null) it.parent else parents[it] }
        }
        return null
    }

    fun hasLoading(root: AccessibilityNodeInfo?, loadingTexts: List<String>): Boolean =
        visibleNodes(root).any {
            it.className?.toString()?.contains("ProgressBar", ignoreCase = true) == true ||
                loadingTexts.any { marker -> marker.isNotBlank() && nodeText(it).contains(marker, ignoreCase = true) }
        }

    fun hasTimeRange(root: AccessibilityNodeInfo?): Boolean =
        visibleNodes(root).any { SlotRangePolicy.singleRange(nodeText(it)) != null }

    fun fallbackShiftInfo(root: AccessibilityNodeInfo?, confirmedDate: LocalDate? = null): ShiftInfo? {
        val nodes = visibleNodes(root)
        val timeNodes = nodes.filter { TimeRegex.findAll(nodeText(it)).isNotEmpty() }
        // A parent often repeats its children's accessible text. Keep only the
        // most specific time-bearing nodes, but reject independent repeated rows.
        val ancestors = mutableSetOf<AccessibilityNodeInfo>()
        timeNodes.forEach { node ->
            var parent = node.parent
            var depth = 0
            while (parent != null && depth++ < 64) {
                ancestors += parent
                parent = parent.parent
            }
        }
        val fragments = timeNodes.filterNot { it in ancestors }.map(::nodeText)
        return FallbackShiftPolicy.resolve(
            rangeFragments = fragments,
            screenText = nodes.map(::nodeText).filter(String::isNotBlank).distinct().joinToString("\n"),
            selectedDateLabels = selectedDateLabels(nodes),
            referenceDate = LocalDate.now(),
            confirmedDate = confirmedDate
        )
    }

    private fun selectedDateLabels(nodes: List<AccessibilityNodeInfo>): List<String> =
        nodes.filter { it.isSelected }.flatMap { node ->
            // Keep text and description separate: both may contain the same bare date.
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                .filter(String::isNotBlank).ifEmpty { listOf(subtreeText(node)) }
        }.distinct()

    fun detectShifts(
        root: AccessibilityNodeInfo?,
        screenHeight: Int,
        defaultDate: LocalDate? = null,
        referenceDate: LocalDate = LocalDate.now()
    ): List<DetectedShift> {
        val nodes = visibleNodes(root)
        val selectedDates = selectedDateLabels(nodes).mapNotNull { label ->
            val parsed = ShiftDateParser.parseSelectedDate(label, referenceDate)
                ?: if (TimeRegex.findAll(label).isEmpty()) TargetDayHelper.parseTabDate(label, referenceDate) else null
            if (parsed == null && ShiftDateParser.hasSelectedCalendarLabel(label)) return emptyList()
            parsed
        }.distinct()
        if (selectedDates.size > 1) return emptyList()
        val selectedDate = selectedDates.singleOrNull() ?: defaultDate
        val visitedTargets = mutableSetOf<AccessibilityNodeInfo>()
        val candidates = nodes.mapNotNull { node ->
            val clickable = clickable(node)
            val target = clickable ?: node
            if (!visitedTargets.add(target)) return@mapNotNull null
            val bounds = Rect().also(target::getBoundsInScreen)
            if (bounds.isEmpty || bounds.centerY() < screenHeight * .06 || bounds.centerY() > screenHeight * .96) {
                return@mapNotNull null
            }
            // Thẻ ca có thể nằm sâu trong một hàng clickable lớn; đọc đủ node
            // để không bỏ sót cặp giờ khi hàng chứa nhiều nhãn phụ.
            val content = if (clickable != null) subtreeText(clickable, maxNodes = 80) else nodeText(node)
            val range = SlotRangePolicy.singleRange(content) ?: return@mapNotNull null
            val cardDate = ShiftDateParser.parse(content, referenceDate)
            if (cardDate == null && ShiftDateParser.hasCalendarLabel(content)) return@mapNotNull null
            if (cardDate != null && selectedDate != null && cardDate != selectedDate) return@mapNotNull null
            val info = ShiftInfo(
                date = (cardDate ?: selectedDate ?: referenceDate).toString(),
                startTime = range.first,
                endTime = range.second,
                content = content
            )
            DetectedShift(info, target, bounds)
        }
        // Sắp theo đúng thứ tự hiển thị để ca trên cùng được xử lý trước và
        // các ca còn lại vẫn được giữ nguyên cho vòng xử lý kế tiếp.
        return candidates.distinctBy { it.shift.identifier }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
    }

    private fun isVisible(node: AccessibilityNodeInfo): Boolean {
        if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) return false
        val bounds = Rect().also(node::getBoundsInScreen)
        return !bounds.isEmpty && bounds.width() > 1 && bounds.height() > 1
    }
}

data class DetectedShift(
    val shift: ShiftInfo,
    val node: AccessibilityNodeInfo,
    val bounds: Rect
)
