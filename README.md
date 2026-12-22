# CampusSphere

CampusSphere is a multi-college academic management project. The Android client uses Kotlin, Jetpack Compose and Retrofit. The REST backend uses Java 21, Spring Boot, Spring Security, JWT, PostgreSQL and Flyway.

| Location | Contents |
| --- | --- |
| `app/` | Android application, JVM tests and Pixel 6 instrumentation tests |
| `backend/` | Spring Boot source, Maven wrapper, tests, migration SQL and operator documentation |

## Project status

| Module | Status |
| --- | --- |
| Authentication and role access (Super Admin, College Admin, Faculty, Student) | Implemented |
| Stay signed in until Sign out (30-day sign-in, renewed when the app opens) | Implemented |
| College registration, review and College Admin invitations | Implemented |
| Departments, Programs, Academic Years, Semesters, Divisions and Subjects | Implemented |
| Quick setup: a department with its classes and subjects in one form | Implemented |
| Faculty management, department placement and subject assignment | Implemented |
| Assign classes: several subjects and classes for one faculty member in one form | Implemented |
| Adding faculty and students by hand (College Admin) | Implemented |
| Student affiliation, admission review and enrollment | Implemented and verified against PostgreSQL |
| Attendance (present, absent, late; corrections are recorded) | Implemented |
| Study materials, syllabus and question papers | Implemented |
| Announcements | Implemented |
| Timetable, with Excel import and change notifications for faculty | Implemented |
| Assignments, with calendar and clock date pickers, late work, marks and feedback | Implemented |
| Class groups, study groups and student chat | Implemented |
| Skill Exchange | Implemented |
| AI Study Planner (plans, goals, exams, reminders and a study assistant) | Implemented |
| AI Personal Tutor (free local model through Ollama) | Implemented |
| Forgot password (6-digit code by email) | Implemented |

## Build and demo

- Open the repository root in Android Studio. The debug variant uses the application ID `com.campussphere.app.debug` and reaches a locally running backend at `http://127.0.0.1:8080/`. On a phone connected by USB or Wireless debugging, link that address to the computer with `adb reverse tcp:8080 tcp:8080` (again after each reconnect).
- On Windows, run `.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest` from the repository root.
- In `backend/`, use the Maven wrapper and Java 21. Review [local backend setup](backend/docs/local-development.md) before running the backend or database-backed tests. Supply the database and JWT settings through the environment.
- All database migrations, V1–V32, are in `backend/src/main/resources/db/migration`. On a new computer, create an empty PostgreSQL database named `campus_sphere_dev` (or set `app.flyway.expected-database`) and start the backend with Flyway enabled: an empty database is built in full. An existing database never gets new migrations automatically; they are applied only after approval (`app.flyway.allow-v4-development=true`). Each migration keeps the comment it was written with, unchanged, so the databases already built still match it.
- The AI Study Planner assistant and the AI Personal Tutor use a free AI model on the same computer: install [Ollama](https://ollama.com) and run `ollama pull qwen3.5:4b`. Without it, the planner works with its fixed rules and the tutor shows that it isn't available.
- Forgot password emails a 6-digit code. Set `app.mail.host`, `app.mail.port` (465), `app.mail.username` and `app.mail.password` (for Gmail, an app password) to send real emails, or only `app.mail.outbox-dir` during development to save each email as a `.eml` file instead.
- See the [demonstration guide](CAMPUSSPHERE-FINAL-DEMONSTRATION-GUIDE.md) for the Pixel 6 walkthrough. Its one-click demo uses labeled synthetic responses. The separate Student Management verification used the real backend and PostgreSQL with synthetic accounts in an isolated database.

Generated builds, local credentials, database dumps and signing keys are excluded from this submission.
