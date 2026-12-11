package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.MyCodeApp
import com.example.data.preferences.MonitorPreferences
import com.example.domain.AppCaseMode
import com.example.domain.CodeExtractor
import com.example.domain.NormalizedRegion
import com.example.domain.RegionWatcherKind
import com.example.domain.ScreenCoord
import com.example.domain.SourceApp
import java.util.concurrent.Executors

class CodeAccessibilityService : AccessibilityService() {

    private var lastWindowSignature: String = ""
    private var lastScannedNodesHash: Int = 0
    private var lastTeamCodeNodesHash: Int = 0
    private var lastContentScanMillis: Long = 0L
    private var lastTeamCodeScanMillis: Long = 0L
    private var pendingContentPackage: String? = null
    private var hasPendingScan: Boolean = false
    private var hasPendingTeamCodeScan: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ocrExecutor = Executors.newSingleThreadExecutor()

    private val pendingScanRunnable = Runnable {
        hasPendingScan = false
        val pkg = pendingContentPackage ?: return@Runnable
        pendingContentPackage = null
        performScreenScan(pkg)
    }

    private val pendingTeamCodeScanRunnable = Runnable {
        hasPendingTeamCodeScan = false
        performTeamCodeScreenScan()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        ScreenOcrProcessor.warmup()
        val app = applicationContext as? MyCodeApp ?: return
        val engine = app.container.captureEngine

        engine.registerScreenBaselineProvider { mode ->
            val prefs = app.container.preferencesRepository.currentFast()
            extractCurrentWindowCodes(mode, mainTextRegion(prefs))
        }
        engine.registerTeamCodeBaselineProvider {
            val prefs = app.container.preferencesRepository.currentFast()
            extractCurrentTeamCodes(prefs.teamCodeConfig.watchRegion)
        }
        engine.registerExternalBrowserAutoRedeemHandler { code, mode ->
            mainHandler.post {
                tryAutoRedeemInExternalBrowser(code, mode)
            }
        }
        engine.registerScreenOcrHandler {
            triggerInstantScreenOcr()
        }
        engine.registerContinuousMainOcrHandler {
            triggerContinuousMainOcr()
        }
        engine.registerContinuousTeamCodeOcrHandler {
            triggerContinuousTeamCodeOcr()
        }
        engine.registerTeamCodeGestureHandler { coord1, coord2, delayMs, onDone ->
            mainHandler.post {
                dispatchTapSequence(coord1, coord2, delayMs, onDone)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val evt = event ?: return
        val pkg = evt.packageName?.toString() ?: return
        if (pkg == applicationContext.packageName) return

        val app = applicationContext as? MyCodeApp ?: return
        val container = app.container
        val prefs = container.preferencesRepository.currentFast()
        if (!prefs.hasValidAccess()) return

        if (evt.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val className = evt.className?.toString().orEmpty()
            val windowSignature = "$pkg|$className"
            if (windowSignature != lastWindowSignature && !className.contains("Toast", ignoreCase = true)) {
                lastWindowSignature = windowSignature
                lastScannedNodesHash = 0
                lastTeamCodeNodesHash = 0
            }
        }

        // 1. Main watcher (WhatsApp / Instagram)
        val sourceApp = SourceApp.fromPackageName(pkg)
        if (sourceApp != null && prefs.monitoringActive && prefs.isAppEnabled(sourceApp)) {
            val mode = prefs.activeCaseMode
            val textRegion = mainTextRegion(prefs)

            // Only bypass spatial tree filtering if no region filter is configured
            if (textRegion == null) {
                val eventTexts = evt.text
                if (!eventTexts.isNullOrEmpty()) {
                    val directSegments = ArrayList<String>(eventTexts.size)
                    for (cs in eventTexts) {
                        if (cs != null && hasCandidateChars(cs, mode)) {
                            directSegments.add(cs.toString().trim())
                        }
                    }
                    if (directSegments.isNotEmpty()) {
                        container.captureEngine.processScreenNodes(
                            packageName = pkg,
                            senderTitle = "${sourceApp.displayName} screen",
                            nodeTexts = directSegments
                        )
                    }
                }
            }

            val now = System.currentTimeMillis()
            val elapsed = now - lastContentScanMillis
            if (evt.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && elapsed < CONTENT_SCAN_COOLDOWN_MS) {
                pendingContentPackage = pkg
                if (!hasPendingScan) {
                    hasPendingScan = true
                    mainHandler.postDelayed(pendingScanRunnable, (CONTENT_SCAN_COOLDOWN_MS - elapsed).coerceAtLeast(1L))
                }
            } else {
                mainHandler.removeCallbacks(pendingScanRunnable)
                hasPendingScan = false
                pendingContentPackage = null
                performScreenScan(pkg)
            }
        }

        // 2. Independent TeamCode Text Watcher (watches any foreground app screen)
        val teamCfg = prefs.teamCodeConfig
        if (teamCfg.enabled && teamCfg.waitingActive) {
            val now = System.currentTimeMillis()
            val elapsed = now - lastTeamCodeScanMillis
            if (evt.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && elapsed < TEAM_SCAN_COOLDOWN_MS) {
                if (!hasPendingTeamCodeScan) {
                    hasPendingTeamCodeScan = true
                    mainHandler.postDelayed(pendingTeamCodeScanRunnable, (TEAM_SCAN_COOLDOWN_MS - elapsed).coerceAtLeast(1L))
                }
            } else {
                mainHandler.removeCallbacks(pendingTeamCodeScanRunnable)
                hasPendingTeamCodeScan = false
                performTeamCodeScreenScan()
            }
        }
    }

    private fun performScreenScan(pkg: String) {
        val sourceApp = SourceApp.fromPackageName(pkg) ?: return
        val app = applicationContext as? MyCodeApp ?: return
        val container = app.container
        val prefs = container.preferencesRepository.currentFast()
        if (!prefs.hasValidAccess() || !prefs.monitoringActive || !prefs.isAppEnabled(sourceApp)) return

        val mode = prefs.activeCaseMode
        lastContentScanMillis = System.currentTimeMillis()

        val nodeTexts = collectVisibleNodeTexts(
            filter = { hasCandidateChars(it, mode) },
            region = mainTextRegion(prefs)
        )
        if (nodeTexts.isEmpty()) return

        val nodesHash = (nodeTexts.hashCode() * 31) + mode.ordinal
        if (nodesHash == lastScannedNodesHash) return
        lastScannedNodesHash = nodesHash

        container.captureEngine.processScreenNodes(
            packageName = pkg,
            senderTitle = "${sourceApp.displayName} screen",
            nodeTexts = nodeTexts
        )
    }

    private fun performTeamCodeScreenScan() {
        val app = applicationContext as? MyCodeApp ?: return
        val prefs = app.container.preferencesRepository.currentFast()
        val cfg = prefs.teamCodeConfig
        if (!prefs.hasValidAccess() || !cfg.enabled || !cfg.waitingActive) return

        lastTeamCodeScanMillis = System.currentTimeMillis()
        val nodeTexts = collectVisibleNodeTexts(
            filter = { hasTeamCandidateDigits(it) },
            region = cfg.watchRegion
        )
        if (nodeTexts.isEmpty()) return

        val nodesHash = nodeTexts.hashCode()
        if (nodesHash == lastTeamCodeNodesHash) return
        lastTeamCodeNodesHash = nodesHash

        val extracted = LinkedHashSet<String>()
        for (seg in nodeTexts) {
            extracted.addAll(CodeExtractor.extractTeamCodes(seg))
        }
        if (extracted.isNotEmpty()) {
            app.container.captureEngine.processTeamCodeCandidates(
                rawCodes = extracted.toList(),
                fromOcr = false
            )
        }
    }

    /**
     * Dispatches TeamCode automated tap gesture at Coord #1 and then optional Coord #2 after [delayMs].
     */
    private fun dispatchTapSequence(
        coord1: ScreenCoord,
        coord2: ScreenCoord?,
        delayMs: Long,
        onDone: (Boolean) -> Unit
    ) {
        val firstPath = Path().apply { moveTo(coord1.x, coord1.y) }
        val firstStroke = GestureDescription.StrokeDescription(firstPath, 0L, 40L)
        val firstGesture = GestureDescription.Builder().addStroke(firstStroke).build()

        val dispatched = dispatchGesture(
            firstGesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (coord2 == null) {
                        onDone(true)
                        return
                    }
                    mainHandler.postDelayed({
                        val secondPath = Path().apply { moveTo(coord2.x, coord2.y) }
                        val secondStroke = GestureDescription.StrokeDescription(secondPath, 0L, 40L)
                        val secondGesture = GestureDescription.Builder().addStroke(secondStroke).build()
                        val ok2 = dispatchGesture(
                            secondGesture,
                            object : GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    onDone(true)
                                }

                                override fun onCancelled(gestureDescription: GestureDescription?) {
                                    onDone(false)
                                }
                            },
                            null
                        )
                        if (!ok2) onDone(false)
                    }, delayMs.coerceIn(30L, 3000L))
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            },
            null
        )
        if (!dispatched) {
            onDone(false)
        }
    }

    private fun tryAutoRedeemInExternalBrowser(code: String, initialMode: AppCaseMode) {
        val mode = if (initialMode == AppCaseMode.BOTH) {
            CodeExtractor.classifyCodeTargetMode(code) ?: AppCaseMode.MYCODE_G7F
        } else {
            initialMode
        }

        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg !in EXTERNAL_BROWSER_PACKAGES) return

        val allNodes = ArrayList<AccessibilityNodeInfo>(160)
        collectAllNodes(root, allNodes, depth = 0)

        val isRedeemPage = allNodes.any { node ->
            val t = node.text?.toString()?.lowercase().orEmpty()
            val d = node.contentDescription?.toString()?.lowercase().orEmpty()
            when (mode) {
                AppCaseMode.MYCODE_G7F -> {
                    t.contains("shop2game") || d.contains("shop2game") ||
                        t.contains("garena") || t.contains("redeem") || t.contains("confirmer")
                }
                AppCaseMode.GARENA_CODE, AppCaseMode.BOTH -> {
                    t.contains("garena") || d.contains("garena") ||
                        t.contains("reward.ff") || t.contains("redeem") || t.contains("confirmer")
                }
            }
        }
        if (!isRedeemPage) return

        val editableInputs = allNodes.filter { node ->
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val isAddressBar = viewId.contains("url_bar") || viewId.contains("omnibox") || viewId.contains("search")
            node.isEditable && !isAddressBar
        }
        if (editableInputs.isEmpty()) return

        if (mode == AppCaseMode.GARENA_CODE && editableInputs.size >= 3 && code.length == 12) {
            val parts = listOf(code.substring(0, 4), code.substring(4, 8), code.substring(8, 12))
            for (idx in 0 until 3) {
                val box = editableInputs[idx]
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, parts[idx])
                }
                box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                if (!box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    box.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                }
                box.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
            }
        } else {
            val inputNode = editableInputs.firstOrNull { node ->
                val hint = node.hintText?.toString()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                hint.contains("code") || hint.contains("redeem") ||
                    desc.contains("code") || desc.contains("redeem") ||
                    node.className?.toString()?.contains("EditText", ignoreCase = true) == true
            } ?: editableInputs.first()

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
            }
            inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                inputNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
            inputNode.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
        }

        val nonInteractiveNode = allNodes.firstOrNull { node ->
            val cls = node.className?.toString()?.lowercase().orEmpty()
            !node.isEditable && !cls.contains("button") &&
                node.isVisibleToUser &&
                node.text?.toString()?.isNotBlank() == true &&
                !node.text.toString().contains("confirm", ignoreCase = true)
        }
        nonInteractiveNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        fun findClickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            var current: AccessibilityNodeInfo? = node
            for (hop in 0..3) {
                if (current == null) break
                if (current.isClickable && current.isEnabled) return current
                current = current.parent
            }
            return null
        }

        fun tryClickConfirm(retriesLeft: Int) {
            val refreshedRoot = rootInActiveWindow ?: return
            val refreshedNodes = ArrayList<AccessibilityNodeInfo>(200)
            collectAllNodes(refreshedRoot, refreshedNodes, depth = 0)
            val confirmCandidate = refreshedNodes.firstOrNull { node ->
                if (!node.isVisibleToUser) return@firstOrNull false
                val text = (node.text ?: node.contentDescription)?.toString()?.trim()?.lowercase().orEmpty()
                val isLabel = text == "confirm" || text == "confirmer" || text == "تأكيد" ||
                    ((text.contains("confirm") || text.contains("confirmer")) && text.length <= 24)
                isLabel && findClickableTarget(node) != null
            }
            val clickable = confirmCandidate?.let { findClickableTarget(it) }
            if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                (applicationContext as? MyCodeApp)?.container?.captureEngine?.notifyConfirmed()
            } else if (retriesLeft > 0) {
                val delayMs = when (retriesLeft) {
                    4 -> 40L
                    3 -> 70L
                    2 -> 110L
                    else -> 160L
                }
                mainHandler.postDelayed({ tryClickConfirm(retriesLeft - 1) }, delayMs)
            }
        }

        mainHandler.postDelayed({ tryClickConfirm(retriesLeft = 4) }, 30L)
    }

    private fun triggerInstantScreenOcr() {
        val app = applicationContext as? MyCodeApp ?: return
        val prefs = app.container.preferencesRepository.currentFast()
        if (!prefs.hasValidAccess()) return
        val mode = prefs.activeCaseMode
        val ocrRegion = mainOcrRegion(prefs)

        captureScreenshotBitmap { swBitmap ->
            if (swBitmap == null) {
                fallbackWindowOcr(mode, ocrRegion, manual = true)
                return@captureScreenshotBitmap
            }
            ScreenOcrProcessor.extractCodesFromBitmap(
                sourceBitmap = swBitmap,
                mode = mode,
                region = ocrRegion,
                recycleSource = true
            ) { ocrCodes ->
                if (ocrCodes.isNotEmpty()) {
                    app.container.captureEngine.submitManualOcrCodes(ocrCodes, mode)
                } else {
                    fallbackWindowOcr(mode, ocrRegion, manual = true)
                }
            }
        }
    }

    private fun triggerContinuousMainOcr() {
        val app = applicationContext as? MyCodeApp ?: return
        val prefs = app.container.preferencesRepository.currentFast()
        if (!prefs.hasValidAccess() || !prefs.continuousOcrActive) return
        val mode = prefs.activeCaseMode
        val ocrRegion = mainOcrRegion(prefs)

        captureScreenshotBitmap { swBitmap ->
            if (swBitmap == null) {
                fallbackWindowOcr(mode, ocrRegion, manual = false)
                return@captureScreenshotBitmap
            }
            ScreenOcrProcessor.extractCodesFromBitmap(
                sourceBitmap = swBitmap,
                mode = mode,
                region = ocrRegion,
                recycleSource = true
            ) { ocrCodes ->
                if (ocrCodes.isNotEmpty()) {
                    app.container.captureEngine.submitContinuousOcrCodes(ocrCodes, mode)
                }
            }
        }
    }

    private fun triggerContinuousTeamCodeOcr() {
        val app = applicationContext as? MyCodeApp ?: return
        val prefs = app.container.preferencesRepository.currentFast()
        val cfg = prefs.teamCodeConfig
        if (!prefs.hasValidAccess() || !cfg.enabled || !cfg.continuousOcrActive) return
        val region = cfg.watchRegion

        captureScreenshotBitmap { swBitmap ->
            if (swBitmap == null) {
                val windowCodes = extractCurrentTeamCodes(region)
                if (windowCodes.isNotEmpty()) {
                    app.container.captureEngine.processTeamCodeCandidates(windowCodes, fromOcr = true)
                }
                return@captureScreenshotBitmap
            }
            ScreenOcrProcessor.extractTeamCodesFromBitmap(
                sourceBitmap = swBitmap,
                region = region,
                recycleSource = true
            ) { codes ->
                if (codes.isNotEmpty()) {
                    app.container.captureEngine.processTeamCodeCandidates(codes, fromOcr = true)
                }
            }
        }
    }

    private fun captureScreenshotBitmap(onBitmap: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onBitmap(null)
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                ocrExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val swBitmap = try {
                            val hwBuffer = screenshot.hardwareBuffer
                            val colorSpace = screenshot.colorSpace
                            val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                            hwBuffer.close()
                            val copy = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap?.recycle()
                            copy
                        } catch (_: Throwable) {
                            null
                        }
                        onBitmap(swBitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        onBitmap(null)
                    }
                }
            )
        } catch (_: Throwable) {
            onBitmap(null)
        }
    }

    private fun fallbackWindowOcr(mode: AppCaseMode, region: NormalizedRegion?, manual: Boolean) {
        val found = LinkedHashSet<String>()
        val windowList = try {
            windows
        } catch (_: Exception) {
            null
        }
        val regionRect = region?.let {
            val dm = resources.displayMetrics
            it.toPixelRect(dm.widthPixels, dm.heightPixels)
        }
        if (!windowList.isNullOrEmpty()) {
            for (window in windowList) {
                val root = try { window.root } catch (_: Exception) { null } ?: continue
                val segments = ArrayList<String>(12)
                traverseTextNodes(
                    node = root,
                    out = segments,
                    filter = { hasCandidateChars(it, mode) },
                    regionRect = regionRect,
                    depth = 0,
                    visitedCount = intArrayOf(0)
                )
                for (seg in segments) {
                    found.addAll(CodeExtractor.extractCodes(seg, mode))
                }
            }
        } else {
            found.addAll(extractCurrentWindowCodes(mode, region))
        }

        if (found.isNotEmpty()) {
            val engine = (applicationContext as? MyCodeApp)?.container?.captureEngine ?: return
            if (manual) {
                engine.submitManualOcrCodes(found.toList(), mode)
            } else {
                engine.submitContinuousOcrCodes(found.toList(), mode)
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        hasPendingScan = false
        hasPendingTeamCodeScan = false
        val app = applicationContext as? MyCodeApp
        app?.container?.captureEngine?.apply {
            registerScreenBaselineProvider(null)
            registerTeamCodeBaselineProvider(null)
            registerExternalBrowserAutoRedeemHandler(null)
            registerScreenOcrHandler(null)
            registerContinuousMainOcrHandler(null)
            registerContinuousTeamCodeOcrHandler(null)
            registerTeamCodeGestureHandler(null)
        }
        super.onDestroy()
    }

    private fun mainTextRegion(prefs: MonitorPreferences): NormalizedRegion? {
        val region = prefs.mainWatchRegion ?: return null
        return if (region.watcherKind == RegionWatcherKind.BOTH || region.watcherKind == RegionWatcherKind.TEXT_ONLY) {
            region
        } else {
            null
        }
    }

    private fun mainOcrRegion(prefs: MonitorPreferences): NormalizedRegion? {
        val region = prefs.mainWatchRegion ?: return null
        return if (region.watcherKind == RegionWatcherKind.BOTH || region.watcherKind == RegionWatcherKind.OCR_ONLY) {
            region
        } else {
            null
        }
    }

    private fun extractCurrentWindowCodes(mode: AppCaseMode, region: NormalizedRegion?): List<String> {
        val nodeTexts = collectVisibleNodeTexts(
            filter = { hasCandidateChars(it, mode) },
            region = region
        )
        if (nodeTexts.isEmpty()) return emptyList()
        val found = LinkedHashSet<String>()
        for (segment in nodeTexts) {
            found.addAll(CodeExtractor.extractCodes(segment, mode))
        }
        return found.toList()
    }

    private fun extractCurrentTeamCodes(region: NormalizedRegion?): List<String> {
        val nodeTexts = collectVisibleNodeTexts(
            filter = { hasTeamCandidateDigits(it) },
            region = region
        )
        if (nodeTexts.isEmpty()) return emptyList()
        val found = LinkedHashSet<String>()
        for (segment in nodeTexts) {
            found.addAll(CodeExtractor.extractTeamCodes(segment))
        }
        return found.toList()
    }

    private fun collectVisibleNodeTexts(
        filter: (CharSequence) -> Boolean,
        region: NormalizedRegion?
    ): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val regionRect = region?.let {
            val dm = resources.displayMetrics
            it.toPixelRect(dm.widthPixels, dm.heightPixels)
        }
        val segments = ArrayList<String>(12)
        traverseTextNodes(root, segments, filter, regionRect, depth = 0, visitedCount = intArrayOf(0))
        return segments
    }

    private fun traverseTextNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        filter: (CharSequence) -> Boolean,
        regionRect: Rect?,
        depth: Int,
        visitedCount: IntArray
    ) {
        if (depth > MAX_TREE_DEPTH || visitedCount[0] >= MAX_NODES_PER_SCAN) return
        visitedCount[0]++

        try {
            if (depth >= 3 && !node.isVisibleToUser) {
                return
            }

            if (regionRect != null) {
                val nodeBounds = Rect()
                node.getBoundsInScreen(nodeBounds)
                if (!nodeBounds.isEmpty && !Rect.intersects(regionRect, nodeBounds)) {
                    return
                }
            }

            if (!node.isEditable) {
                val rawText = node.text
                if (rawText != null && filter(rawText)) {
                    out.add(rawText.toString().trim())
                } else {
                    val rawDesc = node.contentDescription
                    if (rawDesc != null && filter(rawDesc)) {
                        out.add(rawDesc.toString().trim())
                    }
                }
            }

            val childCount = node.childCount
            for (i in childCount - 1 downTo 0) {
                if (visitedCount[0] >= MAX_NODES_PER_SCAN) break
                val child = node.getChild(i) ?: continue
                traverseTextNodes(child, out, filter, regionRect, depth + 1, visitedCount)
            }
        } catch (_: Throwable) {
        }
    }

    private fun hasTeamCandidateDigits(cs: CharSequence): Boolean {
        if (cs.length < 7) return false
        var digits = 0
        for (i in 0 until cs.length) {
            if (cs[i] in '0'..'9') {
                digits++
                if (digits >= 7) return true
            }
        }
        return false
    }

    private fun hasCandidateChars(cs: CharSequence, mode: AppCaseMode): Boolean {
        return when (mode) {
            AppCaseMode.MYCODE_G7F -> hasNumericCandidate(cs)
            AppCaseMode.GARENA_CODE -> hasGarenaCandidate(cs)
            AppCaseMode.BOTH -> hasNumericCandidate(cs) || hasGarenaCandidate(cs)
        }
    }

    private fun hasNumericCandidate(cs: CharSequence): Boolean {
        if (cs.length < 15) return false
        var digits = 0
        for (i in 0 until cs.length) {
            if (cs[i] in '0'..'9') {
                digits++
                if (digits >= 15) return true
            }
        }
        return false
    }

    private fun hasGarenaCandidate(cs: CharSequence): Boolean {
        if (cs.length < 12) return false
        var upper = 0
        var digits = 0
        for (i in 0 until cs.length) {
            val ch = cs[i]
            if (ch in 'A'..'Z') {
                upper++
            } else if (ch in '0'..'9') {
                digits++
            }
            if (upper > 0 && digits > 0 && upper + digits >= 12) return true
        }
        return false
    }

    private fun collectAllNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (depth > MAX_TREE_DEPTH || out.size >= MAX_NODES_PER_SCAN) return
        out.add(node)
        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= MAX_NODES_PER_SCAN) break
            val child = node.getChild(i) ?: continue
            collectAllNodes(child, out, depth + 1)
        }
    }

    companion object {
        private const val CONTENT_SCAN_COOLDOWN_MS = 18L
        private const val TEAM_SCAN_COOLDOWN_MS = 25L
        private const val MAX_TREE_DEPTH = 32
        private const val MAX_NODES_PER_SCAN = 1500

        private val EXTERNAL_BROWSER_PACKAGES = setOf(
            "com.android.chrome",
            "com.lemurbrowser.exts",
            "com.brave.browser",
            "com.microsoft.emmx",
            "org.mozilla.firefox",
            "com.sec.android.app.sbrowser",
            "com.opera.browser"
        )
    }
}
