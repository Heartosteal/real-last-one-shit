package com.blockblast.helper.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import com.blockblast.helper.model.BlockShape
import com.blockblast.helper.model.BoardCalibration
import com.blockblast.helper.model.CellOffset
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 어두운 클래식 테마부터 밝은 하늘색/화이트 어드벤처 테마까지 모두 대응하는 화면 인식기.
 * - 빈 칸 판별: '가장 어두운 칸' 가정을 버리고 '내부 밝기 편차(평탄도)가 가장 작은 칸'을 빈 칸 기준색으로 채택
 * - 3D 입체 블록의 명암 편차(Bevel range)와 상대 색차를 결합해 밝은 보드에서도 정확히 블록을 분리
 */
class ScreenAnalyzer {

    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    fun autoCalibrateBoard(bitmap: Bitmap): BoardCalibration? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 200 || h < 400) return null

        // 보드 바깥 좌우 여백에서 외곽 배경색 추출 (상단 점수/어드벤처 프로그레스바 간섭 방지)
        val bgRList = ArrayList<Int>()
        val bgGList = ArrayList<Int>()
        val bgBList = ArrayList<Int>()
        val leftMarginX = (w * 0.02f).toInt().coerceIn(0, w - 1)
        val rightMarginX = (w * 0.98f).toInt().coerceIn(0, w - 1)
        for (y in (h * 0.25f).toInt() until (h * 0.60f).toInt() step 6) {
            addRgb(bitmap.getPixel(leftMarginX, y), bgRList, bgGList, bgBList)
            addRgb(bitmap.getPixel(rightMarginX, y), bgRList, bgGList, bgBList)
        }
        val bgR = medianOf(bgRList)
        val bgG = medianOf(bgGList)
        val bgB = medianOf(bgBList)

        val yStart = (h * 0.15f).toInt()
        val yEnd = (h * 0.75f).toInt()
        val xLeftScan = (w * 0.15f).toInt()
        val xRightScan = (w * 0.85f).toInt()

        var bestRunStart = -1
        var bestRunEnd = -1
        var curStart = -1

        for (y in yStart until yEnd step 2) {
            var diffCount = 0
            var total = 0
            for (x in xLeftScan until xRightScan step 8) {
                val px = bitmap.getPixel(x, y)
                if (colorDist(px, bgR, bgG, bgB) > 26.0) {
                    diffCount++
                }
                total++
            }
            val isBoardRow = total > 0 && (diffCount.toFloat() / total) >= 0.60f
            if (isBoardRow) {
                if (curStart == -1) curStart = y
                if (y - curStart > bestRunEnd - bestRunStart) {
                    bestRunStart = curStart
                    bestRunEnd = y
                }
            } else {
                curStart = -1
            }
        }

        if (bestRunStart == -1 || bestRunEnd - bestRunStart < w * 0.65f) {
            return null
        }

        val probeYs = listOf(
            bestRunStart + ((bestRunEnd - bestRunStart) * 0.25f).toInt(),
            bestRunStart + ((bestRunEnd - bestRunStart) * 0.50f).toInt(),
            bestRunStart + ((bestRunEnd - bestRunStart) * 0.75f).toInt()
        )
        val leftCandidates = ArrayList<Int>(3)
        val rightCandidates = ArrayList<Int>(3)

        for (py in probeYs) {
            var lFound = -1
            var rFound = -1
            for (x in 0 until w / 2 step 2) {
                if (colorDist(bitmap.getPixel(x, py), bgR, bgG, bgB) > 26.0) {
                    lFound = x
                    break
                }
            }
            for (x in w - 1 downTo w / 2 step 2) {
                if (colorDist(bitmap.getPixel(x, py), bgR, bgG, bgB) > 26.0) {
                    rFound = x
                    break
                }
            }
            if (lFound != -1 && rFound != -1 && rFound > lFound) {
                leftCandidates.add(lFound)
                rightCandidates.add(rFound)
            }
        }

        if (leftCandidates.isEmpty()) return null

        val boardLeft = medianOf(leftCandidates).toFloat()
        val boardRight = medianOf(rightCandidates).toFloat()
        val boardWidth = boardRight - boardLeft
        val boardHeight = (bestRunEnd - bestRunStart).toFloat()

        if (boardWidth < w * 0.72f || boardWidth > w * 0.98f) return null
        if (abs(boardWidth - boardHeight) / boardWidth > 0.14f) return null

        val boardSize = (boardWidth + boardHeight) / 2f
        val centeredLeft = ((boardLeft + boardRight) / 2f) - boardSize / 2f
        val boardTop = bestRunStart.toFloat()
        val boardRect = RectF(centeredLeft, boardTop, centeredLeft + boardSize, boardTop + boardSize)

        val slotTop = boardRect.bottom + h * 0.050f
        val slotBottom = (slotTop + h * 0.165f).coerceAtMost(h * 0.92f)
        val slotMargin = centeredLeft.coerceAtLeast(w * 0.03f)
        val slotAreaW = (w - slotMargin * 2f).coerceAtLeast(w * 0.6f)
        val eachSlotW = slotAreaW / 3f
        val slots = (0 until 3).map { i ->
            RectF(
                slotMargin + i * eachSlotW,
                slotTop,
                slotMargin + (i + 1) * eachSlotW,
                slotBottom
            )
        }

        val scoreTop = (boardRect.top - h * 0.13f).coerceAtLeast(0f)
        val scoreBottom = (boardRect.top - h * 0.02f).coerceAtLeast(scoreTop + 10f)
        val scoreRect = RectF(w * 0.20f, scoreTop, w * 0.80f, scoreBottom)

        return BoardCalibration(boardRect, slots, scoreRect)
    }

    /**
     * 각 셀 내부 14%..86% 영역의 픽셀 평탄도(p90 - p10)와 중앙값 RGB를 추출해,
     * 어두운 클래식 보드뿐만 아니라 밝은 하늘색/화이트 어드벤처 보드에서도 빈 칸과 블록을 정확히 분리한다.
     */
    fun extractBoardGrid(bitmap: Bitmap, calibration: BoardCalibration): Array<BooleanArray> {
        val grid = Array(8) { BooleanArray(8) }
        val rect = calibration.boardRect
        val cellW = rect.width() / 8f
        val cellH = rect.height() / 8f

        val cellMedianRgb = Array(64) { IntArray(3) }
        val cellRanges = FloatArray(64)

        val rs = ArrayList<Int>(64)
        val gs = ArrayList<Int>(64)
        val bs = ArrayList<Int>(64)
        val lums = ArrayList<Float>(64)

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val idx = r * 8 + c
                val x0 = (rect.left + (c + 0.14f) * cellW).toInt().coerceIn(0, bitmap.width - 1)
                val x1 = (rect.left + (c + 0.86f) * cellW).toInt().coerceIn(x0 + 1, bitmap.width)
                val y0 = (rect.top + (r + 0.14f) * cellH).toInt().coerceIn(0, bitmap.height - 1)
                val y1 = (rect.top + (r + 0.86f) * cellH).toInt().coerceIn(y0 + 1, bitmap.height)

                val stepX = maxOf(1, (x1 - x0) / 5)
                val stepY = maxOf(1, (y1 - y0) / 5)

                rs.clear()
                gs.clear()
                bs.clear()
                lums.clear()

                var y = y0
                while (y < y1) {
                    var x = x0
                    while (x < x1) {
                        val px = bitmap.getPixel(x, y)
                        val rr = Color.red(px)
                        val gg = Color.green(px)
                        val bb = Color.blue(px)
                        rs.add(rr)
                        gs.add(gg)
                        bs.add(bb)
                        lums.add((rr + gg + bb) / 3f)
                        x += stepX
                    }
                    y += stepY
                }

                cellMedianRgb[idx][0] = medianOf(rs)
                cellMedianRgb[idx][1] = medianOf(gs)
                cellMedianRgb[idx][2] = medianOf(bs)

                lums.sort()
                val p10Idx = ((lums.size - 1) * 0.10f).toInt()
                val p90Idx = ((lums.size - 1) * 0.90f).toInt()
                cellRanges[idx] = if (lums.isNotEmpty()) lums[p90Idx] - lums[p10Idx] else 0f
            }
        }

        // 가장 평탄한(내부 명암 편차가 작은) 10개 셀을 빈 칸 기준색으로 채택 -> 어두운/밝은 보드 무관
        val flattestIndices = (0 until 64).sortedBy { cellRanges[it] }
        val emptySampleCount = 10
        val refR = medianOf(flattestIndices.take(emptySampleCount).map { cellMedianRgb[it][0] })
        val refG = medianOf(flattestIndices.take(emptySampleCount).map { cellMedianRgb[it][1] })
        val refB = medianOf(flattestIndices.take(emptySampleCount).map { cellMedianRgb[it][2] })

        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val idx = r * 8 + c
                val dr = cellMedianRgb[idx][0] - refR
                val dg = cellMedianRgb[idx][1] - refG
                val db = cellMedianRgb[idx][2] - refB
                val dist = sqrt((dr * dr + dg * dg + db * db).toDouble())
                grid[r][c] = dist > 24.0 || cellRanges[idx] > 34.0
            }
        }
        return grid
    }

    fun extractAvailableBlocks(
        bitmap: Bitmap,
        calibration: BoardCalibration
    ): Map<Int, BlockShape> {
        val result = mutableMapOf<Int, BlockShape>()
        val miniCellSize = calibration.boardCellSize * 0.435f
        calibration.slotRects.forEachIndexed { slotIndex, slotRect ->
            val shape = detectBlockInSlot(bitmap, slotRect, miniCellSize)
            if (shape != null && shape.cells.isNotEmpty()) {
                result[slotIndex] = shape
            }
        }
        return result
    }

    private fun detectBlockInSlot(
        bitmap: Bitmap,
        slotRect: RectF,
        miniCellSize: Float
    ): BlockShape? {
        val left = slotRect.left.toInt().coerceIn(0, bitmap.width - 1)
        val top = slotRect.top.toInt().coerceIn(0, bitmap.height - 1)
        val right = slotRect.right.toInt().coerceIn(left + 1, bitmap.width)
        val bottom = slotRect.bottom.toInt().coerceIn(top + 1, bitmap.height)

        val w = right - left
        val h = bottom - top
        if (w <= 4 || h <= 4) return null

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, left, top, w, h)

        val edgeR = ArrayList<Int>(w * 2 + h * 2)
        val edgeG = ArrayList<Int>(w * 2 + h * 2)
        val edgeB = ArrayList<Int>(w * 2 + h * 2)

        for (x in 0 until w) {
            addRgb(pixels[x], edgeR, edgeG, edgeB)
            addRgb(pixels[(h - 1) * w + x], edgeR, edgeG, edgeB)
        }
        for (y in 0 until h) {
            addRgb(pixels[y * w], edgeR, edgeG, edgeB)
            addRgb(pixels[y * w + (w - 1)], edgeR, edgeG, edgeB)
        }

        val bgR = medianOf(edgeR)
        val bgG = medianOf(edgeG)
        val bgB = medianOf(edgeB)

        val mask = BooleanArray(w * h)
        var minX = w
        var maxX = -1
        var minY = h
        var maxY = -1
        var fgCount = 0

        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = pixels[y * w + x]
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)

                val dr = r - bgR
                val dg = g - bgG
                val db = b - bgB
                val dist = sqrt((dr * dr + dg * dg + db * db).toDouble())

                val isShadow = (r < bgR - 8) && (g < bgG - 8) && (b < bgB - 8) && (dist < 55.0)
                if (dist > 21.0 && !isShadow) {
                    mask[y * w + x] = true
                    fgCount++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        if (fgCount < 20 || maxX < minX || maxY < minY) return null

        val bw = (maxX - minX + 1).toFloat()
        val bh = (maxY - minY + 1).toFloat()
        val cols = (bw / miniCellSize).roundToInt().coerceIn(1, 5)
        val rows = (bh / miniCellSize).roundToInt().coerceIn(1, 5)

        val cellW = bw / cols
        val cellH = bh / rows
        val cells = mutableListOf<CellOffset>()

        for (rr in 0 until rows) {
            for (cc in 0 until cols) {
                val cy = (minY + (rr + 0.5f) * cellH).toInt().coerceIn(0, h - 1)
                val cx = (minX + (cc + 0.5f) * cellW).toInt().coerceIn(0, w - 1)

                var hit = 0
                var total = 0
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val ny = (cy + dy).coerceIn(0, h - 1)
                        val nx = (cx + dx).coerceIn(0, w - 1)
                        total++
                        if (mask[ny * w + nx]) hit++
                    }
                }
                if (hit.toFloat() / total >= 0.28f) {
                    cells.add(CellOffset(rr, cc))
                }
            }
        }

        if (cells.isEmpty()) return null
        return BlockShape(cells).normalized()
    }

    suspend fun extractScore(bitmap: Bitmap, calibration: BoardCalibration): Int? {
        val sRect = calibration.scoreRect
        val cropRect = Rect(
            sRect.left.toInt().coerceAtLeast(0),
            sRect.top.toInt().coerceAtLeast(0),
            sRect.right.toInt().coerceAtMost(bitmap.width),
            sRect.bottom.toInt().coerceAtMost(bitmap.height)
        )
        if (cropRect.width() <= 0 || cropRect.height() <= 0) return null

        val cropped = Bitmap.createBitmap(
            bitmap,
            cropRect.left,
            cropRect.top,
            cropRect.width(),
            cropRect.height()
        )
        val inputImage = InputImage.fromBitmap(cropped, 0)

        return suspendCoroutine { cont ->
            textRecognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    val digits = visionText.text
                        .replace(",", "")
                        .replace(" ", "")
                        .filter { it.isDigit() }
                    cont.resume(digits.toIntOrNull())
                }
                .addOnFailureListener {
                    cont.resume(null)
                }
                .addOnCompleteListener {
                    cropped.recycle()
                }
        }
    }

    private fun colorDist(px: Int, refR: Int, refG: Int, refB: Int): Double {
        val dr = Color.red(px) - refR
        val dg = Color.green(px) - refG
        val db = Color.blue(px) - refB
        return sqrt((dr * dr + dg * dg + db * db).toDouble())
    }

    private fun addRgb(px: Int, rList: MutableList<Int>, gList: MutableList<Int>, bList: MutableList<Int>) {
        rList.add(Color.red(px))
        gList.add(Color.green(px))
        bList.add(Color.blue(px))
    }

    private fun medianOf(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }
}
