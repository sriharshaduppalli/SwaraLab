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

/** A practice target, not a validated assessment of singing ability. */
data class CurriculumStep(
    val exercise: GymExercise,
    val tonicHz: Double? = null,
    val targetText: String,
    val quickMatchTarget: Int = 8,
) {
    fun isComplete(result: GymStepResult): Boolean = when (exercise) {
        GymExercise.TUNE_SA -> result.tunePassed
        GymExercise.SARGAM -> result.sargamDone
        GymExercise.BEAT -> result.beatOnsets >= 8 && result.beatAccuracy >= 0.7f
        GymExercise.QUICK_MATCH -> result.quickMatchFinished && result.quickMatchScore >= quickMatchTarget
        GymExercise.SLIDE -> result.slideReps >= 2
        GymExercise.HOLD_NOTE -> result.sustainMs >= 6_000L
        GymExercise.BREATH -> result.breathDone
    }
}

data class GymStepResult(
    val tunePassed: Boolean = false,
    val sargamDone: Boolean = false,
    val beatOnsets: Int = 0,
    val beatAccuracy: Float = 0f,
    val quickMatchFinished: Boolean = false,
    val quickMatchScore: Int = 0,
    val slideReps: Int = 0,
    val sustainMs: Long = 0L,
    val breathDone: Boolean = false,
)

/** Snapshot the plan for the whole run, including its completed recap. */
@ConsistentCopyVisibility
data class GuidedGymRun private constructor(
    val level: Int,
    val plan: List<CurriculumStep>,
    val index: Int = 0,
) {
    val step: CurriculumStep? get() = plan.getOrNull(index)
    val complete: Boolean get() = index == plan.size

    /** A delayed result from an earlier step must not advance a later step. */
    fun advance(stepIndex: Int, result: GymStepResult): GuidedGymRun =
        if (stepIndex == index && step?.isComplete(result) == true) copy(index = index + 1) else this

    companion object {
        fun start(level: Int): GuidedGymRun {
            require(GymCurriculum.levelByNumber(level) != null)
            return GuidedGymRun(level, GymCurriculum.dailyPlan(level))
        }
    }
}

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
                CurriculumStep(GymExercise.BREATH, targetText = "Follow three 4·4·4 cycles (36s)"),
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
                CurriculumStep(GymExercise.SLIDE, tonicHz = 261.626, targetText = "Reach Pa and return to Sa twice"),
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
            title = "Integration",
            focus = "Endurance and control together",
            steps = listOf(
                CurriculumStep(GymExercise.HOLD_NOTE, tonicHz = 261.626, targetText = "Hold steady for 6 seconds"),
                CurriculumStep(GymExercise.QUICK_MATCH, targetText = "Match 12 notes in the 60s round", quickMatchTarget = 12),
                CurriculumStep(GymExercise.SARGAM, tonicHz = 220.0, targetText = "Full ladder on a lower Sa"),
            ),
        ),
    )

    fun levelByNumber(level: Int): CurriculumLevel? =
        levels.firstOrNull { it.level == level }

    /** Level 1 is always open; level N+1 opens when level N is completed. */
    fun isLevelUnlocked(level: Int, completedLevels: Set<Int>): Boolean =
        levelByNumber(level) != null && (level == 1 || completedLevels.contains(level - 1))

    fun completionMessage(level: Int): String =
        if (levelByNumber(level + 1) != null) {
            "Level $level practice complete! Level ${level + 1} is unlocked."
        } else {
            "Level $level practice complete! You've finished all five guided levels — repeat them to keep practicing."
        }

    /**
     * Next-action coaching while a curriculum step is incomplete.
     * Returns null once the step's pass condition is met.
     */
    fun coachingHint(step: CurriculumStep, result: GymStepResult): String? {
        if (step.isComplete(result)) return null
        return when (step.exercise) {
            GymExercise.BREATH ->
                "Breathe with the pacer: inhale 4 · hold 4 · exhale 4. Finish three full cycles."
            GymExercise.TUNE_SA -> when {
                !result.tunePassed ->
                    "Match the drone and hold Sa inside the green band for about 1.5 seconds. Use headphones so the drone does not fool the mic."
                else -> null
            }
            GymExercise.SARGAM ->
                "Climb one swara at a time. Hear the target, then hold each note until it locks before moving on."
            GymExercise.BEAT -> when {
                result.beatOnsets < 8 ->
                    "Tap “ta” on each click. Need ${8 - result.beatOnsets} more onsets inside the window."
                result.beatAccuracy < 0.7f ->
                    "You are close — land closer to the click. Aim for 70% on-beat (now ${(result.beatAccuracy * 100).toInt()}%)."
                else -> "Keep landing on the click until the step clears."
            }
            GymExercise.QUICK_MATCH -> when {
                !result.quickMatchFinished ->
                    "Finish the full 60-second round. Match at least ${step.quickMatchTarget} notes before time runs out."
                result.quickMatchScore < step.quickMatchTarget ->
                    "Round done with ${result.quickMatchScore}. Need ${step.quickMatchTarget} matches — start another round."
                else -> null
            }
            GymExercise.SLIDE ->
                "Slide Sa → Pa → Sa smoothly. Complete ${2 - result.slideReps.coerceIn(0, 2)} more full trip${if (result.slideReps >= 1) "" else "s"}."
            GymExercise.HOLD_NOTE -> {
                val remainSec = ((6_000L - result.sustainMs.coerceAtLeast(0L)) / 1000.0).coerceAtLeast(0.1)
                "Hold one steady note for 6 seconds without drifting. About ${"%.1f".format(remainSec)}s still needed."
            }
        }
    }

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
            review.copy(targetText = "Review: ${review.targetText.lowercase()}")
        } else {
            CurriculumStep(GymExercise.BREATH, targetText = "Review: settle the breath with 4·4·4")
        }
        if (steps.none { it.exercise == reviewStep.exercise }) steps.add(0, reviewStep)
        return steps
    }
}
