package com.campussphere.app

import com.campussphere.app.data.remote.api.FacultyChoice
import com.campussphere.app.data.remote.api.FacultyOptionGroup
import com.campussphere.app.presentation.college.AssignClassesUi
import com.campussphere.app.presentation.college.batchDone
import com.campussphere.app.presentation.college.batchPlan
import com.campussphere.app.presentation.college.batchQuestion
import com.campussphere.app.presentation.college.groupLabel
import com.campussphere.app.presentation.college.joinNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssignClassesTest {
    private val group = FacultyOptionGroup(1, 2, "Msc.it", 3, "Academic Year 2026-27", 4, "Semester 9",
        listOf(FacultyChoice(10, "A", "A"), FacultyChoice(11, "B", "B")),
        listOf(FacultyChoice(20, "DOS", "Distributed Operating System"), FacultyChoice(21, "IP", "Image Processing")))

    @Test fun namesAndLabelsReadNaturally() {
        assertEquals("", joinNames(emptyList()))
        assertEquals("A", joinNames(listOf("A")))
        assertEquals("A and B", joinNames(listOf("A", "B")))
        assertEquals("A, B and C", joinNames(listOf("A", "B", "C")))
        assertEquals("Msc.it · Academic Year 2026-27 · Semester 9", groupLabel(group))
    }

    @Test fun popUpPlanAndResultSayWhatHappens() {
        assertEquals("birva patel will teach Distributed Operating System and Image Processing to classes A and B " +
            "(Msc.it · Academic Year 2026-27 · Semester 9).",
            batchQuestion("birva patel", group, listOf("A", "B"), listOf("Distributed Operating System", "Image Processing")))
        assertEquals("This faculty member will teach Image Processing to class A (Msc.it · Academic Year 2026-27 · Semester 9).",
            batchQuestion("", group, listOf("A"), listOf("Image Processing")))
        assertEquals("Krishna will teach Java Programming to Class A and Class B (Msc.it · Academic Year 2026-27 · Semester 9).",
            batchQuestion("Krishna", group, listOf("Class A", "Class B"), listOf("Java Programming")))
        assertEquals("Saves 4 assignments: 2 subjects in 2 classes.", batchPlan(2, 2))
        assertEquals("Saves 1 assignment: 1 subject in 1 class.", batchPlan(1, 1))
        assertEquals("4 assignments added for birva patel.", batchDone("birva patel", 4, 0))
        assertEquals("3 assignments added for birva patel. 1 was already there.", batchDone("birva patel", 3, 1))
        assertEquals("1 assignment added for birva patel. 2 were already there.", batchDone("birva patel", 1, 2))
        assertEquals("Nothing new: birva patel already teaches all of these.", batchDone("birva patel", 0, 4))
    }

    @Test fun saveNeedsACourseAClassAndASubject() {
        val empty = AssignClassesUi(loading = false, groups = listOf(group))
        assertEquals("Choose the course, year and semester.", empty.problem)
        assertEquals("Tick at least one class.", empty.copy(group = 0).problem)
        assertEquals("Tick at least one subject.", empty.copy(group = 0, classes = setOf(10)).problem)
        assertNull(empty.copy(group = 0, classes = setOf(10), subjects = setOf(20)).problem)
    }
}
