package com.campussphere.backend.security;

import org.springframework.http.HttpStatus;

public enum ApiError {
    SKILL_NOT_FOUND(HttpStatus.NOT_FOUND, "The skill, request or session was not found."),
    SKILL_INVALID(HttpStatus.BAD_REQUEST, "Check the skill, request or session details and try again."),
    SKILL_STATE_CONFLICT(HttpStatus.CONFLICT, "This cannot be done in its current state. Refresh and try again."),
    SKILL_DUPLICATE(HttpStatus.CONFLICT, "You already offer this skill, or already have an open request for it."),
    SKILL_REVIEW_EXISTS(HttpStatus.CONFLICT, "You have already reviewed this session."),
    SKILL_NO_CLASS(HttpStatus.CONFLICT, "You are not in a class yet, so share with the whole college instead."),
    SKILL_GROUP_FULL(HttpStatus.CONFLICT, "This learning group is full."),
    CHAT_NOT_FOUND(HttpStatus.NOT_FOUND, "The chat or message was not found."),
    CHAT_INVALID(HttpStatus.BAD_REQUEST, "Check the message or group details and try again."),
    CHAT_NOT_ALLOWED(HttpStatus.FORBIDDEN, "You cannot do that in this chat."),
    CHAT_STATE_CONFLICT(HttpStatus.CONFLICT, "This chat is closed for new messages or changes."),
    CHAT_BLOCKED(HttpStatus.CONFLICT, "You cannot message this student."),
    CHAT_LIMIT(HttpStatus.CONFLICT, "The group is full, or you already own the maximum number of groups."),
    CHAT_FILE_INVALID(HttpStatus.BAD_REQUEST, "Share a PDF, Word, PowerPoint, Excel, text, JPG or PNG file up to 10 MB."),
    ASSIGNMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "The assignment was not found."),
    ASSIGNMENT_INVALID(HttpStatus.BAD_REQUEST, "Check the assignment: title, class, dates, marks, file types and size."),
    ASSIGNMENT_DEADLINE_INVALID(HttpStatus.BAD_REQUEST, "The deadline must be in the future, after the issue date, and can only be moved later once published."),
    ASSIGNMENT_STATE_CONFLICT(HttpStatus.CONFLICT, "The assignment cannot be changed in its current state. Refresh and try again."),
    ASSIGNMENT_FILE_INVALID(HttpStatus.BAD_REQUEST, "Attach a PDF, Word, PowerPoint, Excel, text, JPG or PNG file up to 10 MB."),
    ASSIGNMENT_MARKS_LOCKED(HttpStatus.CONFLICT, "Maximum marks cannot change after work has been marked."),
    SUBMISSION_NOT_FOUND(HttpStatus.NOT_FOUND, "The submission was not found."),
    SUBMISSION_FILE_INVALID(HttpStatus.BAD_REQUEST, "Upload a file of an allowed type, within the size limit for this assignment."),
    SUBMISSION_CLOSED(HttpStatus.CONFLICT, "This assignment is not accepting submissions now."),
    SUBMISSION_CONFLICT(HttpStatus.CONFLICT, "You have already submitted this assignment and resubmission is not allowed."),
    EVALUATION_INVALID(HttpStatus.BAD_REQUEST, "Marks must be between 0 and the maximum marks; feedback is limited to 4000 characters."),
    EVALUATION_STATE_CONFLICT(HttpStatus.CONFLICT, "This submission cannot be marked or returned now. Refresh and try again."),
    STUDY_NOT_FOUND(HttpStatus.NOT_FOUND, "That study session or subject is not available."),
    STUDY_INVALID(HttpStatus.BAD_REQUEST, "Check the study details and try again."),
    STUDY_NOT_ENROLLED(HttpStatus.CONFLICT, "You're not enrolled in a class yet. Ask your college to enroll you."),
    STUDY_SETUP_REQUIRED(HttpStatus.CONFLICT, "Finish setting up your study planner first."),
    STUDY_CONFLICT(HttpStatus.CONFLICT, "That time clashes with a class or another study session."),
    STUDY_OUTSIDE_HOURS(HttpStatus.CONFLICT, "That time is outside your study hours or after your semester ends. Confirm to keep it anyway."),
    STUDY_STALE(HttpStatus.CONFLICT, "This changed since you opened it. Refresh and try again."),
    STUDY_STATE_CONFLICT(HttpStatus.CONFLICT, "This can't be done in its current state. Refresh and try again."),
    STUDY_PLAN_CHANGED(HttpStatus.CONFLICT, "Your plan changed since this suggestion was made. Make a new suggestion."),
    STUDY_PLAN_USED(HttpStatus.CONFLICT, "This suggestion was already used, discarded or has expired. Make a new one."),
    STUDY_ACTION_USED(HttpStatus.CONFLICT, "This was already confirmed, cancelled or has expired. Ask again to get a new one."),
    STUDY_ASSISTANT_BUSY(HttpStatus.TOO_MANY_REQUESTS, "You've sent a lot of messages. Wait a little and try again."),
    RESET_CODE_INVALID(HttpStatus.BAD_REQUEST, "That code is wrong or has expired. Ask for a new code."),
    RESET_PASSWORD_INVALID(HttpStatus.BAD_REQUEST, "Use 8 to 72 characters for your new password."),
    TUTOR_NOT_FOUND(HttpStatus.NOT_FOUND, "That chat or note isn't available."),
    TUTOR_INVALID(HttpStatus.BAD_REQUEST, "Check your question and try again."),
    TUTOR_STALE(HttpStatus.CONFLICT, "This changed since you opened it. Refresh and try again."),
    TUTOR_BUSY(HttpStatus.TOO_MANY_REQUESTS, "You've asked a lot of questions. Wait a little and try again."),
    TUTOR_QUEUE_FULL(HttpStatus.SERVICE_UNAVAILABLE, "The tutor is busy with other students. Try again in a moment."),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "The syllabus, question paper or subject is not available."),
    RESOURCE_INVALID(HttpStatus.BAD_REQUEST, "Check the syllabus or question paper details and try again."),
    RESOURCE_FILE_INVALID(HttpStatus.BAD_REQUEST, "Upload a PDF file up to 10 MB."),
    RESOURCE_DUPLICATE(HttpStatus.CONFLICT, "This file or version label was already uploaded for this subject."),
    RESOURCE_STATE_CONFLICT(HttpStatus.CONFLICT, "This cannot be done in its current state. Refresh and try again."),
    MATERIAL_NOT_FOUND(HttpStatus.NOT_FOUND, "Material or assignment unavailable."),
    MATERIAL_FILE_INVALID(HttpStatus.BAD_REQUEST, "Upload a PDF, Word, PowerPoint, Excel or plain-text file up to 10 MB."),
    MATERIAL_DUPLICATE(HttpStatus.CONFLICT, "This file is already shared with this class."),
    MATERIAL_STATE_CONFLICT(HttpStatus.CONFLICT, "This material can no longer be changed. Refresh and try again."),
    ANNOUNCEMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "The announcement was not found."),
    ANNOUNCEMENT_TARGET_INVALID(HttpStatus.BAD_REQUEST, "Choose an audience you are allowed to address in your college."),
    ANNOUNCEMENT_SCHEDULE_INVALID(HttpStatus.BAD_REQUEST, "The expiry must be in the future and after the publication time."),
    ANNOUNCEMENT_STATE_CONFLICT(HttpStatus.CONFLICT, "This announcement can no longer be changed this way. Refresh and try again."),
    TIMETABLE_NOT_FOUND(HttpStatus.NOT_FOUND, "The timetable or timetable entry was not found."),
    TIMETABLE_SCOPE_INVALID(HttpStatus.BAD_REQUEST, "Choose a semester and division from your college's academic structure."),
    TIMETABLE_ENTRY_INVALID(HttpStatus.BAD_REQUEST, "Enter a valid day, start and end time in 5-minute steps and the required lesson details."),
    TIMETABLE_ASSIGNMENT_INVALID(HttpStatus.BAD_REQUEST, "Choose a subject and faculty member currently assigned to this division and semester."),
    TIMETABLE_CLASSROOM_INVALID(HttpStatus.BAD_REQUEST, "Choose an active classroom of your college."),
    TIMETABLE_CONFLICT(HttpStatus.CONFLICT, "This time overlaps another class, break, faculty booking or classroom booking."),
    TIMETABLE_NOT_READY(HttpStatus.CONFLICT, "Fix the listed problems before publishing."),
    TIMETABLE_DRAFT_EXISTS(HttpStatus.CONFLICT, "A draft already exists for this division and semester."),
    TIMETABLE_STATE_CONFLICT(HttpStatus.CONFLICT, "This timetable changed or can no longer be changed this way. Refresh and try again."),
    DATA_CONFLICT(HttpStatus.CONFLICT, "This change conflicts with existing records. Refresh and try again."),
    TIMETABLE_IMPORT_INVALID(HttpStatus.BAD_REQUEST, "Fix the problems shown in the preview, then upload the corrected file."),
    TIMETABLE_IMPORT_CHANGED(HttpStatus.CONFLICT, "This file differs from the one you previewed. Preview it again before importing."),
    NOTIFICATION_NOT_FOUND(HttpStatus.NOT_FOUND, "The notification was not found."),
    CLASSROOM_NOT_FOUND(HttpStatus.NOT_FOUND, "The classroom was not found."),
    CLASSROOM_INVALID(HttpStatus.BAD_REQUEST, "Enter a classroom code, a name and an optional capacity up to 2000."),
    CLASSROOM_CODE_TAKEN(HttpStatus.CONFLICT, "Another classroom already uses this code."),
    INVALID_AUTHENTICATION(HttpStatus.UNAUTHORIZED, "Authentication is required or invalid."),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "You do not have permission to perform this action."),
    VERIFICATION_REQUIRED(HttpStatus.FORBIDDEN, "Account verification is required."),
    DATABASE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "The database is temporarily unavailable."),
    REGISTRATION_NOT_FOUND(HttpStatus.NOT_FOUND, "Application not found."),
    REGISTRATION_CONFLICT(HttpStatus.CONFLICT, "Application or identity conflict. Refresh before reviewing."),
    REGISTRATION_EXPIRED(HttpStatus.CONFLICT, "This application expired."),
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "Check the request fields and try again."),
    COLLEGE_NOT_FOUND(HttpStatus.NOT_FOUND, "The college was not found."),
    COLLEGE_CODE_CONFLICT(HttpStatus.CONFLICT, "A college already uses that code."),
    COLLEGE_INACTIVE(HttpStatus.CONFLICT, "Activate the college before issuing invitations."),
    INVITATION_NOT_FOUND(HttpStatus.NOT_FOUND, "The invitation was not found."),
    INVITATION_CONFLICT(HttpStatus.CONFLICT, "The invitation cannot be changed in its current state."),
    INVITATION_INVALID(HttpStatus.BAD_REQUEST, "This invitation cannot be accepted."),
    ACADEMIC_YEAR_NOT_FOUND(HttpStatus.NOT_FOUND, "The academic year was not found."),
    ACADEMIC_YEAR_CONFLICT(HttpStatus.CONFLICT, "This college already has that academic year."),
    DIVISION_NOT_FOUND(HttpStatus.NOT_FOUND, "The division was not found in this program and academic year."),
    DIVISION_CONFLICT(HttpStatus.CONFLICT, "This program already uses that division code in this academic year."),
    SUBJECT_NOT_FOUND(HttpStatus.NOT_FOUND, "The subject was not found in this program and semester."),
    SUBJECT_CONFLICT(HttpStatus.CONFLICT, "This program already uses that subject code in this semester."),
    SEMESTER_NOT_FOUND(HttpStatus.NOT_FOUND, "The semester was not found in this program and academic year."),
    SEMESTER_CONFLICT(HttpStatus.CONFLICT, "This program already has that semester number in this academic year."),
    PROGRAM_NOT_FOUND(HttpStatus.NOT_FOUND, "The program was not found in this department."),
    PROGRAM_CODE_CONFLICT(HttpStatus.CONFLICT, "This college already uses that program code."),
    DEPARTMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "The department was not found."),
    DEPARTMENT_INACTIVE(HttpStatus.CONFLICT, "This department is inactive. Reactivate it before adding programs, people or classes to it."),
    ACADEMIC_DATES_INVALID(HttpStatus.BAD_REQUEST, "Enter both dates or neither: the end after the start, within about a year, and inside the academic year."),
    DEPARTMENT_CODE_CONFLICT(HttpStatus.CONFLICT, "A department already uses that code."),
    GOOGLE_SIGN_IN_UNAVAILABLE(HttpStatus.CONFLICT, "Google sign-in isn't available right now. Sign in with your email and password."),
    GOOGLE_EMAIL_NOT_SUPPORTED(HttpStatus.CONFLICT, "Use a Gmail or college Google account, or register with your email and a password."),
    REGISTRATION_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "Public registration is available only to Students and Faculty applicants."),
    ACCOUNT_ALREADY_EXISTS(HttpStatus.CONFLICT, "An account already uses the supplied email or phone."),
    STUDENT_NOT_FOUND(HttpStatus.NOT_FOUND, "The student was not found."),
    STUDENT_DEPARTMENT_CONFLICT(HttpStatus.CONFLICT, "End the current enrollment before changing the department."),
    STUDENT_ENROLLMENT_INVALID(HttpStatus.BAD_REQUEST, "Choose a matching department, program, year, semester and division."),
    STUDENT_ENROLLMENT_CONFLICT(HttpStatus.CONFLICT, "This student already has a current enrollment."),
    STUDENT_ENROLLMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "The current enrollment was not found."),
    STUDENT_COLLEGE_UNAVAILABLE(HttpStatus.NOT_FOUND, "No active college uses that code."),
    STUDENT_AFFILIATION_NOT_FOUND(HttpStatus.NOT_FOUND, "The student affiliation request was not found."),
    STUDENT_AFFILIATION_CONFLICT(HttpStatus.CONFLICT, "The student affiliation request conflicts with the current status."),
    STUDENT_ADMISSION_UNCONFIRMED(HttpStatus.BAD_REQUEST, "Confirm the college admission record before approving."),
    FACULTY_NOT_FOUND(HttpStatus.NOT_FOUND, "The faculty member was not found."),
    FACULTY_DEPARTMENT_CONFLICT(HttpStatus.CONFLICT, "End active assignments before changing the department."),
    FACULTY_ASSIGNMENT_INVALID(HttpStatus.BAD_REQUEST, "Choose a faculty member's department and a matching program, year, semester, division, and subject."),
    FACULTY_ASSIGNMENT_CONFLICT(HttpStatus.CONFLICT, "This faculty member already has that active subject assignment in this division."),
    FACULTY_ASSIGNMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "The active assignment was not found."),
    FACULTY_REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "The Faculty request was not found."),
    FACULTY_COLLEGE_UNAVAILABLE(HttpStatus.BAD_REQUEST, "Enter an active college's registration code."),
    FACULTY_EMPLOYMENT_UNCONFIRMED(HttpStatus.BAD_REQUEST, "Verify the applicant's employment before approval."),
    FACULTY_REQUEST_CONFLICT(HttpStatus.CONFLICT, "The Faculty request cannot be changed in its current state."),
    ATTENDANCE_NOT_FOUND(HttpStatus.NOT_FOUND, "The attendance session or record was not found."),
    ATTENDANCE_SESSION_CONFLICT(HttpStatus.CONFLICT, "A session already exists for that lecture."),
    ATTENDANCE_STATE_CONFLICT(HttpStatus.CONFLICT, "The session changed or can no longer be edited. Refresh before continuing."),
    ATTENDANCE_ROSTER_INVALID(HttpStatus.BAD_REQUEST, "Use only the session roster and mark every Student before submitting."),
    ATTENDANCE_SESSION_INVALID(HttpStatus.BAD_REQUEST, "Enter a valid lecture date, number and time for your assignment."),
    ATTENDANCE_POLICY_INVALID(HttpStatus.BAD_REQUEST, "Use valid thresholds and correction hours.");

    private final HttpStatus status;
    private final String message;

    ApiError(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    public HttpStatus status() {
        return status;
    }

    public Body body() {
        return new Body(name(), message);
    }

    public RuntimeException exception() {
        return new Failure(this);
    }

    public record Body(String code, String message) {}

    public static final class Failure extends RuntimeException {
        private final ApiError error;

        private Failure(ApiError error) {
            super(error.message);
            this.error = error;
        }

        public ApiError error() {
            return error;
        }
    }
}
