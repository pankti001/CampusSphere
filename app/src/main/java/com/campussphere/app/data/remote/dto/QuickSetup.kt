package com.campussphere.app.data.remote.dto

/** One class or subject in Quick setup. A null code means "make one from the name". */
data class QuickSetupEntry(val name: String, val code: String? = null)

/**
 * Quick setup form. Only the department name is needed: a null course name means the department is also the course,
 * and a null year or semester means the current academic year and semester 1.
 */
data class QuickSetupRequest(
    val departmentName: String,
    val departmentCode: String? = null,
    val courseName: String? = null,
    val courseCode: String? = null,
    val academicYear: String? = null,
    val semester: Int? = null,
    val classes: List<QuickSetupEntry> = emptyList(),
    val subjects: List<QuickSetupEntry> = emptyList(),
)

/** One saved level: [created] is false when it was already there and was reused. */
data class QuickSetupItem(val id: Long, val code: String, val name: String, val created: Boolean)

data class QuickSetupResult(
    val department: QuickSetupItem,
    val course: QuickSetupItem,
    val academicYear: QuickSetupItem,
    val semester: QuickSetupItem,
    val classes: List<QuickSetupItem>,
    val subjects: List<QuickSetupItem>,
)
