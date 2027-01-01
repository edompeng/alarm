package com.edom.alarm.core.challenge;

import java.security.SecureRandom;
import java.util.Objects;
import java.util.Random;

/**
 * Pure-Java arithmetic challenge helper modeled on {@code math_challenge_strategy.cc}.
 *
 * <p>Kept free of Android framework dependencies so the Java-only APK build needs no JNI
 * and host JVM policy tests can verify problem generation and answer checking directly.
 */
public final class MathChallenge {

    public static final String KEY_ENABLED = "math_challenge_enabled";
    public static final boolean DEFAULT_ENABLED = false;
    public static final String KEY_DIFFICULTY = "math_challenge_difficulty";

    public static final int DIFFICULTY_EASY = 1;
    public static final int DIFFICULTY_MEDIUM = 2;
    public static final int DEFAULT_DIFFICULTY = DIFFICULTY_EASY;

    private static final SecureRandom DEFAULT_RANDOM = new SecureRandom();

    private MathChallenge() {}

    /** Immutable arithmetic problem presented to the user before dismissing an alarm. */
    public static final class Problem {
        public final String question;
        public final int answer;
        public final int difficulty;

        public Problem(String question, int answer, int difficulty) {
            this.question = Objects.requireNonNull(question, "question");
            this.answer = answer;
            this.difficulty = normalizeDifficulty(difficulty);
        }
    }

    /** Clamps any unsupported difficulty value to {@link #DIFFICULTY_EASY}. */
    public static int normalizeDifficulty(int difficulty) {
        return difficulty == DIFFICULTY_MEDIUM ? DIFFICULTY_MEDIUM : DIFFICULTY_EASY;
    }

    /** Generates a new Easy or Medium arithmetic problem using a secure random source. */
    public static Problem generateProblem(int difficulty) {
        return generateProblem(difficulty, DEFAULT_RANDOM);
    }

    /** Generates a deterministic Easy or Medium arithmetic problem using {@code random}. */
    public static Problem generateProblem(int difficulty, Random random) {
        Random rng = random != null ? random : DEFAULT_RANDOM;
        int normalized = normalizeDifficulty(difficulty);
        if (normalized == DIFFICULTY_MEDIUM) {
            // Medium: a x b (6..15 x 6..12)
            int a = 6 + rng.nextInt(10);
            int b = 6 + rng.nextInt(7);
            return new Problem(a + " × " + b + " = ?", a * b, DIFFICULTY_MEDIUM);
        }
        // Easy: a + b (20..99 + 10..49)
        int a = 20 + rng.nextInt(80);
        int b = 10 + rng.nextInt(40);
        return new Problem(a + " + " + b + " = ?", a + b, DIFFICULTY_EASY);
    }

    /** Returns {@code true} when {@code userAnswer} matches {@code problem.answer}. */
    public static boolean verify(Problem problem, int userAnswer) {
        return problem != null && problem.answer == userAnswer;
    }

    /**
     * Parses a user-entered string (ignoring surrounding whitespace) and verifies it
     * against {@code problem.answer}. Rejects empty, non-numeric, or overflowing input.
     */
    public static boolean verify(Problem problem, String rawInput) {
        if (problem == null || rawInput == null) {
            return false;
        }
        String trimmed = rawInput.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        try {
            return problem.answer == Integer.parseInt(trimmed);
        } catch (NumberFormatException invalid) {
            return false;
        }
    }
}
