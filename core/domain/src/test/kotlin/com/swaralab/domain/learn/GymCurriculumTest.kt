package com.swaralab.domain.learn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GymCurriculumTest {
    @Test
    fun fivePracticeLevelsFromFoundationToIntegration() {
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
        assertFalse(GymCurriculum.isLevelUnlocked(0, setOf(-1)))
        assertFalse(GymCurriculum.isLevelUnlocked(6, setOf(1, 2, 3, 4, 5)))
    }

    @Test
    fun currentLevelPicksTheFirstUnlockedIncompleteLevel() {
        assertEquals(1, GymCurriculum.currentLevel(emptySet()))
        assertEquals(2, GymCurriculum.currentLevel(setOf(1)))
        assertEquals(3, GymCurriculum.currentLevel(setOf(1, 2)))
        assertEquals(5, GymCurriculum.currentLevel(setOf(1, 2, 3, 4)))
        // All done: keep polishing the final level.
        assertEquals(5, GymCurriculum.currentLevel(setOf(1, 2, 3, 4, 5)))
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

    @Test
    fun quickMatchTargetsMatchTheLevelAndRequireAFinishedRound() {
        val levelFour = GymCurriculum.dailyPlan(4).single { it.exercise == GymExercise.QUICK_MATCH }
        val levelFive = GymCurriculum.dailyPlan(5).single { it.exercise == GymExercise.QUICK_MATCH }
        assertFalse(levelFour.isComplete(GymStepResult(quickMatchFinished = true, quickMatchScore = 7)))
        assertTrue(levelFour.isComplete(GymStepResult(quickMatchFinished = true, quickMatchScore = 8)))
        assertFalse(levelFive.isComplete(GymStepResult(quickMatchFinished = true, quickMatchScore = 11)))
        assertTrue(levelFive.isComplete(GymStepResult(quickMatchFinished = true, quickMatchScore = 12)))
        // An early stop, even with enough matches, is not a finished 60-second round.
        assertFalse(levelFive.isComplete(GymStepResult(quickMatchScore = 20)))
    }

    @Test
    fun targetsUseTheCorrectSignalAndBoundary() {
        val steps = GymCurriculum.levels.flatMap { it.steps }
        steps.forEach { assertFalse(it.isComplete(GymStepResult())) }
        val beat = steps.first { it.exercise == GymExercise.BEAT }
        assertFalse(beat.isComplete(GymStepResult(beatOnsets = 7, beatAccuracy = 1f)))
        assertFalse(beat.isComplete(GymStepResult(beatOnsets = 8, beatAccuracy = 0.69f)))
        assertTrue(beat.isComplete(GymStepResult(beatOnsets = 8, beatAccuracy = 0.7f)))
        val hold = steps.first { it.exercise == GymExercise.HOLD_NOTE }
        assertFalse(hold.isComplete(GymStepResult(sustainMs = 5_999L)))
        assertTrue(hold.isComplete(GymStepResult(sustainMs = 6_000L)))
        val slide = steps.first { it.exercise == GymExercise.SLIDE }
        assertFalse(slide.isComplete(GymStepResult(slideReps = 1)))
        assertTrue(slide.isComplete(GymStepResult(slideReps = 2)))
        val breath = steps.first { it.exercise == GymExercise.BREATH }
        assertFalse(breath.isComplete(GymStepResult(tunePassed = true)))
        assertTrue(breath.isComplete(GymStepResult(breathDone = true)))
    }

    @Test
    fun consecutiveTuningStepsRequireFreshResults() {
        var run = GuidedGymRun.start(1)
        run = run.advance(0, GymStepResult(breathDone = true))
        assertEquals(GymExercise.TUNE_SA, run.step!!.exercise)
        val previousIndex = run.index
        run = run.advance(previousIndex, GymStepResult(tunePassed = true))
        assertEquals(2, run.index)
        assertEquals(GymExercise.TUNE_SA, run.step!!.exercise)
        assertEquals(run, run.advance(previousIndex, GymStepResult(tunePassed = true)))
        assertEquals(run, run.advance(run.index, GymStepResult()))
        assertTrue(run.advance(run.index, GymStepResult(tunePassed = true)).complete)
    }

    @Test
    fun completedRunRetainsItsOriginalPlanAndCannotAdvanceAgain() {
        val started = GuidedGymRun.start(1)
        var run = started.advance(0, GymStepResult(breathDone = true))
        run = run.advance(1, GymStepResult(tunePassed = true))
        run = run.advance(2, GymStepResult(tunePassed = true))
        assertTrue(run.complete)
        assertEquals(null, run.step)
        assertEquals(started.plan, run.plan)
        assertEquals(1, run.level)
        assertEquals(run, run.advance(run.index, GymStepResult(tunePassed = true)))

        val next = GuidedGymRun.start(GymCurriculum.currentLevel(setOf(run.level)))
        assertEquals(2, next.level)
        assertEquals(0, next.index)
        assertFalse(next.complete)
        assertEquals(started, GuidedGymRun.start(1)) // Stop/start also begins with a fresh plan.
    }

    @Test
    fun finalCompletionDoesNotAdvertiseANonexistentLevel() {
        assertTrue(GymCurriculum.completionMessage(4).contains("Level 5 is unlocked"))
        val message = GymCurriculum.completionMessage(5)
        assertFalse(message.contains("Level 6"))
        assertFalse(message.contains("unlocked"))
        assertTrue(message.contains("practice complete"))
    }

    @Test
    fun coachingHintGuidesIncompleteStepsAndClearsWhenDone() {
        val tune = GymCurriculum.levels[0].steps.first { it.exercise == GymExercise.TUNE_SA }
        assertTrue(GymCurriculum.coachingHint(tune, GymStepResult())!!.contains("green band"))
        assertEquals(null, GymCurriculum.coachingHint(tune, GymStepResult(tunePassed = true)))

        val beat = GymCurriculum.levels[3].steps.first { it.exercise == GymExercise.BEAT }
        val early = GymCurriculum.coachingHint(beat, GymStepResult(beatOnsets = 3, beatAccuracy = 1f))
        assertTrue(early!!.contains("more onsets"))
        val drifting = GymCurriculum.coachingHint(beat, GymStepResult(beatOnsets = 8, beatAccuracy = 0.5f))
        assertTrue(drifting!!.contains("70%"))
        assertEquals(
            null,
            GymCurriculum.coachingHint(beat, GymStepResult(beatOnsets = 8, beatAccuracy = 0.7f)),
        )
    }
}
