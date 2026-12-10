package com.campussphere.app.presentation.college

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.campussphere.app.data.remote.dto.QuickSetupEntry
import com.campussphere.app.data.remote.dto.QuickSetupRequest
import com.campussphere.app.data.remote.dto.QuickSetupResult
import com.campussphere.app.data.repository.AcademicCatalogFailure
import com.campussphere.app.data.repository.QuickSetupRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

const val QUICK_MAX_CLASSES = 30
const val QUICK_MAX_SUBJECTS = 40

/** A name with its code. The code follows the name until the admin edits it. */
data class QuickRow(val name: String = "", val code: String = "", val codeEdited: Boolean = false) {
    fun named(text: String) = copy(name = text, code = if (codeEdited) code else suggestedCode(text))
    fun coded(text: String) = copy(code = text, codeEdited = text.isNotBlank())
}

data class QuickSetupForm(
    val department: QuickRow = QuickRow(),
    /** Most small colleges: the department is also the course. */
    val sameCourse: Boolean = true,
    val course: QuickRow = QuickRow(),
    val year: String = currentAcademicYear(),
    val semester: String = "1",
    val classes: List<QuickRow> = listOf(QuickRow()),
    val subjects: List<QuickRow> = listOf(QuickRow()),
)

data class QuickSetupUi(val form: QuickSetupForm = QuickSetupForm(), val busy: Boolean = false,
                        val error: String? = null, val result: QuickSetupResult? = null)

private val CODE = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,29}")

/** The request for the form, or the first problem to fix. Empty class and subject rows are left out. */
internal fun quickSetupRequest(form: QuickSetupForm): Pair<QuickSetupRequest?, String?> {
    fun problem(text: String) = null to text
    fun clean(text: String) = text.trim().replace(Regex("\\s+"), " ")
    // Only a code the admin typed is sent; otherwise the server makes it (and numbers it if it is taken).
    fun typedCode(row: QuickRow): String? = normalizedCode(row.code).takeIf { row.codeEdited && it.isNotEmpty() }

    val department = clean(form.department.name)
    if (department.isEmpty()) return problem("Enter the department name.")
    val course = clean(form.course.name)
    if (!form.sameCourse && course.isEmpty())
        return problem("Enter the course name, or switch on \"The course has the same name\".")
    val year = normalizedAcademicYear(form.year) ?: return problem("Enter the academic year like 2026-2027.")
    val semester = normalizedSemester(form.semester)?.toInt() ?: return problem("Enter a semester number from 1 to 99.")
    val classes = form.classes.filter { it.name.isNotBlank() }
    val subjects = form.subjects.filter { it.name.isNotBlank() }
    val named = listOf(form.department) + (if (form.sameCourse) emptyList() else listOf(form.course)) + classes + subjects
    if (named.any { clean(it.name).length > 150 }) return problem("Names can be at most 150 characters.")
    if (named.any { r -> typedCode(r)?.matches(CODE) == false })
        return problem("Codes can use letters, digits, - and _ (up to 30), for example CS or BSC-CS. Clear a code to get one made for you.")
    fun duplicate(rows: List<QuickRow>) = rows.groupBy { clean(it.name).lowercase() }.values.firstOrNull { it.size > 1 }?.first()
    duplicate(classes)?.let { return problem("Two classes are named \"${clean(it.name)}\". Remove one of them.") }
    duplicate(subjects)?.let { return problem("Two subjects are named \"${clean(it.name)}\". Remove one of them.") }
    return QuickSetupRequest(
        departmentName = department,
        departmentCode = typedCode(form.department),
        courseName = if (form.sameCourse) null else course,
        courseCode = if (form.sameCourse) null else typedCode(form.course),
        academicYear = year,
        semester = semester,
        classes = classes.map { QuickSetupEntry(clean(it.name), typedCode(it)) },
        subjects = subjects.map { QuickSetupEntry(clean(it.name), typedCode(it)) },
    ) to null
}

class QuickSetupViewModel(
    private val repository: QuickSetupRepository,
    private val authorization: () -> String,
    private val accessLost: (Int) -> Unit,
) : ViewModel() {
    private val mutableState = MutableStateFlow(QuickSetupUi())
    val state = mutableState.asStateFlow()

    private fun edit(change: (QuickSetupForm) -> QuickSetupForm) {
        if (mutableState.value.busy) return
        mutableState.update { it.copy(form = change(it.form), error = null) }
    }

    fun departmentName(text: String) = edit { it.copy(department = it.department.named(text)) }
    fun departmentCode(text: String) = edit { it.copy(department = it.department.coded(text)) }
    fun sameCourse(same: Boolean) = edit { it.copy(sameCourse = same) }
    fun courseName(text: String) = edit { it.copy(course = it.course.named(text)) }
    fun courseCode(text: String) = edit { it.copy(course = it.course.coded(text)) }
    fun year(text: String) = edit { it.copy(year = text) }
    fun semester(text: String) = edit { it.copy(semester = text) }

    fun className(index: Int, text: String) = edit { it.copy(classes = it.classes.change(index) { row -> row.named(text) }) }
    fun classCode(index: Int, text: String) = edit { it.copy(classes = it.classes.change(index) { row -> row.coded(text) }) }
    fun addClass() = edit { if (it.classes.size < QUICK_MAX_CLASSES) it.copy(classes = it.classes + QuickRow()) else it }
    fun removeClass(index: Int) = edit { it.copy(classes = it.classes.without(index)) }

    fun subjectName(index: Int, text: String) = edit { it.copy(subjects = it.subjects.change(index) { row -> row.named(text) }) }
    fun subjectCode(index: Int, text: String) = edit { it.copy(subjects = it.subjects.change(index) { row -> row.coded(text) }) }
    fun addSubject() = edit { if (it.subjects.size < QUICK_MAX_SUBJECTS) it.copy(subjects = it.subjects + QuickRow()) else it }
    fun removeSubject(index: Int) = edit { it.copy(subjects = it.subjects.without(index)) }

    /** After saving: start again, keeping the department, course and year so the next semester is quick to add. */
    fun addMore() {
        val form = mutableState.value.form
        mutableState.value = QuickSetupUi(form.copy(classes = listOf(QuickRow()), subjects = listOf(QuickRow())))
    }

    fun save() {
        if (mutableState.value.busy) return
        val (request, problem) = quickSetupRequest(mutableState.value.form)
        if (request == null) {
            mutableState.update { it.copy(error = problem) }
            return
        }
        mutableState.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val result = repository.create(authorization(), request)
                mutableState.update { it.copy(result = result) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val status = (failure as? AcademicCatalogFailure)?.status
                mutableState.update {
                    it.copy(error = (failure as? AcademicCatalogFailure)?.message ?: "Could not reach CampusSphere. Nothing was saved; try again.")
                }
                if (status == 401 || status == 403) accessLost(status)
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }
}

private fun List<QuickRow>.change(index: Int, update: (QuickRow) -> QuickRow) =
    mapIndexed { i, row -> if (i == index) update(row) else row }

/** Removes a row but always leaves one empty row to type in. */
private fun List<QuickRow>.without(index: Int) = filterIndexed { i, _ -> i != index }.ifEmpty { listOf(QuickRow()) }
