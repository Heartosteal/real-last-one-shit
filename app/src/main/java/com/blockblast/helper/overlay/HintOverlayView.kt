package com.blockblast.helper.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.blockblast.helper.model.BoardCalibration
import com.blockblast.helper.model.SolveResult

/**
 * 게임 화면 위에 투과형(Non-touchable)으로 띄워지는 추천 배치 오버레이 뷰.
 * getLocationOnScreen() 오프셋을 자동 보정해 상태바/노치 아래로 밀리는 현상을 원천 차단한다.
 */
class HintOverlayView(context: Context) : View(context) {

    private var solveResult: SolveResult? = null
    private var calibration: BoardCalibration? = null
    private val screenLoc = IntArray(2)

    private val stepFillColors = intArrayOf(
        Color.parseColor("#77FFF176"), // 1순위: 연한 노란색
        Color.parseColor("#7780DEEA"), // 2순위: 연한 민트/하늘색
        Color.parseColor("#77FFCC80")  // 3순위: 연한 살구/오렌지색
    )

    private val stepStrokeColors = intArrayOf(
        Color.parseColor("#EEFDD835"),
        Color.parseColor("#EE00ACC1"),
        Color.parseColor("#EEFB8C00")
    )

    private val stepBadgeColors = intArrayOf(
        Color.parseColor("#EEFFF176"),
        Color.parseColor("#EE80DEEA"),
        Color.parseColor("#EEFFCC80")
    )

    private val cellFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val cellStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
    }

    private val numberTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111827")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        textSize = 36f
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        textSize = 40f
    }

    fun updateHint(result: SolveResult?, boardCalibration: BoardCalibration) {
        solveResult = result
        calibration = boardCalibration
        invalidate()
    }

    fun clearHint() {
        solveResult = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val result = solveResult ?: return
        val cal = calibration ?: return

        // 상태바/노치로 인해 오버레이 창이 아래로 밀린 만큼 역보정해 전체화면 캡처 좌표와 100% 일치시킴
        getLocationOnScreen(screenLoc)
        canvas.save()
        canvas.translate(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())

        val boardRect = cal.boardRect
        val cellW = boardRect.width() / 8f
        val cellH = boardRect.height() / 8f
        numberTextPaint.textSize = cellH * 0.46f

        for (step in result.steps) {
            val colorIdx = (step.order - 1).coerceIn(0, 2)
            cellFillPaint.color = stepFillColors[colorIdx]
            cellStrokePaint.color = stepStrokeColors[colorIdx]
            badgeBgPaint.color = stepBadgeColors[colorIdx]

            val orderText = step.order.toString()
            for (cell in step.block.cells) {
                val r = step.boardRow + cell.dRow
                val c = step.boardCol + cell.dCol
                if (r !in 0 until 8 || c !in 0 until 8) continue

                val left = boardRect.left + c * cellW + 3f
                val top = boardRect.top + r * cellH + 3f
                val right = left + cellW - 6f
                val bottom = top + cellH - 6f
                val rect = RectF(left, top, right, bottom)

                canvas.drawRoundRect(rect, 10f, 10f, cellFillPaint)
                canvas.drawRoundRect(rect, 10f, 10f, cellStrokePaint)

                val textY = rect.centerY() - (numberTextPaint.descent() + numberTextPaint.ascent()) / 2f
                canvas.drawText(orderText, rect.centerX(), textY, numberTextPaint)
            }

            if (step.slotIndex in cal.slotRects.indices) {
                val slotRect = cal.slotRects[step.slotIndex]
                val badgeCx = slotRect.centerX()
                val badgeCy = slotRect.top - 14f
                canvas.drawCircle(badgeCx, badgeCy, 26f, badgeBgPaint)
                canvas.drawCircle(badgeCx, badgeCy, 26f, cellStrokePaint)

                val badgeTextY = badgeCy - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
                canvas.drawText(orderText, badgeCx, badgeTextY, badgeTextPaint)
            }
        }
        canvas.restore()
    }
}
