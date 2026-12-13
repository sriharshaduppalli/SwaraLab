package com.swaralab.domain.learn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GymCurriculumTest {
    @Test
    fun fiveLevelsFromFoundationToMastery() {
        assertEquals(5, GymCurriculum.levels.size)
        assertEquals(listOf(1, 2, 3, 4, 5), GymCurriculum.levels.map { it.level })
        GymCurriculum.levels.forEach { level ->
            assertTrue("level ${level.level} needs steps", level.steps.isNotEmpty())
            assertTrue("level ${level.level} needs a title", level.title.isNotBlank())
        }
    }

    @Test
    fun levelOneIsAlwaysUnlockedHigherLevelsNeedThePreviousOne() {
        val done = emptySet<Int>()
        assertTrue(GymCurriculum.isLevelUnlocked(1, done))
        assertFalse(GymCurriculum.isLevelUnlocked(2, done))
        assertTrue(GymCurriculum.isLevelUnlocked(2, setOf(1)))
        assertFalse(GymCurriculum.isLevelUnlocked(3, setOf(1)))
        assertTrue(GymCurriculum.isLevelUnlocked(3, setOf(1, 2)))
    }

    @Test
    fun currentLevelPicksTheFirstUnlockedIncompleteLevel() {
        assertEquals(1, GymCurriculum.currentLevel(emptySet()))
        assertEquals(2, GymCurriculum.currentLevel(setOf(1)))
        assertEquals(3, GymCurriculum.currentLevel(setOf(1, 2)))
        // All done: keep polishing the final level.
        assertEquals(5, GymCurriculum.currentLevel(setOf(1, 2, 3, 4)))
    }

    @Test
    fun dailyPlanPrependsAReviewStepFromThePreviousLevel() {
        val plan = GymCurriculum.dailyPlan(2)
        assertEquals("review step comes first and reviews level 1 work", GymExercise.BREATH, plan.first().exercise)
        assertTrue(plan.first().targetText.startsWith("Review:"))
        // The rest is the level's own steps.
        assertEquals(GymCurriculum.levelByNumber(2)!!.steps.size + 1, plan.size)
    }

    @Test
    fun dailyPlanForLevelOneReviewsTheBreath() {
        val plan = GymCurriculum.dailyPlan(1)
        // Level 1 already opens with the breathing step — no extra review needed.
        assertEquals(GymExercise.BREATH, plan.first().exercise)
        assertEquals(GymCurriculum.levelByNumber(1)!!.steps.size, plan.size)
    }

    @Test
    fun curriculumStepsCoverEveryExerciseAcrossTheJourney() {
        val all = GymCurriculum.levels.flatMap { it.steps }.map { it.exercise }.toSet()
        assertEquals(
            "every gym exercise should appear in the curriculum",
            GymExercise.entries.toSet(),
            all,
        )
    }
}
