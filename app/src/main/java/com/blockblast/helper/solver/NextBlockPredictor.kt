package com.blockblast.helper.solver

import com.blockblast.helper.model.BlockShape
import com.blockblast.helper.model.CellOffset

/**
 * 게임 진행 중 등장한 블록 패턴을 지속적으로 학습하고,
 * 보드가 쉬운 구간(여유 공간 충분)일 때 다음 턴에 등장할 확률이 높은 블록을 예측해
 * 줄을 전부 비우거나 다중 줄을 지우기 좋은 포석을 평가하는 모듈.
 */
class NextBlockPredictor {

    private data class WeightedShape(
        val key: String,
        val shape: BlockShape,
        var weight: Double
    )

    private val shapeStats = linkedMapOf<String, WeightedShape>()
    private var lastObservedSignature: String? = null

    init {
        seedDefaultCatalog()
    }

    private fun seedDefaultCatalog() {
        val defaults = listOf(
            // 기본 빈도가 높은 Block Blast 핵심 블록들
            listOf(0 to 0, 0 to 1, 0 to 2) to 3.0, // 1x3
            listOf(0 to 0, 1 to 0, 2 to 0) to 3.0, // 3x1
            listOf(0 to 0, 0 to 1, 0 to 2, 0 to 3) to 2.5, // 1x4
            listOf(0 to 0, 1 to 0, 2 to 0, 3 to 0) to 2.5, // 4x1
            listOf(0 to 0, 0 to 1, 0 to 2, 0 to 3, 0 to 4) to 2.0, // 1x5
            listOf(0 to 0, 1 to 0, 2 to 0, 3 to 0, 4 to 0) to 2.0, // 5x1
            listOf(0 to 0, 0 to 1, 1 to 0, 1 to 1) to 2.8, // 2x2
            listOf(0 to 0, 0 to 1, 0 to 2, 1 to 0, 1 to 1, 1 to 2, 2 to 0, 2 to 1, 2 to 2) to 2.2, // 3x3
            listOf(0 to 0, 0 to 1, 0 to 2, 1 to 0, 1 to 1, 1 to 2) to 2.0, // 2x3
            listOf(0 to 0, 0 to 1, 1 to 0, 1 to 1, 2 to 0, 2 to 1) to 2.0, // 3x2
            listOf(0 to 0, 1 to 0, 2 to 0, 2 to 1) to 2.2, // L-4
            listOf(0 to 0, 0 to 1, 0 to 2, 1 to 1) to 2.0  // T-4
        )
        for ((coords, initialWeight) in defaults) {
            val shape = BlockShape(coords.map { CellOffset(it.first, it.second) }).normalized()
            val key = shapeSignature(shape)
            shapeStats[key] = WeightedShape(key, shape, initialWeight)
        }
    }

    /**
     * 매 턴 새로 등장한 블록 세트를 관측해 세션 내 출현 빈도를 실시간 학습한다.
     */
    fun observeTurnBlocks(blocks: Map<Int, BlockShape>) {
        if (blocks.isEmpty()) return
        val turnSig = blocks.entries.sortedBy { it.key }
            .joinToString("|") { "${it.key}:${shapeSignature(it.value)}" }
        if (turnSig == lastObservedSignature) return
        lastObservedSignature = turnSig

        // 최근 패턴 반영 (약한 감쇠 후 새 관측 가중치 추가)
        for (entry in shapeStats.values) {
            entry.weight *= 0.96
        }
        for (block in blocks.values) {
            val norm = block.normalized()
            val key = shapeSignature(norm)
            val existing = shapeStats[key]
            if (existing != null) {
                existing.weight += 1.5
            } else {
                shapeStats[key] = WeightedShape(key, norm, 1.5)
            }
        }
    }

    fun isEasyPhase(board: Long): Boolean {
        val occupied = java.lang.Long.bitCount(board)
        return occupied <= 24
    }

    /**
     * 현재 보드 상태가 예측된 상위 6개 차기 블록에 대해 얼마나 많은
     * 줄 제거(특히 다중 줄 제거) 및 배치 가능성을 열어두는지 점수를 계산한다.
     */
    fun evaluateFutureClearPotential(
        board: Long,
        solver: BlockBlastSolver
    ): Double {
        val topPredicted = shapeStats.values
            .sortedByDescending { it.weight }
            .take(6)

        val totalWeight = topPredicted.sumOf { it.weight }.coerceAtLeast(1.0)
        var weightedScore = 0.0

        for (candidate in topPredicted) {
            val placements = solver.findAllValidPlacements(board, candidate.shape)
            if (placements.isEmpty()) {
                weightedScore -= (candidate.weight / totalWeight) * 40.0
                continue
            }

            var bestFutureCleared = 0
            var bestPostEmpty = 0
            for ((r, c) in placements) {
                val placed = solver.placeBlock(board, candidate.shape, r, c)
                val (afterBoard, cleared) = solver.clearLines(placed)
                val emptyAfter = 64 - java.lang.Long.bitCount(afterBoard)
                if (cleared > bestFutureCleared ||
                    (cleared == bestFutureCleared && emptyAfter > bestPostEmpty)
                ) {
                    bestFutureCleared = cleared
                    bestPostEmpty = emptyAfter
                }
            }

            // 다음 블록으로 다중 줄 삭제 또는 올클리어가 가능한 포석에 높은 점수 부여
            val clearBonus = when {
                bestFutureCleared >= 2 -> bestFutureCleared * bestFutureCleared * 35.0
                bestFutureCleared == 1 -> 22.0
                else -> 4.0
            }
            val allClearBonus = if (bestPostEmpty == 64) 200.0 else 0.0
            weightedScore += (candidate.weight / totalWeight) * (clearBonus + allClearBonus)
        }

        return weightedScore
    }

    private fun shapeSignature(shape: BlockShape): String {
        return shape.cells
            .sortedWith(compareBy({ it.dRow }, { it.dCol }))
            .joinToString(";") { "${it.dRow},${it.dCol}" }
    }
}
