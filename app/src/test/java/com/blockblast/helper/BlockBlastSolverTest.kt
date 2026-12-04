package com.blockblast.helper

import com.blockblast.helper.model.BlockShape
import com.blockblast.helper.model.CellOffset
import com.blockblast.helper.solver.BlockBlastSolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockBlastSolverTest {

    private val solver = BlockBlastSolver()

    @Test
    fun `선행 블록으로 줄을 지워야만 후속 3x3 블록을 놓을 수 있는 난제를 해결한다`() {
        val grid = Array(8) { BooleanArray(8) }
        for (c in 0..6) grid[0][c] = true
        for (r in 1..2) {
            for (c in 3..7) grid[r][c] = true
        }
        for (r in 3..7) {
            for (c in 0..7 step 2) grid[r][c] = true
        }

        val board = solver.boardFromGrid(grid)
        val singleDot = BlockShape(listOf(CellOffset(0, 0)))
        val bigSquare3x3 = BlockShape(
            (0 until 3).flatMap { r -> (0 until 3).map { c -> CellOffset(r, c) } }
        )
        val line1x2 = BlockShape(listOf(CellOffset(0, 0), CellOffset(0, 1)))

        val blocks = mapOf(
            0 to bigSquare3x3,
            1 to singleDot,
            2 to line1x2
        )

        val result = solver.solve(board, blocks)
        assertNotNull("3블록을 모두 배치할 수 있는 해를 찾아야 함", result)
        assertEquals(3, result!!.steps.size)
        assertEquals(1, result.steps[0].slotIndex)
        assertTrue(result.totalLinesCleared >= 1)
    }

    @Test
    fun `필드 위 블록을 전부 지우는 올클리어 배치를 최우선으로 선택한다`() {
        val grid = Array(8) { BooleanArray(8) }
        // 0행의 0..5열만 채워져 있고, 1x2 블록으로 0행을 완성하면 보드가 0칸(올클리어)이 되는 상황
        for (c in 0..5) grid[0][c] = true
        val board = solver.boardFromGrid(grid)

        val line1x2 = BlockShape(listOf(CellOffset(0, 0), CellOffset(0, 1)))
        val blocks = mapOf(0 to line1x2)

        val result = solver.solve(board, blocks)
        assertNotNull(result)
        assertEquals(0, result!!.steps[0].boardRow)
        assertEquals(6, result.steps[0].boardCol)
        assertEquals(1, result.totalLinesCleared)
    }
}
