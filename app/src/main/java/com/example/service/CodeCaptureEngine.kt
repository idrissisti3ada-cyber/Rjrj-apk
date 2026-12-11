package com.example.service

import android.content.Context
import com.example.data.preferences.PreferencesRepository
import com.example.domain.AppCaseMode
import com.example.domain.CodeExtractor
import com.example.domain.PageDistributionPlanner
import com.example.domain.ScreenCoord
import com.example.domain.SourceApp
import com.example.util.ClipboardHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

data class CapturedCodeEvent(
    val codes: List<String>,
    val clipboardText: String,
    val sourceApp: SourceApp,
    val caseMode: AppCaseMode,
    val senderTitle: String,
    val timestampMillis: Long
)

class CodeCaptureEngine(
    private val appContext: Context,
    private val preferencesRepository: PreferencesRepository
) {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _capturedEvents = MutableSharedFlow<CapturedCodeEvent>(extraBufferCapacity = 64)
    val capturedEvents: SharedFlow<CapturedCodeEvent> = _capturedEvents.asSharedFlow()

    private val _confirmedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    val confirmedEvents: SharedFlow<Unit> = _confirmedEvents.asSharedFlow()

    private val _teamCodeTriggeredEvents = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val teamCodeTriggeredEvents: SharedFlow<String> = _teamCodeTriggeredEvents.asSharedFlow()

    private val pendingClipboardCode = AtomicReference<String?>(null)
    private val baselineIgnoredKeys = ConcurrentHashMap.newKeySet<String>()
    private val recentCapturedTimestamps = ConcurrentHashMap<String, Long>()

    private val teamCodeBaselineKeys = ConcurrentHashMap.newKeySet<String>()
    private val teamCodeRecentTimestamps = ConcurrentHashMap<String, Long>()

    @Volatile
    private var screenBaselineProvider: ((AppCaseMode) -> List<String>)? = null

    @Volatile
    private var teamCodeBaselineProvider: (() -> List<String>)? = null

    @Volatile
    private var notificationBaselineProvider: ((AppCaseMode) -> List<String>)? = null

    @Volatile
    private var externalBrowserAutoRedeemHandler: ((String, AppCaseMode) -> Unit)? = null

    @Volatile
    private var screenOcrHandler: (() -> Unit)? = null

    @Volatile
    private var continuousMainOcrHandler: (() -> Unit)? = null

    @Volatile
    private var continuousTeamCodeOcrHandler: (() -> Unit)? = null

    @Volatile
    private var teamCodeGestureHandler: ((ScreenCoord, ScreenCoord?, Long, (Boolean) -> Unit) -> Unit)? = null

    @Volatile
    private var floatingBrowserFocusReleaser: (() -> Unit)? = null

    fun registerScreenBaselineProvider(provider: ((AppCaseMode) -> List<String>)?) {
        screenBaselineProvider = provider
    }

    fun registerTeamCodeBaselineProvider(provider: (() -> List<String>)?) {
        teamCodeBaselineProvider = provider
    }

    fun registerNotificationBaselineProvider(provider: ((AppCaseMode) -> List<String>)?) {
        notificationBaselineProvider = provider
    }

    fun registerExternalBrowserAutoRedeemHandler(handler: ((String, AppCaseMode) -> Unit)?) {
        externalBrowserAutoRedeemHandler = handler
    }

    fun registerScreenOcrHandler(handler: (() -> Unit)?) {
        screenOcrHandler = handler
    }

    fun registerContinuousMainOcrHandler(handler: (() -> Unit)?) {
        continuousMainOcrHandler = handler
    }

    fun registerContinuousTeamCodeOcrHandler(handler: (() -> Unit)?) {
        continuousTeamCodeOcrHandler = handler
    }

    fun registerTeamCodeGestureHandler(handler: ((ScreenCoord, ScreenCoord?, Long, (Boolean) -> Unit) -> Unit)?) {
        teamCodeGestureHandler = handler
    }

    fun registerFloatingBrowserFocusReleaser(releaser: (() -> Unit)?) {
        floatingBrowserFocusReleaser = releaser
    }

    fun releaseFloatingBrowserFocus() {
        runCatching { floatingBrowserFocusReleaser?.invoke() }
    }

    fun requestInstantScreenOcr(): Boolean {
        val handler = screenOcrHandler ?: return false
        handler.invoke()
        return true
    }

    fun requestContinuousMainOcrScan(): Boolean {
        val handler = continuousMainOcrHandler ?: return false
        handler.invoke()
        return true
    }

    fun requestContinuousTeamCodeOcrScan(): Boolean {
        val handler = continuousTeamCodeOcrHandler ?: return false
        handler.invoke()
        return true
    }

    fun testTeamCodeGesture(): Boolean {
        val cfg = preferencesRepository.currentFast().teamCodeConfig
        val c1 = cfg.coord1 ?: return false
        val handler = teamCodeGestureHandler ?: return false
        handler.invoke(c1, cfg.coord2, cfg.tapDelayMs) {}
        return true
    }

    fun notifyConfirmed() {
        _confirmedEvents.tryEmit(Unit)
    }

    /**
     * Snapshots codes already visible on screen or in active notifications when the user
     * starts/resumes monitoring, turns on Continuous OCR Watcher, or switches modes.
     */
    fun activateWaitingSession(modeOverride: AppCaseMode? = null) {
        val mode = modeOverride ?: preferencesRepository.currentFast().activeCaseMode
        baselineIgnoredKeys.clear()
        recentCapturedTimestamps.clear()
        runCatching {
            screenBaselineProvider?.invoke(mode)?.forEach { baselineIgnoredKeys.add(keyFor(mode, it)) }
        }
        runCatching {
            notificationBaselineProvider?.invoke(mode)?.forEach { baselineIgnoredKeys.add(keyFor(mode, it)) }
        }
    }

    fun activateContinuousOcrSession() {
        val mode = preferencesRepository.currentFast().activeCaseMode
        baselineIgnoredKeys.clear()
        recentCapturedTimestamps.clear()
        runCatching {
            screenBaselineProvider?.invoke(mode)?.forEach { baselineIgnoredKeys.add(keyFor(mode, it)) }
        }
    }

    fun activateTeamCodeWaitingSession() {
        teamCodeBaselineKeys.clear()
        teamCodeRecentTimestamps.clear()
        runCatching {
            teamCodeBaselineProvider?.invoke()?.forEach { teamCodeBaselineKeys.add(it) }
        }
    }

    fun processIncomingNotification(
        packageName: String,
        senderTitle: String,
        combinedText: String
    ) {
        processScreenNodes(
            packageName = packageName,
            senderTitle = senderTitle,
            nodeTexts = listOf(combinedText)
        )
    }

    fun processScreenNodes(
        packageName: String,
        senderTitle: String,
        nodeTexts: List<String>
    ) {
        val sourceApp = SourceApp.fromPackageName(packageName) ?: return
        if (nodeTexts.isEmpty()) return

        val prefs = preferencesRepository.currentFast()
        if (!prefs.hasValidAccess() || !prefs.monitoringActive || !prefs.isAppEnabled(sourceApp)) {
            return
        }
        val mode = prefs.activeCaseMode

        val extracted = LinkedHashSet<String>()
        for (segment in nodeTexts) {
            if (segment.isNotBlank()) {
                extracted.addAll(CodeExtractor.extractCodes(segment, mode))
            }
        }
        if (extracted.isEmpty()) return

        dispatchFilteredMainCodes(
            candidates = extracted.toList(),
            mode = mode,
            sourceApp = sourceApp,
            senderTitle = senderTitle
        )
    }

    /**
     * Continuous OCR Watcher: waits for NEW codes (respecting baseline + 5s duplicate cooldown)
     * inside the selected area (or full screen).
     */
    fun submitContinuousOcrCodes(
        rawCodes: List<String>,
        mode: AppCaseMode = preferencesRepository.currentFast().activeCaseMode
    ) {
        if (rawCodes.isEmpty()) return
        val prefs = preferencesRepository.currentFast()
        if (!prefs.hasValidAccess() || !prefs.continuousOcrActive) return

        dispatchFilteredMainCodes(
            candidates = rawCodes.distinct(),
            mode = mode,
            sourceApp = SourceApp.OCR,
            senderTitle = "OCR Watcher"
        )
    }

    /**
     * Double-tap Instant Screen OCR: immediately copies & distributes without blocking
     * on baseline-ignored lists or cooldown deduplication.
     */
    fun submitManualOcrCodes(
        rawCodes: List<String>,
        mode: AppCaseMode = preferencesRepository.currentFast().activeCaseMode
    ) {
        if (rawCodes.isEmpty()) return
        val prefs = preferencesRepository.currentFast()
        val nowMillis = System.currentTimeMillis()
        if (!prefs.hasValidAccess(nowMillis)) return

        val orderedCodes = PageDistributionPlanner.reorderCodes(
            codes = rawCodes.distinct(),
            customOrder = prefs.customCodeOrder
        )
        val clipboardPayload = orderedCodes.joinToString(separator = "\n")

        for (code in orderedCodes) {
            val key = keyFor(mode, code)
            baselineIgnoredKeys.remove(key)
            recentCapturedTimestamps[key] = nowMillis
        }
        pendingClipboardCode.set(clipboardPayload)

        _capturedEvents.tryEmit(
            CapturedCodeEvent(
                codes = orderedCodes,
                clipboardText = clipboardPayload,
                sourceApp = SourceApp.OCR,
                caseMode = mode,
                senderTitle = "Screen OCR",
                timestampMillis = nowMillis
            )
        )

        if (prefs.autoRedeemShop2Game) {
            val firstCode = orderedCodes.first()
            val resolvedMode = if (mode == AppCaseMode.BOTH) {
                CodeExtractor.classifyCodeTargetMode(firstCode) ?: AppCaseMode.MYCODE_G7F
            } else {
                mode
            }
            externalBrowserAutoRedeemHandler?.invoke(firstCode, resolvedMode)
        }

        ioScope.launch {
            ClipboardHelper.triggerFeedback(
                context = appContext,
                vibrate = prefs.vibrateOnCopy,
                sound = prefs.soundOnCopy
            )
        }
    }

    private fun dispatchFilteredMainCodes(
        candidates: List<String>,
        mode: AppCaseMode,
        sourceApp: SourceApp,
        senderTitle: String
    ) {
        val prefs = preferencesRepository.currentFast()
        val nowMillis = System.currentTimeMillis()
        pruneExpiredRecentCodes(recentCapturedTimestamps, nowMillis)

        val newlyCaptured = ArrayList<String>(candidates.size)
        for (code in candidates) {
            val key = keyFor(mode, code)
            if (baselineIgnoredKeys.contains(key)) {
                continue
            }
            val lastSeen = recentCapturedTimestamps[key]
            if (lastSeen == null || (nowMillis - lastSeen) >= DUPLICATE_COOLDOWN_MS) {
                recentCapturedTimestamps[key] = nowMillis
                newlyCaptured.add(code)
            }
        }

        if (newlyCaptured.isEmpty()) return

        val orderedCodes = PageDistributionPlanner.reorderCodes(
            codes = newlyCaptured,
            customOrder = prefs.customCodeOrder
        )
        val clipboardPayload = orderedCodes.joinToString(separator = "\n")
        pendingClipboardCode.set(clipboardPayload)

        _capturedEvents.tryEmit(
            CapturedCodeEvent(
                codes = orderedCodes,
                clipboardText = clipboardPayload,
                sourceApp = sourceApp,
                caseMode = mode,
                senderTitle = senderTitle,
                timestampMillis = nowMillis
            )
        )

        if (prefs.autoRedeemShop2Game) {
            val firstCode = orderedCodes.first()
            val resolvedMode = if (mode == AppCaseMode.BOTH) {
                CodeExtractor.classifyCodeTargetMode(firstCode) ?: AppCaseMode.MYCODE_G7F
            } else {
                mode
            }
            externalBrowserAutoRedeemHandler?.invoke(firstCode, resolvedMode)
        }

        ioScope.launch {
            ClipboardHelper.triggerFeedback(
                context = appContext,
                vibrate = prefs.vibrateOnCopy,
                sound = prefs.soundOnCopy
            )
        }
    }

    /**
     * Independent TeamCode pipeline: completely decoupled from Shop2Game/Garena notification rules.
     * Detects newly arriving 7-digit codes (dots already stripped), copies, and clicks saved coordinates #1 & #2.
     */
    fun processTeamCodeCandidates(
        rawCodes: List<String>,
        fromOcr: Boolean
    ) {
        if (rawCodes.isEmpty()) return
        val prefs = preferencesRepository.currentFast()
        val cfg = prefs.teamCodeConfig
        val nowMillis = System.currentTimeMillis()
        if (!prefs.hasValidAccess(nowMillis) || !cfg.enabled) return
        if (fromOcr && !cfg.continuousOcrActive) return
        if (!fromOcr && !cfg.waitingActive) return

        pruneExpiredRecentCodes(teamCodeRecentTimestamps, nowMillis)

        var selectedCode: String? = null
        for (code in rawCodes) {
            if (!CodeExtractor.isValidTeamCode(code)) continue
            if (teamCodeBaselineKeys.contains(code)) continue
            val lastSeen = teamCodeRecentTimestamps[code]
            if (lastSeen == null || (nowMillis - lastSeen) >= DUPLICATE_COOLDOWN_MS) {
                teamCodeRecentTimestamps[code] = nowMillis
                selectedCode = code
                break
            }
        }
        val codeToProcess = selectedCode ?: return

        pendingClipboardCode.set(codeToProcess)
        ClipboardHelper.copyToClipboard(appContext, codeToProcess)
        _teamCodeTriggeredEvents.tryEmit(codeToProcess)

        val c1 = cfg.coord1
        if (c1 != null) {
            teamCodeGestureHandler?.invoke(c1, cfg.coord2, cfg.tapDelayMs) {}
        }

        ioScope.launch {
            ClipboardHelper.triggerFeedback(
                context = appContext,
                vibrate = prefs.vibrateOnCopy,
                sound = prefs.soundOnCopy
            )
        }
    }

    private fun pruneExpiredRecentCodes(map: ConcurrentHashMap<String, Long>, nowMillis: Long) {
        if (map.size < 24) return
        val iterator = map.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMillis - entry.value >= DUPLICATE_COOLDOWN_MS) {
                iterator.remove()
            }
        }
        if (map.size > 128) {
            map.clear()
        }
    }

    fun consumePendingClipboardCode(): String? {
        return pendingClipboardCode.getAndSet(null)
    }

    fun peekPendingClipboardCode(): String? = pendingClipboardCode.get()

    private fun keyFor(mode: AppCaseMode, code: String): String = "${mode.id}:$code"

    companion object {
        private const val DUPLICATE_COOLDOWN_MS = 5_000L
    }
}
