package com.mistygomoku.auto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.app.PendingIntent
import android.os.SystemClock
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private data class PendingMove(val positionKey: String, val column: Int, val row: Int)
private data class ClickAttempt(
    val positionKey: String,
    val column: Int,
    val row: Int,
    val attemptCount: Int,
    val attemptedAt: Long,
)

class GomokuAccessibilityService : AccessibilityService() {
    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var searchExecutor: ExecutorService
    private lateinit var screenshotWatchdog: ScheduledExecutorService
    private val screenshotInFlight = AtomicBoolean(false)
    private val screenshotRequestId = AtomicLong(0L)
    private val searchInFlight = AtomicBoolean(false)
    private val lastSnapshot = AtomicReference<BoardSnapshot?>(null)
    private val pendingMove = AtomicReference<PendingMove?>(null)
    private val clickAttempt = AtomicReference<ClickAttempt?>(null)
    private var stableCount = 0
    private var boardReady = false
    private var engineReady = false
    private var lastAttemptKey: String? = null
    private var lastScreenPositionKey: String? = null
    private var lastScreenPositionChange = 0L
    private var lastScreenshotRequest = 0L
    private var lastForegroundPackage: String? = null
    private var lastNotificationStatus: String? = null
    private var notificationManager: NotificationManager? = null
    private var webEngine: WebEngine? = null
    private lateinit var playerColorRecognizer: PlayerColorRecognizer
    @Volatile private var playerStone: Int? = null
    private var lastDiagnosticState: String? = null
    private var lastPlayerColorDiagnostic: String? = null
    private var gridRecognized: Boolean? = null
    private var lastScreenshotGate: String? = null
    private var lastScreenshotHeartbeat = 0L
    private var lastScreenshotRequestDiagnostic = 0L
    private var lastScreenshotSuccessDiagnostic = 0L
    private var lastBoardSeenAt = 0L
    private var lastSearchGate: String? = null

