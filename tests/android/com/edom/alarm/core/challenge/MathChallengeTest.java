package com.edom.alarm.core.challenge;

import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertEquals;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertFalse;
import static com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport.assertTrue;

import com.edom.alarm.core.scheduler.AlarmDeliveryTestSupport;
import java.util.Random;

public final class MathChallengeTest {

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite("MathChallengeTest", MathChallengeTest::run));
    }

    private static void run() {
        testDefaults();
        testEasyProblemGenerationAndRange();
        testMediumProblemGenerationAndRange();
        testNormalizeDifficulty();
        testVerifyAnswers();
    }

    private static void testDefaults() {
        assertFalse(MathChallenge.DEFAULT_ENABLED, "math challenge must default to disabled");
        assertEquals(MathChallenge.DIFFICULTY_EASY, MathChallenge.DEFAULT_DIFFICULTY,
                "default math challenge difficulty must be Easy");
    }

    private static void testEasyProblemGenerationAndRange() {
        Random rng = new Random(42L);
        for (int i = 0; i < 100; i++) {
            MathChallenge.Problem problem = MathChallenge.generateProblem(
                    MathChallenge.DIFFICULTY_EASY, rng);
            assertEquals(MathChallenge.DIFFICULTY_EASY, problem.difficulty,
                    "Easy problem must report Easy difficulty");
            assertTrue(problem.question.endsWith(" = ?"), "Easy question must end with ' = ?'");
            String[] parts = problem.question.replace(" = ?", "").split(" \\+ ");
            assertEquals(2, parts.length, "Easy question must be a + b");
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            assertTrue(a >= 20 && a <= 99, "Easy operand a must be in 20..99");
            assertTrue(b >= 10 && b <= 49, "Easy operand b must be in 10..49");
            assertEquals(a + b, problem.answer, "Easy answer must equal a + b");
        }
    }

    private static void testMediumProblemGenerationAndRange() {
        Random rng = new Random(99L);
        for (int i = 0; i < 100; i++) {
            MathChallenge.Problem problem = MathChallenge.generateProblem(
                    MathChallenge.DIFFICULTY_MEDIUM, rng);
            assertEquals(MathChallenge.DIFFICULTY_MEDIUM, problem.difficulty,
                    "Medium problem must report Medium difficulty");
            assertTrue(problem.question.endsWith(" = ?"), "Medium question must end with ' = ?'");
            String[] parts = problem.question.replace(" = ?", "").split(" × ");
            assertEquals(2, parts.length, "Medium question must be a × b");
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            assertTrue(a >= 6 && a <= 15, "Medium operand a must be in 6..15");
            assertTrue(b >= 6 && b <= 12, "Medium operand b must be in 6..12");
            assertEquals(a * b, problem.answer, "Medium answer must equal a * b");
        }
    }

    private static void testNormalizeDifficulty() {
        assertEquals(MathChallenge.DIFFICULTY_EASY, MathChallenge.normalizeDifficulty(0),
                "0 normalizes to Easy");
        assertEquals(MathChallenge.DIFFICULTY_EASY, MathChallenge.normalizeDifficulty(1),
                "1 stays Easy");
        assertEquals(MathChallenge.DIFFICULTY_MEDIUM, MathChallenge.normalizeDifficulty(2),
                "2 stays Medium");
        assertEquals(MathChallenge.DIFFICULTY_EASY, MathChallenge.normalizeDifficulty(99),
                "unsupported difficulty normalizes to Easy");
    }

    private static void testVerifyAnswers() {
        MathChallenge.Problem problem = new MathChallenge.Problem("42 + 17 = ?", 59,
                MathChallenge.DIFFICULTY_EASY);
        assertTrue(MathChallenge.verify(problem, 59), "correct integer answer passes");
        assertFalse(MathChallenge.verify(problem, 58), "wrong integer answer fails");
        assertTrue(MathChallenge.verify(problem, "59"), "exact string answer passes");
        assertTrue(MathChallenge.verify(problem, "  59 \n"), "whitespace-trimmed answer passes");
        assertFalse(MathChallenge.verify(problem, "60"), "wrong string answer fails");
        assertFalse(MathChallenge.verify(problem, ""), "empty string fails");
        assertFalse(MathChallenge.verify(problem, "   "), "blank string fails");
        assertFalse(MathChallenge.verify(problem, "abc"), "non-numeric string fails");
        assertFalse(MathChallenge.verify(problem, "99999999999999999999"), "overflow string fails");
        assertFalse(MathChallenge.verify(problem, (String) null), "null input fails");
        assertFalse(MathChallenge.verify(null, 59), "null problem fails for int");
        assertFalse(MathChallenge.verify(null, "59"), "null problem fails for String");
    }
}
