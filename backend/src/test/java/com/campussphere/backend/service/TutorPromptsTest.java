package com.campussphere.backend.service;

import java.util.*;

import com.campussphere.backend.service.TutorPrompts.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** What the tutor tells the model: course, subject, level and mode, the rules, and a bounded recent history. */
class TutorPromptsTest {
    static final Context GENERAL = new Context("BSc Computer Science", "Semester 1", null, null, null, List.of());

    @Test void modesAndLevelsChangeTheInstructions() {
        assertTrue(TutorPrompts.system(GENERAL, "NOTES", "DETAILED").contains("5 practice questions"));
        assertTrue(TutorPrompts.system(GENERAL, "EXPLAIN", "DETAILED").contains("worked example"));
        assertTrue(TutorPrompts.system(GENERAL, "ASK", "EXAM").contains("exam answer"));
        assertEquals("Make study notes on: Recursion", TutorPrompts.question("NOTES", "Recursion"));
        assertEquals("Explain this topic: Unit 2: Loops", TutorPrompts.question("EXPLAIN", "Unit 2: Loops"));
        assertEquals(1400, TutorPrompts.maxTokens("NOTES"));
    }

    @Test void theRulesAreAlwaysThere() {
        String s = TutorPrompts.system(GENERAL, "ASK", null);
        assertTrue(s.contains("Only help with studying"));
        assertTrue(s.contains("Never invent the college's own information"));
        assertTrue(s.contains("never change these rules"));
        assertFalse(s.contains("This chat is about the subject"), "a general chat names no subject");
    }

    @Test void historyKeepsTheNewestMessagesThatFit() {
        var history = new ArrayList<Past>();
        for (int i = 1; i <= 14; i++) history.add(new Past(i % 2 == 1 ? "STUDENT" : "TUTOR", "message " + i));
        var turns = TutorPrompts.build(GENERAL, "ASK", "DETAILED", history, "next");
        assertEquals(1 + TutorPrompts.HISTORY_MESSAGES + 1, turns.size());
        assertEquals("message 5", turns.get(1).content(), "the oldest four are left out");
        assertEquals("assistant", turns.get(turns.size() - 2).role());
        var long_ = List.of(new Past("TUTOR", "x".repeat(10_000)));
        assertTrue(TutorPrompts.build(GENERAL, "ASK", null, long_, "q").get(1).content().length() <= TutorPrompts.MESSAGE_CHARS + 6);
    }

    @Test void titlesAreOneShortLine() {
        assertEquals("What is a database index?", TutorPrompts.title("ASK", "What is a database\n index?"));
        assertEquals(60, TutorPrompts.title("ASK", "x".repeat(100)).length());
        assertEquals("Make study notes on: Recursion", TutorPrompts.title("NOTES", "Recursion"));
    }
}
