package com.campussphere.app

import com.campussphere.app.data.remote.api.QuickSetupApi
import com.campussphere.app.data.remote.dto.QuickSetupEntry
import com.campussphere.app.data.remote.dto.QuickSetupItem
import com.campussphere.app.data.remote.dto.QuickSetupRequest
import com.campussphere.app.data.remote.dto.QuickSetupResult
import com.campussphere.app.data.repository.QuickSetupRepository
import com.campussphere.app.data.repository.quickSetupMessage
import com.campussphere.app.presentation.college.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class QuickSetupTest {
    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() = Dispatchers.resetMain()

    @Test fun theCodeFollowsTheNameUntilTheAdminTypesOne() {
        var row = QuickRow().named("Computer Science")
        assertEquals("CS", row.code)
        row = row.coded("comp").named("Computer Science and IT")
        assertEquals("comp", row.code)
        assertTrue(row.codeEdited)
        // Clearing the code hands it back to the name.
        row = row.coded("").named("Physics")
        assertEquals("PHYSIC", row.code)
        // A name already written like a code stays as it is.
        assertEquals("FY-A", QuickRow().named("fy-a").code)
    }

    @Test fun onlyTheDepartmentIsNeededAndEmptyRowsAreLeftOut() {
        val form = QuickSetupForm(department = QuickRow().named("  BCA "), year = "2026-27", semester = "Sem 2",
            classes = listOf(QuickRow().named("A"), QuickRow(), QuickRow().named(" B ")),
            subjects = listOf(QuickRow().named("Java   Programming").coded("java 1")))
        val (request, problem) = quickSetupRequest(form)
        assertNull(problem)
        assertEquals(QuickSetupRequest("BCA", null, null, null, "2026-2027", 2,
            listOf(QuickSetupEntry("A"), QuickSetupEntry("B")), listOf(QuickSetupEntry("Java Programming", "JAVA-1"))), request)
    }

    @Test fun aSeparateCourseIsSentOnlyWhenTheSwitchIsOff() {
        val base = QuickSetupForm(department = QuickRow().named("Commerce"), course = QuickRow().named("B.Com Honours"))
        assertNull(quickSetupRequest(base).first!!.courseName)
        val separate = quickSetupRequest(base.copy(sameCourse = false)).first!!
        assertEquals("B.Com Honours", separate.courseName)
        assertNull("a made-up code is left to the server", separate.courseCode)
    }

    @Test fun problemsAreExplainedBeforeAnythingIsSent() {
        val ok = QuickSetupForm(department = QuickRow().named("BCA"))
        fun problem(form: QuickSetupForm) = quickSetupRequest(form).second
        assertEquals("Enter the department name.", problem(QuickSetupForm()))
        assertTrue(problem(ok.copy(sameCourse = false))!!.startsWith("Enter the course name"))
        assertEquals("Enter the academic year like 2026-2027.", problem(ok.copy(year = "2026-2028")))
        assertEquals("Enter a semester number from 1 to 99.", problem(ok.copy(semester = "0")))
        assertTrue(problem(ok.copy(department = QuickRow().named("BCA").coded("B@D")))!!.startsWith("Codes can use"))
        assertEquals("Two classes are named \"A\". Remove one of them.",
            problem(ok.copy(classes = listOf(QuickRow().named("A"), QuickRow().named(" a ")))))
        assertEquals("Names can be at most 150 characters.", problem(ok.copy(subjects = listOf(QuickRow().named("x".repeat(151))))))
        assertNull(problem(ok))
    }

    @Test fun theSummaryLineCountsWhatWillBeSaved() {
        val form = QuickSetupForm(department = QuickRow().named("BCA"), year = "2026-2027",
            classes = listOf(QuickRow().named("A")), subjects = listOf(QuickRow().named("Java"), QuickRow().named("Maths")))
        assertEquals("Saves: BCA · course BCA · 2026-2027 semester 1 · 1 class · 2 subjects.", planText(form))
        assertEquals("Saved. 7 added, 1 was already there and reused.", savedText(7, 1))
        assertEquals("Saved. 0 added, 8 were already there and reused.", savedText(0, 8))
        assertEquals("Saved. 3 added.", savedText(3, 0))
    }

    @Test
    fun missingSetupPopUpExplainsWhatIsMissing() {
        fun reason(step: com.campussphere.app.presentation.college.PickStep, vararg names: String?) =
            com.campussphere.app.presentation.college.missingSetupReason(step, names.getOrNull(0), names.getOrNull(1),
                names.getOrNull(2), names.getOrNull(3))
        assertEquals("The course \"distributed operating system\" has no subjects in Semester yet.",
            reason(com.campussphere.app.presentation.college.PickStep.SUBJECT, "msc.it", "distributed operating system", "Academic Year 2026-27", "Semester"))
        assertEquals("The course \"Msc.it\" has no classes in Academic Year 2026-27 yet.",
            reason(com.campussphere.app.presentation.college.PickStep.DIVISION, "msc.it", "Msc.it", "Academic Year 2026-27"))
        assertEquals("The department \"msc.it\" has no courses yet.", reason(com.campussphere.app.presentation.college.PickStep.PROGRAM, "msc.it"))
        assertEquals("This course has no semesters yet.", reason(com.campussphere.app.presentation.college.PickStep.SEMESTER))
        assertEquals("This college has no active departments yet.", reason(com.campussphere.app.presentation.college.PickStep.DEPARTMENT))
    }

    @Test
    fun facultyAssignmentPopUpAndMessage() {
        fun item(name: String) = com.campussphere.app.data.remote.dto.AcademicCatalogItem(1, "X", name)
        val chosen = com.campussphere.app.presentation.college.AssignmentSelection(
            item("BCA"), item("BCA"), item("2026-2027"), item("Semester 1"), item("A"), item("Java Programming"))
        assertEquals("Krishna will teach Java Programming to A (BCA · 2026-2027 · Semester 1).",
            com.campussphere.app.presentation.college.assignmentQuestion("Krishna", chosen))
        assertEquals("Java Programming in A assigned to Krishna.",
            com.campussphere.app.presentation.college.assignedMessage("Krishna", chosen))
        assertEquals("This faculty member will teach this subject to this class.",
            com.campussphere.app.presentation.college.assignmentQuestion("",
                com.campussphere.app.presentation.college.AssignmentSelection()))
    }

    @Test fun savingShowsTheResultAndErrorsKeepTheForm() {
        val bca = QuickSetupItem(1, "BCA", "BCA", true)
        val saved = QuickSetupResult(bca, bca, QuickSetupItem(2, "2026-2027", "Academic Year 2026-27", false),
            QuickSetupItem(3, "1", "Semester 1", true), listOf(QuickSetupItem(4, "A", "A", true)), emptyList())
        var answer: Response<QuickSetupResult> = Response.success(201, saved)
        val sent = mutableListOf<QuickSetupRequest>()
        val api = object : QuickSetupApi {
            override suspend fun create(authorization: String, input: QuickSetupRequest): Response<QuickSetupResult> {
                sent += input
                return answer
            }
        }
        val lost = mutableListOf<Int>()
        val model = QuickSetupViewModel(QuickSetupRepository(api), { "Bearer t" }, { lost += it })

        model.save()
        assertEquals("Enter the department name.", model.state.value.error)
        assertTrue(sent.isEmpty())

        model.departmentName("BCA")
        model.className(0, "A")
        answer = Response.error(409, """{"code":"DEPARTMENT_INACTIVE"}""".toResponseBody())
        model.save()
        assertTrue(model.state.value.error!!.startsWith("This department is inactive"))
        assertEquals("BCA", model.state.value.form.department.name)
        assertNull(model.state.value.result)

        answer = Response.success(201, saved)
        model.save()
        assertEquals(saved, model.state.value.result)
        assertFalse(model.state.value.busy)
        model.addMore()
        assertNull(model.state.value.result)
        assertEquals("BCA", model.state.value.form.department.name)
        assertEquals(listOf(QuickRow()), model.state.value.form.classes)

        answer = Response.error(401, "{}".toResponseBody())
        model.save()
        assertEquals(listOf(401), lost)
        assertEquals(3, sent.size)
    }

    @Test fun rowsCanBeAddedAndRemovedButOneAlwaysStays() {
        val model = QuickSetupViewModel(QuickSetupRepository(object : QuickSetupApi {
            override suspend fun create(authorization: String, input: QuickSetupRequest) = error("not called")
        }), { "" }, {})
        model.addSubject(); model.subjectName(1, "Maths")
        assertEquals(2, model.state.value.form.subjects.size)
        model.removeSubject(0); model.removeSubject(0)
        assertEquals(listOf(QuickRow()), model.state.value.form.subjects)
        repeat(40) { model.addClass() }
        assertEquals(QUICK_MAX_CLASSES, model.state.value.form.classes.size)
    }

    @Test fun conflictMessagesSayWhatToChange() {
        assertTrue(quickSetupMessage(409, "PROGRAM_CODE_CONFLICT").contains("course code"))
        assertTrue(quickSetupMessage(409, "SUBJECT_CONFLICT").contains("code you typed"))
        assertTrue(quickSetupMessage(500, null).contains("Nothing was saved"))
    }
}
