package com.blockblast.helper.overlay

import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.text.InputType
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.blockblast.helper.R
import com.blockblast.helper.accessibility.AutoDragAccessibilityService
import com.blockblast.helper.controller.AutomationController
import com.blockblast.helper.model.BoardCalibration
import com.blockblast.helper.model.HelperMode
import com.blockblast.helper.solver.BlockBlastSolver
import com.blockblast.helper.vision.ScreenAnalyzer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MediaProjection 대신 AccessibilityService.takeScreenshot()을 사용하여
 * 권한 만료 없이 안정적으로 게임 화면을 인식하고 오버레이/자동 배치를 수행하는 서비스.
 */
class FloatingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: View
    private lateinit var hintOverlayView: HintOverlayView
    private lateinit var calibration: BoardCalibration

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var workerJob: Job? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var foregroundStarted = false
    private var lastAutoCalibrateMs = 0L
    private var lockedPlan: com.blockblast.helper.model.SolveResult? = null
    private var lastRecommendSlotSignature: String? = null

    private val solver = BlockBlastSolver()
    private val analyzer = ScreenAnalyzer()
    private val controller = AutomationController()

    private lateinit var tvStatusBanner: TextView
    private lateinit var tvMiniBadge: TextView
    private lateinit var menuDropdown: LinearLayout

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        calibration = BoardCalibration.defaultForScreen(screenWidth, screenHeight)

        setupHintOverlay()
        setupFloatingButtonAndMenu()
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundStarted) {
            startForegroundNotification()
            foregroundStarted = true
        }
        return START_STICKY
    }

    private fun setupHintOverlay() {
        hintOverlayView = HintOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        windowManager.addView(hintOverlayView, params)
    }

    private fun setupFloatingButtonAndMenu() {
        floatingView = LayoutInflater.from(this).inflate(R.layout.layout_floating_menu, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 220
        }

        val btnToggle = floatingView.findViewById<View>(R.id.btnFloatingToggle)
        menuDropdown = floatingView.findViewById(R.id.menuDropdown)
        tvStatusBanner = floatingView.findViewById(R.id.tvStatusBanner)
        tvMiniBadge = floatingView.findViewById(R.id.tvMiniBadge)

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        btnToggle.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    params.x = initX + dx
                    params.y = initY + dy
                    windowManager.updateViewLayout(floatingView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        view.performClick()
                        menuDropdown.visibility =
                            if (menuDropdown.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }

        floatingView.findViewById<Button>(R.id.btnRecommendMode).setOnClickListener {
            if (AutoDragAccessibilityService.instance == null) {
                Toast.makeText(this, "접근성 서비스를 먼저 활성화해 주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nextMode = if (controller.state.value.mode == HelperMode.RECOMMEND) {
                HelperMode.IDLE
            } else {
                HelperMode.RECOMMEND
            }
            lockedPlan = null
            lastRecommendSlotSignature = null
            controller.setMode(nextMode)
            restartWorkerLoop()
        }

        floatingView.findViewById<Button>(R.id.btnAutoPlayMode).setOnClickListener {
            if (AutoDragAccessibilityService.instance == null) {
                Toast.makeText(this, "접근성 서비스를 먼저 활성화해 주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nextMode = if (controller.state.value.mode == HelperMode.AUTO_PLAY) {
                HelperMode.IDLE
            } else {
                HelperMode.AUTO_PLAY
            }
            lockedPlan = null
            lastRecommendSlotSignature = null
            controller.setMode(nextMode)
            restartWorkerLoop()
        }

        floatingView.findViewById<Button>(R.id.btnTargetScore).setOnClickListener {
            showNumericInputDialog("목표 점수 입력", "도달 시 자동 정지할 점수 (예: 15000)") { value ->
                controller.setTargetScore(value)
            }
        }

        floatingView.findViewById<Button>(R.id.btnTargetTime).setOnClickListener {
            showNumericInputDialog("실행 시간 입력 (초)", "자동 실행 유지 시간(초) (예: 180)") { value ->
                controller.setTargetDurationSeconds(value)
            }
        }

        floatingView.findViewById<Button>(R.id.btnStopService).setOnClickListener {
            stopSelf()
        }

        windowManager.addView(floatingView, params)
    }

    private fun setUiStatus(fullMessage: String, miniText: String, miniColorHex: String = "#FFF176") {
        tvStatusBanner.text = fullMessage
        tvMiniBadge.text = miniText
        tvMiniBadge.setTextColor(Color.parseColor(miniColorHex))
    }

    private fun showNumericInputDialog(title: String, hint: String, onConfirm: (Int?) -> Unit) {
        try {
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                this.hint = hint
            }
            val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("적용") { _, _ ->
                    onConfirm(input.text.toString().toIntOrNull())
                }
                .setNegativeButton("해제") { _, _ ->
                    onConfirm(null)
                }
                .create()
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            dialog.show()
        } catch (e: Exception) {
            Toast.makeText(this, "입력 창 열기 오류: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun observeState() {
        serviceScope.launch {
            controller.state.collect { state ->
                val scoreInfo = state.targetScore?.let { " | 목표:${it}" } ?: ""
                val timeInfo = state.remainingTimeMs?.let { " | ${it / 1000}s" } ?: ""
                val fullMsg = "${state.statusMessage}$scoreInfo$timeInfo"

                val (miniText, miniColor) = when (state.mode) {
                    HelperMode.IDLE -> "대기" to "#B0BEC5"
                    HelperMode.RECOMMEND -> {
                        val steps = state.lastResult?.steps?.size
                        (if (steps != null) "추천 ${steps}수" else "인식중...") to "#FFF176"
                    }
                    HelperMode.AUTO_PLAY -> {
                        val steps = state.lastResult?.steps?.size
                        (if (steps != null) "자동 ${steps}수" else "자동중...") to "#80D8FF"
                    }
                }
                setUiStatus(fullMsg, miniText, miniColor)

                if (state.mode == HelperMode.RECOMMEND) {
                    hintOverlayView.updateHint(state.lastResult, calibration)
                } else {
                    hintOverlayView.clearHint()
                }
            }
        }
    }

    private suspend fun captureCleanGameFrame(): Pair<Bitmap?, Int> {
        val service = AutoDragAccessibilityService.instance ?: return null to -10
        val wasRecommendVisible =
            controller.state.value.mode == HelperMode.RECOMMEND &&
                hintOverlayView.visibility == View.VISIBLE

        if (wasRecommendVisible) {
            hintOverlayView.visibility = View.INVISIBLE
            delay(45L)
        }
        val result = service.captureScreenBitmap()
        if (wasRecommendVisible && controller.state.value.mode == HelperMode.RECOMMEND) {
            hintOverlayView.visibility = View.VISIBLE
        }
        return result
    }

    private fun restartWorkerLoop() {
        workerJob?.cancel()
        val mode = controller.state.value.mode
        if (mode == HelperMode.IDLE) return

        workerJob = serviceScope.launch {
            while (isActive && controller.state.value.mode != HelperMode.IDLE) {
                if (controller.tickTimerAndCheckStop()) break

                val service = AutoDragAccessibilityService.instance
                if (service == null) {
                    setUiStatus("접근성 서비스가 꺼져 있습니다.", "접근성꺼짐", "#FFD180")
                    delay(1050L)
                    continue
                }

                // 추천 모드이고 이미 추천 오버레이가 떠 있다면, 먼저 숨기지 않고 하단 슬롯 변화만 감시해 점멸 제거
                if (controller.state.value.mode == HelperMode.RECOMMEND && lockedPlan != null) {
                    val (peekFrame, peekErr) = service.captureScreenBitmap()
                    if (peekFrame != null) {
                        val peekBlocks = withContext(Dispatchers.Default) {
                            analyzer.extractAvailableBlocks(peekFrame, calibration)
                        }
                        peekFrame.recycle()
                        val sig = peekBlocks.keys.sorted().joinToString(",") + ":" +
                            peekBlocks.entries.sortedBy { it.key }.joinToString("|") { "${it.value.width}x${it.value.height}:${it.value.cellCount}" }
                        if (sig == lastRecommendSlotSignature) {
                            // 블록 변동 없음 -> 오버레이를 그대로 유지 (깜빡임 0%)
                            delay(1050L)
                            continue
                        }
                    } else if (peekErr == 3) {
                        delay(1050L)
                        continue
                    }
                }

                val (frame, errCode) = captureCleanGameFrame()
                if (frame == null) {
                    val errLabel = when (errCode) {
                        -10 -> "접근성꺼짐"
                        3 -> "간격대기"
                        else -> "캡처실패($errCode)"
                    }
                    setUiStatus("화면 캡처 대기 중 (코드: $errCode)", errLabel, "#FFD180")
                    delay(1050L)
                    continue
                }

                try {
                    val now = System.currentTimeMillis()
                    if (!controller.state.value.isAutoCalibrated || now - lastAutoCalibrateMs > 5000L) {
                        val detectedCal = withContext(Dispatchers.Default) {
                            analyzer.autoCalibrateBoard(frame)
                        }
                        if (detectedCal != null) {
                            calibration = detectedCal
                            controller.markAutoCalibrated(true)
                            lastAutoCalibrateMs = now
                        }
                    }

                    val currentScore = withContext(Dispatchers.Default) {
                        analyzer.extractScore(frame, calibration)
                    }
                    controller.updateCurrentScore(currentScore)
                    if (controller.state.value.mode == HelperMode.IDLE) {
                        frame.recycle()
                        break
                    }

                    val analysis = withContext(Dispatchers.Default) {
                        val grid = analyzer.extractBoardGrid(frame, calibration)
                        val boardMask = solver.boardFromGrid(grid)
                        val blocks = analyzer.extractAvailableBlocks(frame, calibration)
                        solver.observeBlocks(blocks)
                        val occupied = java.lang.Long.bitCount(boardMask)
                        val solved = resolveWithTurnLock(boardMask, blocks)
                        Triple(occupied, blocks.size, solved)
                    }
                    frame.recycle()

                    val (occupied, blockCount, solveResult) = analysis
                    if (controller.state.value.mode == HelperMode.RECOMMEND && solveResult != null) {
                        val curBlocks = withContext(Dispatchers.Default) {
                            // 이미 분석한 결과의 슬롯 시그니처 저장
                            solveResult.steps.map { it.slotIndex to it.block }
                        }
                        lastRecommendSlotSignature = curBlocks.map { it.first }.sorted().joinToString(",") + ":" +
                            curBlocks.sortedBy { it.first }.joinToString("|") { "${it.second.width}x${it.second.height}:${it.second.cellCount}" }
                    }
                    controller.updateSolveResult(solveResult)
                    if (solveResult == null) {
                        setUiStatus(
                            "인식: 보드 ${occupied}칸, 블록 ${blockCount}개 (해 탐색 실패)",
                            "인식 ${occupied}/${blockCount}",
                            "#FFD180"
                        )
                    }

                    if (controller.state.value.mode == HelperMode.AUTO_PLAY && solveResult != null) {
                        executeAutoPlaySteps(solveResult)
                    }
                } catch (e: Exception) {
                    if (!frame.isRecycled) frame.recycle()
                    setUiStatus("분석 오류: ${e.message}", "오류", "#FF8A80")
                }
                // Android 11+ takeScreenshot() 1초 쿨다운 준수
                delay(if (controller.state.value.mode == HelperMode.AUTO_PLAY) 450L else 950L)
            }
        }
    }

    private fun resolveWithTurnLock(
        boardMask: Long,
        blocks: Map<Int, com.blockblast.helper.model.BlockShape>
    ): com.blockblast.helper.model.SolveResult? {
        val currentLocked = lockedPlan
        // 1순위를 놓은 뒤 남은 블록(1~2개)이 기존 계획과 일치하고 여전히 놓을 수 있으면 위치를 고정 유지
        if (blocks.size in 1..2 && currentLocked != null) {
            val matchingSteps = currentLocked.steps.filter { blocks.containsKey(it.slotIndex) }
            if (matchingSteps.size == blocks.size &&
                matchingSteps.all { solver.canPlace(boardMask, it.block, it.boardRow, it.boardCol) }
            ) {
                return currentLocked.copy(steps = matchingSteps)
            }
        }
        val fresh = solver.solve(boardMask, blocks)
        lockedPlan = fresh
        return fresh
    }

    private suspend fun executeAutoPlaySteps(result: com.blockblast.helper.model.SolveResult) {
        val service = AutoDragAccessibilityService.instance ?: return

        for (step in result.steps) {
            if (controller.state.value.mode != HelperMode.AUTO_PLAY) break
            if (controller.tickTimerAndCheckStop()) break

            val baseLift = controller.state.value.dragOffsetMultiplier
            val fingerLiftCompensationY = (baseLift + 0.5f * step.block.height) * calibration.boardCellSize

            val (startX, startY) = calibration.slotCenter(step.slotIndex)
            val centerRow = step.boardRow + (step.block.height - 1) / 2f
            val centerCol = step.boardCol + (step.block.width - 1) / 2f
            val blockCenterX = calibration.boardRect.left + (centerCol + 0.5f) * calibration.boardCellSize
            val blockCenterY = calibration.boardRect.top + (centerRow + 0.5f) * calibration.boardCellSize

            // 포인터 위치 영상 실측: 가로(X) 이동은 약 1.22배 가속, 세로(Y)는 1:1 이동 + 블록 높이 비례 들림 보상
            val targetX = (startX + (blockCenterX - startX) / 1.22f).coerceIn(40f, screenWidth - 40f)
            val targetY = (blockCenterY + fingerLiftCompensationY).coerceIn(40f, screenHeight - 60f)

            val dragOk = service.performBlockDrag(startX, startY, targetX, targetY)
            if (!dragOk) {
                setUiStatus("자동 드래그 제스처가 취소되었습니다.", "드래그취소", "#FF8A80")
                controller.onDragOutcome(false)
                lockedPlan = null
                return
            }
            // 블록 간 연속 배치 대기 (180ms로 고속화)
            delay(180L)
        }

        // 3개 세트 완료 후 다음 블록 리필 및 드래그 성공 여부 1회 검증
        lockedPlan = null
        delay(360L)
        val (verifyFrame, _) = service.captureScreenBitmap()
        if (verifyFrame != null) {
            val afterBlocks = withContext(Dispatchers.Default) {
                analyzer.extractAvailableBlocks(verifyFrame, calibration)
            }
            verifyFrame.recycle()
            val lastStep = result.steps.lastOrNull()
            val succeeded = lastStep == null || !afterBlocks.containsKey(lastStep.slotIndex) || afterBlocks.size == 3
            controller.onDragOutcome(succeeded)
        }
    }

    private fun startForegroundNotification() {
        val channelId = "blockblast_helper_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            channelId,
            "BlockBlast 플로팅 도우미",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val notification = Notification.Builder(this, channelId)
            .setContentTitle("BlockBlast 플로팅 도우미 실행 중")
            .setContentText("플로팅 버튼으로 추천/자동 배치를 제어할 수 있습니다.")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                1001,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(1001, notification)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        workerJob?.cancel()
        serviceScope.cancel()
        if (::floatingView.isInitialized) windowManager.removeView(floatingView)
        if (::hintOverlayView.isInitialized) windowManager.removeView(hintOverlayView)
    }
}