    private val screenshotLoop = object : Runnable {
        override fun run() {
            requestScreenshot()
            worker.postDelayed(this, SCREENSHOT_INTERVAL_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        workerThread = HandlerThread("gomoku-screen-reader").apply { start() }
        worker = Handler(workerThread.looper)
        searchExecutor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "gomoku-search").apply { isDaemon = true }
        }
        screenshotWatchdog = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "gomoku-screenshot-watchdog").apply { isDaemon = true }
        }
        notificationManager = getSystemService(NotificationManager::class.java)
        playerColorRecognizer = PlayerColorRecognizer()
        createNotificationChannel()
        appendDiagnostic("辅助服务已连接，自动运行=${isAutoEnabled()}")
        publishNotification("等待游戏棋盘")

        Thread({
            try {
                val engine = WebEngine(this)
                webEngine = engine
                engineReady = engine.initialize()
                worker.post {
                    if (engineReady) {
                        appendDiagnostic("网页 Rapfi 引擎已启动：${engine.selectedBuild}")
                    } else {
                        appendDiagnostic("网页 Rapfi 引擎启动失败")
                    }
                    publishNotification(if (engineReady) "等待欢乐五子棋局面" else "引擎启动失败")
                }
            } catch (error: Exception) {
                android.util.Log.e(TAG, "Unable to initialize the web engine", error)
                worker.post {
                    appendDiagnostic("网页 Rapfi 引擎异常：${error.javaClass.simpleName}: ${error.message}")
                    publishNotification("引擎启动失败")
                }
            }
        }, "gomoku-engine-startup").apply { isDaemon = true; start() }

        worker.post(screenshotLoop)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString()
        if (packageName != null && event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (packageName != lastForegroundPackage) {
                lastForegroundPackage = packageName
                appendDiagnostic("窗口切换=$packageName")
            }
        }
        if (::worker.isInitialized && event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            worker.removeCallbacks(screenshotLoop)
            worker.post(screenshotLoop)
        }
    }

    override fun onInterrupt() {
        appendDiagnostic("系统调用无障碍服务中断回调")
        abandonCurrentSearch()
        if (::worker.isInitialized && isAutoEnabled()) {
            worker.removeCallbacks(screenshotLoop)
            worker.postDelayed(screenshotLoop, SCREENSHOT_INTERVAL_MS)
        }
    }

    override fun onDestroy() {
        if (::worker.isInitialized) {
            worker.removeCallbacksAndMessages(null)
            workerThread.quitSafely()
        }
        if (::searchExecutor.isInitialized) searchExecutor.shutdownNow()
        if (::screenshotWatchdog.isInitialized) screenshotWatchdog.shutdownNow()
        if (::playerColorRecognizer.isInitialized) playerColorRecognizer.close()
        webEngine?.close()
        webEngine = null
        notificationManager?.cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    private fun requestScreenshot(force: Boolean = false) {
        val autoEnabled = isAutoEnabled()
        val activePackage = activeWindowPackage()
        val gate = when {
            !autoEnabled -> "自动开关关闭"
            screenshotInFlight.get() -> "上一帧截图仍处理中"
            activePackage == packageName -> "助手前台，仍尝试截图"
            else -> "可截图"
        }
        val now = SystemClock.elapsedRealtime()
        if (gate != lastScreenshotGate || now - lastScreenshotHeartbeat >= SCREENSHOT_HEARTBEAT_MS) {
            lastScreenshotGate = gate
            lastScreenshotHeartbeat = now
            appendDiagnostic("截图状态=$gate，事件窗口=${lastForegroundPackage ?: "无"}")
        }
        if (!autoEnabled || screenshotInFlight.get()) return
        if (!force && now - lastScreenshotRequest < SCREENSHOT_INTERVAL_MS - 100) return
        lastScreenshotRequest = now
        val requestId = screenshotRequestId.incrementAndGet()
        screenshotInFlight.set(true)
        appendDiagnostic("开始系统截图请求，编号=$requestId，前台=$activePackage")
        screenshotWatchdog.schedule({
            if (screenshotInFlight.get() && screenshotRequestId.get() == requestId) {
                screenshotInFlight.set(false)
                appendDiagnostic("系统截图回调超时，释放状态并重试")
                worker.post { requestScreenshot(force = true) }
            }
        }, SCREENSHOT_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (now - lastScreenshotRequestDiagnostic >= SCREENSHOT_HEARTBEAT_MS) {
            lastScreenshotRequestDiagnostic = now
            appendDiagnostic("请求系统截图")
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                java.util.concurrent.Executor { command -> worker.post(command) },
                object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    if (screenshotRequestId.get() != requestId) {
                        appendDiagnostic("收到过期截图回调，编号=$requestId")
                        screenshot.hardwareBuffer.close()
                        return
                    }
                    appendDiagnostic("系统截图回调成功，编号=$requestId")
                    try {
                        val hardwareBuffer: HardwareBuffer = screenshot.hardwareBuffer
                        val hardwareBitmap = try {
                            Bitmap.wrapHardwareBuffer(hardwareBuffer, screenshot.colorSpace)
                        } finally {
                            hardwareBuffer.close()
                        }
                        if (hardwareBitmap != null) {
                            val softwareBitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            hardwareBitmap.recycle()
                            if (softwareBitmap != null) {
                                try {
                                    val screenshotCompletedAt = SystemClock.elapsedRealtime()
                                    if (lastScreenshotSuccessDiagnostic == 0L ||
                                        screenshotCompletedAt - lastScreenshotSuccessDiagnostic >= SCREENSHOT_HEARTBEAT_MS
                                    ) {
                                        lastScreenshotSuccessDiagnostic = screenshotCompletedAt
                                        appendDiagnostic("系统截图成功，尺寸=${softwareBitmap.width}x${softwareBitmap.height}")
                                    }
                                    processScreenshot(softwareBitmap)
                                } finally {
                                    softwareBitmap.recycle()
                                }
                            } else {
                                appendDiagnostic("无法将系统截图转换为可识别的像素位图")
                            }
                        }
                    } catch (error: Exception) {
                        android.util.Log.w(TAG, "Unable to read the game screen", error)
                        appendDiagnostic("截图处理异常：${error.javaClass.simpleName}: ${error.message}")
                    } finally {
                        screenshotInFlight.set(false)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (screenshotRequestId.get() != requestId) return
                    screenshotInFlight.set(false)
                    appendDiagnostic("系统截图回调失败，编号=$requestId，错误码=$errorCode")
                    if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        lastScreenshotRequest = SystemClock.elapsedRealtime()
                    }
                }
                },
            )
        } catch (error: Exception) {
            screenshotInFlight.set(false)
            android.util.Log.w(TAG, "Screen capture is unavailable", error)
            appendDiagnostic("系统截图调用异常：${error.javaClass.simpleName}: ${error.message}")
        }
    }

    private fun processScreenshot(bitmap: Bitmap) {
        val screenWidth = bitmap.width
        val screenHeight = bitmap.height
        var snapshot = BoardRecognizer.recognize(bitmap, playerStone)
        if (snapshot == null) {
            if (BoardRecognizer.lastDiagnostic != lastDiagnosticState) {
                lastDiagnosticState = BoardRecognizer.lastDiagnostic
                appendDiagnostic(BoardRecognizer.lastDiagnostic)
            }
            if (gridRecognized != false) {
                gridRecognized = false
                appendDiagnostic("未识别到棋盘网格，截图=${screenWidth}x${screenHeight}")
            }
            if (lastSnapshot.get() != null) {
                lastSnapshot.set(null)
                playerStone = null
                stableCount = 0
                boardReady = false
                lastAttemptKey = null
                abandonCurrentSearch()
                publishNotification("等待欢乐五子棋棋盘")
            }
            return
        }
        lastBoardSeenAt = SystemClock.elapsedRealtime()
        if (gridRecognized != true) {
            gridRecognized = true
            appendDiagnostic(
                "识别到15×15棋盘，截图=${screenWidth}x${screenHeight}，" +
                    BoardRecognizer.lastDiagnostic
            )
        }

        val previousSnapshot = lastSnapshot.get()
        if (previousSnapshot != null &&
            snapshot.blackCount + snapshot.whiteCount < previousSnapshot.blackCount + previousSnapshot.whiteCount
        ) {
            playerStone = null
        }
        if (playerStone == null) {
            playerStone = playerColorRecognizer.recognize(bitmap)
            val colorDiagnostic = playerColorRecognizer.lastDiagnostic
            if (colorDiagnostic != lastPlayerColorDiagnostic) {
                lastPlayerColorDiagnostic = colorDiagnostic
                appendDiagnostic("右下角棋色识别：$colorDiagnostic")
            }
            snapshot = BoardRecognizer.recognize(bitmap, playerStone) ?: return
        }

        if (snapshot.key != lastScreenPositionKey) {
            lastScreenPositionKey = snapshot.key
            lastScreenPositionChange = SystemClock.elapsedRealtime()
        }

        val previous = lastSnapshot.getAndSet(snapshot)
        if (previous?.key == snapshot.key) {
            stableCount++
        } else {
            stableCount = 1
            boardReady = false
            if (previous != null) {
                lastAttemptKey = null
                abandonCurrentSearch()
            }
        }

        val changedMove = if (previous != null && previous.key != snapshot.key) {
            val index = snapshot.cells.indices.firstOrNull { previous.cells[it] != snapshot.cells[it] }
            if (index != null) {
                val row = index / BoardRecognizer.SIZE + 1
                val column = index % BoardRecognizer.SIZE + 1
                "，变化=${stoneName(snapshot.cells[index])}@${column}列${row}行"
            } else {
                "，盘面变化"
            }
        } else ""
        val stateDescription = "盘面黑${snapshot.blackCount}/白${snapshot.whiteCount}，" +
            "右下棋色=${snapshot.playerStone?.let(::stoneName) ?: "未知"}，" +
            "下方回合=${snapshot.bottomTurn}，上方回合=${snapshot.topTurn}，" +
            "网格横=${(snapshot.gridHorizontalRatio * 100).toInt()}%/纵=${(snapshot.gridVerticalRatio * 100).toInt()}%，" +
            "高亮下=${snapshot.bottomHighlight}/上=${snapshot.topHighlight}" + changedMove
        if (stateDescription != lastDiagnosticState) {
            lastDiagnosticState = stateDescription
            appendDiagnostic(stateDescription)
        }

        if (stableCount >= REQUIRED_STABLE_FRAMES &&
            SystemClock.elapsedRealtime() - lastScreenPositionChange >= POSITION_STABLE_MS
        ) {
            if (!boardReady) appendDiagnostic("当前棋盘已稳定")
            boardReady = true
        }

        if (snapshot.isFiveInARow() && boardReady) {
            appendDiagnostic("识别到五连终局")
            pendingMove.set(null)
            boardReady = false
            lastAttemptKey = snapshot.key
            publishNotification("识别到终局，等待下一局")
            return
        }

        val lastClick = clickAttempt.get()
        if (lastClick != null && snapshot.key != lastClick.positionKey) {
            val targetIndex = lastClick.row * BoardRecognizer.SIZE + lastClick.column
            val targetStone = snapshot.cells.getOrNull(targetIndex) ?: 0
            appendDiagnostic(
                if (targetStone == snapshot.playerStone) {
                    "落子确认：${lastClick.column + 1}列${lastClick.row + 1}行已出现${stoneName(targetStone)}"
                } else {
                    "点击后棋盘改变，但目标格颜色=${targetStone.let(::stoneName)}"
                }
            )
            clickAttempt.compareAndSet(lastClick, null)
        } else if (lastClick != null &&
            boardReady && snapshot.bottomTurn && isAutoEnabled() && isBoardStillVisible() &&
            SystemClock.elapsedRealtime() - lastClick.attemptedAt >= CLICK_CONFIRM_TIMEOUT_MS
        ) {
            if (lastClick.attemptCount < MAX_CLICK_ATTEMPTS) {
                val retry = lastClick.copy(
                    attemptCount = lastClick.attemptCount + 1,
                    attemptedAt = SystemClock.elapsedRealtime(),
                )
                if (clickAttempt.compareAndSet(lastClick, retry)) {
                    appendDiagnostic(
                        "目标交叉点未确认，重试 ${retry.attemptCount}/$MAX_CLICK_ATTEMPTS " +
                            "(${retry.column + 1}列${retry.row + 1}行)"
                    )
                    val point = boardPoint(screenWidth, screenHeight, snapshot, retry.column, retry.row)
                    performClick(point.first, point.second, retry)
                }
            } else if (clickAttempt.compareAndSet(lastClick, null)) {
                appendDiagnostic("目标交叉点重试${MAX_CLICK_ATTEMPTS}次仍未确认，暂停本局重复点击")
                publishNotification("落子未确认，已重试 3 次；请复制诊断日志")
            }
            return
        }

        val queuedMove = pendingMove.get()
        if (queuedMove != null) {
            if (snapshot.key != queuedMove.positionKey || !snapshot.bottomTurn || !boardReady) {
                pendingMove.compareAndSet(queuedMove, null)
                lastAttemptKey = null
                publishNotification("棋盘已变化，按最新局面重新识别")
                return
            }

            if (pendingMove.compareAndSet(queuedMove, null)) {
                val index = queuedMove.row * BoardRecognizer.SIZE + queuedMove.column
                if (queuedMove.column !in 0 until BoardRecognizer.SIZE ||
                    queuedMove.row !in 0 until BoardRecognizer.SIZE ||
                    snapshot.cells[index] != 0
                ) {
                    lastAttemptKey = null
                    publishNotification("引擎落点已占用或越界，重新识别棋盘")
                    return
                }
                val point = boardPoint(screenWidth, screenHeight, snapshot, queuedMove.column, queuedMove.row)
                val attempt = ClickAttempt(
                    positionKey = queuedMove.positionKey,
                    column = queuedMove.column,
                    row = queuedMove.row,
                    attemptCount = 1,
                    attemptedAt = SystemClock.elapsedRealtime(),
                )
                clickAttempt.set(attempt)
                publishNotification("点击棋盘第 ${queuedMove.column + 1} 列、第 ${queuedMove.row + 1} 行")
                performClick(point.first, point.second, attempt)
            }
            return
        }

        val searchGate = when {
            !engineReady -> "引擎未就绪"
            !boardReady -> "棋盘尚未稳定"
            !isAutoEnabled() -> "自动开关关闭"
            !isBoardStillVisible() -> "棋盘已超时"
            !snapshot.bottomTurn -> "当前不是下方回合"
            snapshot.playerStone == null -> "棋色未知"
            snapshot.key == lastAttemptKey -> "该局面已尝试"
            searchInFlight.get() -> "已有搜索进行中"
            else -> "可以搜索"
        }
        if (searchGate != lastSearchGate) {
            lastSearchGate = searchGate
            appendDiagnostic("搜索条件=$searchGate")
        }
        if (!engineReady || !boardReady || !isAutoEnabled() || !isBoardStillVisible()) return
        if (!snapshot.bottomTurn) {
            publishNotification(
                if (snapshot.topTurn) "等待上方玩家落子" else "识别当前回合中，暂不自动落子"
            )
            return
        }
        if (snapshot.playerStone == null) {
            publishNotification("正在识别右下角的白棋/黑棋标记")
            return
        }
        if (snapshot.key == lastAttemptKey || !searchInFlight.compareAndSet(false, true)) return

        lastAttemptKey = snapshot.key
        val thinkSeconds = preferences().getInt(THINK_SECONDS, DEFAULT_THINK_SECONDS)
            .coerceIn(1, MAX_THINK_SECONDS)
        val threadCount = preferences().getInt(THREAD_COUNT, DEFAULT_THREAD_COUNT)
            .coerceIn(1, MAX_THREAD_COUNT)
        val hashMb = preferences().getInt(HASH_MB, DEFAULT_HASH_MB)
            .coerceIn(MIN_HASH_MB, MAX_HASH_MB)
        appendDiagnostic(
            "开始搜索，棋色=${stoneName(snapshot.playerStone)}，黑${snapshot.blackCount}/白${snapshot.whiteCount}，" +
                "${thinkSeconds}秒/${threadCount}线程/${hashMb}MB"
        )
        publishNotification("搜索中 · ${thinkSeconds} 秒 · $threadCount 线程")

        searchExecutor.execute {
            val searchStartedAt = SystemClock.elapsedRealtime()
            try {
                val move = webEngine?.search(
                    snapshot.cells,
                    snapshot.playerStone,
                    thinkSeconds,
                    threadCount,
                    hashMb,
                )
                if (move != null && isSearchStillCurrent(snapshot)) {
                    appendDiagnostic("引擎返回落点=$move，用时=${SystemClock.elapsedRealtime() - searchStartedAt}ms")
                    val parts = move.split(',')
                    val column = parts.getOrNull(0)?.toIntOrNull()
                    val row = parts.getOrNull(1)?.toIntOrNull()
                    if (column == null || row == null ||
                        column !in 0 until BoardRecognizer.SIZE ||
                        row !in 0 until BoardRecognizer.SIZE ||
                        snapshot.cells[row * BoardRecognizer.SIZE + column] != 0
                    ) {
                        worker.post {
                            lastAttemptKey = null
                            appendDiagnostic("引擎返回无效落点=$move")
                            publishNotification("引擎返回的落点无效，将重试")
                        }
                        return@execute
                    }
                    worker.post {
                        if (pendingMove.compareAndSet(null, PendingMove(snapshot.key, column, row))) {
                            requestScreenshot(force = true)
                        }
                    }
                } else if (move == null) {
                    worker.post {
                        if (lastSnapshot.get()?.key == snapshot.key && isAutoEnabled()) {
                            lastAttemptKey = null
                            worker.postDelayed({ requestScreenshot(force = true) }, SEARCH_RETRY_DELAY_MS)
                        }
                        appendDiagnostic(
                            "引擎未返回落点，用时=${SystemClock.elapsedRealtime() - searchStartedAt}ms，" +
                                "最后输出=${webEngine?.lastEngineMessage ?: "无"}"
                        )
                        publishNotification("本轮无落点结果，将按当前局面重试")
                    }
                } else {
                    worker.post {
                        if (lastSnapshot.get()?.key == snapshot.key && isAutoEnabled()) {
                            lastAttemptKey = null
                        }
                        appendDiagnostic("搜索结果因棋盘/回合已变化而丢弃：$move")
                    }
                }
            } catch (error: Exception) {
                android.util.Log.e(TAG, "Engine search failed", error)
                worker.post {
                    if (lastSnapshot.get()?.key == snapshot.key && isAutoEnabled()) {
                        lastAttemptKey = null
                        worker.postDelayed({ requestScreenshot(force = true) }, SEARCH_RETRY_DELAY_MS)
                    }
                    appendDiagnostic("引擎搜索异常：${error.javaClass.simpleName}: ${error.message}")
                    publishNotification("本轮搜索失败，将重试")
                }
            } finally {
                searchInFlight.set(false)
            }
        }
    }

    private fun isSearchStillCurrent(snapshot: BoardSnapshot): Boolean {
        val latest = lastSnapshot.get() ?: return false
        return engineReady && isAutoEnabled() &&
            isBoardStillVisible() &&
            latest.key == snapshot.key && latest.bottomTurn &&
            latest.playerStone == snapshot.playerStone &&
            SystemClock.elapsedRealtime() - lastScreenPositionChange >= POSITION_STABLE_MS
    }

    private fun performClick(screenX: Float, screenY: Float, attempt: ClickAttempt) {
        appendDiagnostic(
            "发送双击 ${attempt.column + 1}列${attempt.row + 1}行，" +
                "屏幕坐标=(${screenX.toInt()},${screenY.toInt()})，第${attempt.attemptCount}次"
        )
        val target = lastSnapshot.get()
        if (!isAutoEnabled() || !isBoardStillVisible() || target?.key != attempt.positionKey) {
            appendDiagnostic("双击取消：自动运行、游戏前台或盘面状态已变化")
            clickAttempt.compareAndSet(attempt, null)
            lastAttemptKey = null
            return
        }

        dispatchTap(screenX, screenY, attempt, tapNumber = 1) {
            worker.postDelayed({
                val latest = lastSnapshot.get()
                if (!isAutoEnabled() || !isBoardStillVisible() || latest?.key != attempt.positionKey) {
                    appendDiagnostic("未发送第二次轻点：游戏已切出或棋盘已变化")
                    worker.postDelayed({ requestScreenshot(force = true) }, VERIFY_DELAY_MS)
                    return@postDelayed
                }

                dispatchTap(screenX, screenY, attempt, tapNumber = 2) {
                    appendDiagnostic("双击手势完成，等待棋盘确认")
                    worker.postDelayed({ requestScreenshot(force = true) }, VERIFY_DELAY_MS)
                }
            }, DOUBLE_TAP_GAP_MS)
        }
    }

    private fun dispatchTap(
        screenX: Float,
        screenY: Float,
        attempt: ClickAttempt,
        tapNumber: Int,
        onCompleted: () -> Unit,
    ) {
        val path = Path().apply { moveTo(screenX, screenY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, CLICK_DURATION_MS))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                appendDiagnostic("第${tapNumber}次轻点手势完成")
                onCompleted()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                appendDiagnostic("系统取消第${tapNumber}次轻点手势")
                worker.postDelayed({ requestScreenshot(force = true) }, VERIFY_DELAY_MS)
                publishNotification("双击手势被中断，将检查棋盘并重试")
            }
        }, worker)
        if (!accepted) {
            appendDiagnostic("系统未接受第${tapNumber}次轻点手势")
            worker.postDelayed({ requestScreenshot(force = true) }, VERIFY_DELAY_MS)
            publishNotification("系统未接受双击，将检查棋盘并重试")
        }
    }

    private fun abandonCurrentSearch() {
        val hadScreenshot = screenshotInFlight.getAndSet(false)
        screenshotRequestId.incrementAndGet()
        if (hadScreenshot) appendDiagnostic("取消未完成系统截图请求")
        pendingMove.set(null)
        lastAttemptKey = null
        if (searchInFlight.get() && engineReady) webEngine?.stop()
        boardReady = false
        stableCount = 0
    }

    private fun boardPoint(
        bitmapWidth: Int,
        bitmapHeight: Int,
        snapshot: BoardSnapshot,
        column: Int,
        row: Int,
    ): Pair<Float, Float> {
        val left = bitmapWidth * 0.03935f
        val right = bitmapWidth * 0.9580f
        val top = bitmapHeight * snapshot.boardTopFraction
        val bottom = bitmapHeight * snapshot.boardBottomFraction
        val stepX = (right - left) / (BoardRecognizer.SIZE - 1)
        val stepY = (bottom - top) / (BoardRecognizer.SIZE - 1)
        return (left + column * stepX) to (top + row * stepY)
    }

    private fun activeWindowPackage(): String? {
        val root = rootInActiveWindow
        val activePackage = root?.packageName?.toString()
        root?.recycle()
        return activePackage
    }

    private fun isBoardStillVisible(): Boolean {
        return lastSnapshot.get() != null &&
            SystemClock.elapsedRealtime() - lastBoardSeenAt <= BOARD_VISIBLE_TIMEOUT_MS
    }

    private fun preferences() = getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun appendDiagnostic(message: String) {
        synchronized(diagnosticLock) {
            val previous = preferences().getString(DIAGNOSTIC_LOG, "").orEmpty()
                .lines()
                .filter(String::isNotBlank)
                .takeLast(MAX_DIAGNOSTIC_LINES - 1)
            val timestamp = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                .format(java.util.Date())
            val updated = (previous + "$timestamp $message").joinToString("\n")
            preferences().edit().putString(DIAGNOSTIC_LOG, updated).apply()
        }
    }

    private fun stoneName(stone: Int): String = when (stone) {
        1 -> "黑棋"
        2 -> "白棋"
        else -> "未知"
    }

    private fun isAutoEnabled() = preferences().getBoolean(MainActivity.AUTO_ENABLED, true)

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "欢乐五子棋助手", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun publishNotification(status: String) {
        if (status == lastNotificationStatus) return
        lastNotificationStatus = status
        val enabled = isAutoEnabled()
        val actionIntent = Intent(this, GomokuAccessibilityService::class.java).apply {
            action = if (enabled) ACTION_PAUSE else ACTION_RESUME
        }
        val actionPendingIntent = PendingIntent.getService(
            this,
            0,
            actionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("欢乐五子棋助手")
            .setContentText(status)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    if (enabled) "暂停落子" else "恢复自动落子",
                    actionPendingIntent,
                ).build()
            )
            .build()
        notificationManager?.notify(NOTIFICATION_ID, notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                preferences().edit().putBoolean(MainActivity.AUTO_ENABLED, false).apply()
                appendDiagnostic("用户暂停自动落子")
                abandonCurrentSearch()
                lastAttemptKey = null
                publishNotification("已暂停，轮到白棋时可恢复")
            }
            ACTION_RESUME -> {
                preferences().edit().putBoolean(MainActivity.AUTO_ENABLED, true).apply()
                appendDiagnostic("用户恢复自动落子")
                lastAttemptKey = null
                publishNotification("恢复识别当前棋盘局面")
                if (::worker.isInitialized) worker.post(screenshotLoop)
            }
        }
        return START_STICKY
    }

    companion object {
        const val PREFERENCES = "gomoku_auto_settings"
        private const val TAG = "GomokuAssistant"
        private const val CHANNEL_ID = "gomoku_automation"
        private const val NOTIFICATION_ID = 15025
        private const val SCREENSHOT_INTERVAL_MS = 650L
        private const val SCREENSHOT_CALLBACK_TIMEOUT_MS = 5_000L
        private const val BOARD_VISIBLE_TIMEOUT_MS = 1_500L
        private const val SCREENSHOT_HEARTBEAT_MS = 5_000L
        private const val POSITION_STABLE_MS = 900L
        private const val REQUIRED_STABLE_FRAMES = 3
        private const val CLICK_DURATION_MS = 70L
        private const val DOUBLE_TAP_GAP_MS = 160L
        private const val VERIFY_DELAY_MS = 350L
        private const val CLICK_CONFIRM_TIMEOUT_MS = 1_000L
        private const val MAX_CLICK_ATTEMPTS = 3
        private const val SEARCH_RETRY_DELAY_MS = 1_000L
        private const val MAX_DIAGNOSTIC_LINES = 160
        private const val THINK_SECONDS = MainActivity.THINK_SECONDS
        private const val THREAD_COUNT = MainActivity.THREAD_COUNT
        private const val HASH_MB = MainActivity.HASH_MB
        private const val DEFAULT_THINK_SECONDS = 25
        private const val DEFAULT_THREAD_COUNT = 8
        private const val DEFAULT_HASH_MB = 512
        private const val MAX_THINK_SECONDS = 25
        private const val MAX_THREAD_COUNT = 8
        private const val MIN_HASH_MB = 128
        private const val MAX_HASH_MB = 1024
        const val ACTION_PAUSE = "com.mistygomoku.auto.PAUSE"
        const val ACTION_RESUME = "com.mistygomoku.auto.RESUME"
        const val DIAGNOSTIC_LOG = "diagnostic_log"
        private val diagnosticLock = Any()
    }
}
