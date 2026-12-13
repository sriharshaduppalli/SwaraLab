package com.swaralab.domain.learn

/**
 * The Voice Gym exercises, defined here in the domain so the curriculum can
 * reference them. The app module renders each one.
 */
enum class GymExercise(val label: String) {
    TUNE_SA("Match the Sa"),
    SARGAM("Sargam Ladder"),
    BEAT("Sing in Beat"),
    QUICK_MATCH("Quick Match · 60s"),
    SLIDE("Sa–Pa–Sa Slide"),
    HOLD_NOTE("Hold the Note"),
    BREATH("4·4·4 Breath"),
}

/** One exercise inside a curriculum level, with its pass bar for the singer. */
data class CurriculumStep(
    val exercise: GymExercise,
    val tonicHz: Double? = null,
    val targetText: String,
)

/** A curriculum level: an ordered set of steps that unlocks the next level. */
data class CurriculumLevel(
    val level: Int,
    val title: String,
    val focus: String,
    val steps: List<CurriculumStep>,
)

/**
 * The structured learning path — Padhanisa-style sequenced curriculum, built
 * on top of the free Voice Gym exercises. Level N+1 unlocks when level N is
 * completed; the daily riyaaz plan walks the current level plus one review
 * step from the previous level.
 */
object GymCurriculum {
    val levels: List<CurriculumLevel> = listOf(
        CurriculumLevel(
            level = 1,
            title = "Foundation",
            focus = "Calm breath and a steady center",
            steps = listOf(
                CurriculumStep(GymExercise.BREATH, targetText = "Finish one 4·4·4 breathing cycle"),
                CurriculumStep(GymExercise.TUNE_SA, tonicHz = 261.626, targetText = "Hold the Sa steady for 1.5s"),
                CurriculumStep(GymExercise.TUNE_SA, tonicHz = 293.665, targetText = "Hold a higher Sa steady"),
            ),
        ),
        CurriculumLevel(
            level = 2,
            title = "Sur Control",
            focus = "Sing the scale in tune",
            steps = listOf(
                CurriculumStep(GymExercise.SARGAM, tonicHz = 261.626, targetText = "Climb the full sargam ladder"),
                CurriculumStep(GymExercise.TUNE_SA, tonicHz = 220.0, targetText = "Hold a lower Sa steady"),
            ),
        ),
        CurriculumLevel(
            level = 3,
            title = "Range",
            focus = "Smooth connection across the voice",
            steps = listOf(
                CurriculumStep(GymExercise.SLIDE, tonicHz = 261.626, targetText = "Complete 2 smooth slides"),
                CurriculumStep(GymExercise.SARGAM, tonicHz = 293.665, targetText = "Climb the ladder on a higher Sa"),
            ),
        ),
        CurriculumLevel(
            level = 4,
            title = "Taal",
            focus = "Land on the beat, every beat",
            steps = listOf(
                CurriculumStep(GymExercise.BEAT, targetText = "8 taps at 70% on-beat or better"),
                CurriculumStep(GymExercise.QUICK_MATCH, targetText = "Match 8 notes in the 60s round"),
            ),
        ),
        CurriculumLevel(
            level = 5,
            title = "Mastery",
            focus = "Endurance and control together",
            steps = listOf(
                CurriculumStep(GymExercise.HOLD_NOTE, tonicHz = 261.626, targetText = "Hold steady for 6 seconds"),
                CurriculumStep(GymExercise.QUICK_MATCH, targetText = "Match 12 notes in the 60s round"),
                CurriculumStep(GymExercise.SARGAM, tonicHz = 220.0, targetText = "Full ladder on a lower Sa"),
            ),
        ),
    )

    fun levelByNumber(level: Int): CurriculumLevel? =
        levels.firstOrNull { it.level == level }

    /** Level 1 is always open; level N+1 opens when level N is completed. */
    fun isLevelUnlocked(level: Int, completedLevels: Set<Int>): Boolean =
        level == 1 || completedLevels.contains(level - 1)

    /** The next level to practice: the first unlocked-and-incomplete level. */
    fun currentLevel(completedLevels: Set<Int>): Int =
        levels.firstOrNull { it.level !in completedLevels && isLevelUnlocked(it.level, completedLevels) }?.level
            ?: levels.last().level

    /**
     * Today's riyaaz plan: the current level's steps, plus one review step
     * from the previous level (or a settling breath) at the start.
     */
    fun dailyPlan(currentLevel: Int): List<CurriculumStep> {
        val level = levelByNumber(currentLevel) ?: levels.first()
        val steps = level.steps.toMutableList()
        val previous = levelByNumber(currentLevel - 1)
        val review = previous?.steps?.firstOrNull()
        val reviewStep = if (review != null) {
            CurriculumStep(review.exercise, review.tonicHz, "Review: ${review.targetText.lowercase()}")
        } else {
            CurriculumStep(GymExercise.BREATH, targetText = "Review: settle the breath with 4·4·4")
        }
        if (steps.none { it.exercise == reviewStep.exercise }) steps.add(0, reviewStep)
        return steps
    }
}
