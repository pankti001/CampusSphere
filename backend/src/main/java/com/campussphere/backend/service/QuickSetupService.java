package com.campussphere.backend.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.campussphere.backend.dto.QuickSetupInput;
import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.security.ApiError;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quick setup: a College Admin adds a department, its course, the academic year and semester, and its classes and
 * subjects in one request. Everything is saved together or nothing is (one transaction).
 *
 * <p>Anything that already exists is reused, never changed: an item with the same name (ignoring case and extra
 * spaces) in the same place, or one with the code the admin typed. A code made from a name that another item already
 * uses gets a number added (JP, JP-2, JP-3 …), so a made-up code never joins two different things.
 */
@Service
public class QuickSetupService {
    static final int MAX_CLASSES = 30;
    static final int MAX_SUBJECTS = 40;
    private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{0,29}");
    private static final Pattern YEAR = Pattern.compile("([1-9][0-9]{3})-([1-9][0-9]{3})");

    private final JdbcTemplate jdbc;

    public QuickSetupService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A name with the code to use; typed=true when the admin typed the code rather than it being made from the name. */
    record Named(String name, String code, boolean typed) {}

    record Plan(Named department, Named course, String year, int semester, List<Named> classes, List<Named> subjects) {}

    /** One saved level: created now, or reused because it was already there. */
    public record Item(long id, String code, String name, boolean created) {}

    public record Result(Item department, Item course, Item academicYear, Item semester,
                         List<Item> classes, List<Item> subjects) {}

    @Transactional
    public Result create(Account account, QuickSetupInput input) {
        if (account == null) throw ApiError.ACCESS_DENIED.exception();
        long college = account.requireCollege(CollegeRole.COLLEGE_ADMIN, null);
        Plan plan = plan(input, LocalDate.now());
        Item department = department(college, plan.department());
        Item course = course(college, department.id(), plan.course());
        Item year = year(college, plan.year());
        Item semester = semester(college, course.id(), year.id(), plan.semester());
        List<Item> classes = new ArrayList<>();
        for (Named entry : plan.classes())
            classes.add(offering(college, "academic_divisions", "academic_year_id", course.id(), year.id(), entry));
        List<Item> subjects = new ArrayList<>();
        for (Named entry : plan.subjects())
            subjects.add(offering(college, "academic_subjects", "semester_id", course.id(), semester.id(), entry));
        return new Result(department, course, year, semester, classes, subjects);
    }

    /** Checks the whole form before anything is written. */
    static Plan plan(QuickSetupInput input, LocalDate today) {
        if (input == null) throw ApiError.INVALID_REQUEST.exception();
        String departmentName = name(input.departmentName());
        if (departmentName == null) throw ApiError.INVALID_REQUEST.exception();
        Named department = named(departmentName, input.departmentCode(), "DEPT");
        String courseName = name(input.courseName());
        // No course name: the department is also the course, with the same code unless another was typed.
        Named course = courseName == null
                ? (blank(input.courseCode()) ? department : named(departmentName, input.courseCode(), "COURSE"))
                : named(courseName, input.courseCode(), "COURSE");
        String year = blank(input.academicYear()) ? currentAcademicYear(today) : academicYear(input.academicYear());
        int semester = input.semester() == null ? 1 : input.semester();
        if (semester < 1 || semester > 99) throw ApiError.INVALID_REQUEST.exception();
        return new Plan(department, course, year, semester,
                entries(input.classes(), MAX_CLASSES, "CLASS"), entries(input.subjects(), MAX_SUBJECTS, "SUBJECT"));
    }

    private static List<Named> entries(List<QuickSetupInput.Entry> entries, int max, String fallback) {
        if (entries == null) return List.of();
        if (entries.size() > max) throw ApiError.INVALID_REQUEST.exception();
        var seen = new HashSet<String>();
        var result = new ArrayList<Named>();
        for (var entry : entries) {
            if (entry == null) throw ApiError.INVALID_REQUEST.exception();
            String name = name(entry.name());
            // Two rows with the same name would be the same class or subject.
            if (name == null || !seen.add(name.toLowerCase(Locale.ROOT))) throw ApiError.INVALID_REQUEST.exception();
            result.add(named(name, entry.code(), fallback));
        }
        return result;
    }

    private static Named named(String name, String code, String fallback) {
        if (blank(code)) return new Named(name, suggestedCode(name, fallback), false);
        String typed = code.strip().toUpperCase(Locale.ROOT);
        if (!CODE.matcher(typed).matches()) throw ApiError.INVALID_REQUEST.exception();
        return new Named(name, typed, true);
    }

    /** The same rule as the app: "Computer Science" → CS, "Java Programming 1" → JP1, "Physics" → PHYSIC, "fy-a" → FY-A. */
    static String suggestedCode(String name, String fallback) {
        // A name that is already written like a code (FY-A, BSC_CS) is kept as it is.
        if (name.matches("[A-Za-z0-9]+([_-][A-Za-z0-9]+)+") && name.length() <= 30) return name.toUpperCase(Locale.ROOT);
        var words = new ArrayList<String>();
        for (String word : name.split("[^A-Za-z0-9]+")) if (!word.isEmpty()) words.add(word);
        if (words.isEmpty()) return fallback;
        var code = new StringBuilder();
        if (words.size() == 1) code.append(words.get(0), 0, Math.min(6, words.get(0).length()));
        else for (String word : words) code.append(word.chars().allMatch(Character::isDigit) ? word : word.substring(0, 1));
        String result = code.toString().toUpperCase(Locale.ROOT);
        return result.substring(0, Math.min(30, result.length()));
    }

    /** JP → JP-2, keeping the code within 30 characters. */
    static String numbered(String code, int number) {
        String suffix = "-" + number;
        return code.substring(0, Math.min(code.length(), 30 - suffix.length())) + suffix;
    }

    /** The academic year in progress (from June), as the app suggests it. */
    static String currentAcademicYear(LocalDate today) {
        int start = today.getMonthValue() >= 6 ? today.getYear() : today.getYear() - 1;
        return start + "-" + (start + 1);
    }

    private static String academicYear(String text) {
        var match = YEAR.matcher(text.strip());
        if (!match.matches() || Integer.parseInt(match.group(2)) != Integer.parseInt(match.group(1)) + 1)
            throw ApiError.INVALID_REQUEST.exception();
        return text.strip();
    }

    /** Trimmed, inner spaces collapsed; null when empty. */
    private static String name(String value) {
        if (blank(value)) return null;
        String clean = value.strip().replaceAll("\\s+", " ");
        if (clean.length() > 150) throw ApiError.INVALID_REQUEST.exception();
        return clean;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private Item department(long college, Named wanted) {
        record Found(Item item, boolean active) {}
        RowMapper<Found> found = (row, i) -> new Found(existing(row), row.getBoolean("is_active"));
        var match = first(jdbc.query("""
                SELECT id, code, name, is_active FROM public.departments
                WHERE college_id = ? AND lower(btrim(name)) = lower(?) ORDER BY id LIMIT 1
                """, found, college, wanted.name()));
        if (match.isEmpty() && wanted.typed()) match = first(jdbc.query("""
                SELECT id, code, name, is_active FROM public.departments WHERE college_id = ? AND code = ?
                """, found, college, wanted.code()));
        if (match.isPresent()) {
            if (!match.get().active()) throw ApiError.DEPARTMENT_INACTIVE.exception();
            return match.get().item();
        }
        return insert(wanted, ApiError.DEPARTMENT_CODE_CONFLICT, code -> first(jdbc.query("""
                INSERT INTO public.departments (college_id, code, name) VALUES (?, ?, ?)
                ON CONFLICT (college_id, code) DO NOTHING RETURNING id, code, name
                """, CREATED, college, code, wanted.name())));
    }

    private Item course(long college, long department, Named wanted) {
        var match = first(jdbc.query("""
                SELECT id, code, name FROM public.academic_programs
                WHERE college_id = ? AND department_id = ? AND lower(btrim(name)) = lower(?) ORDER BY id LIMIT 1
                """, EXISTING, college, department, wanted.name()));
        if (match.isPresent()) return match.get();
        if (wanted.typed()) {
            // Course codes are unique in the whole college: a typed code may only point at this department's course.
            record Owner(Item item, long department) {}
            var owner = first(jdbc.query("""
                    SELECT id, code, name, department_id FROM public.academic_programs WHERE college_id = ? AND code = ?
                    """, (row, i) -> new Owner(existing(row), row.getLong("department_id")), college, wanted.code()));
            if (owner.isPresent()) {
                if (owner.get().department() != department) throw ApiError.PROGRAM_CODE_CONFLICT.exception();
                return owner.get().item();
            }
        }
        return insert(wanted, ApiError.PROGRAM_CODE_CONFLICT, code -> first(jdbc.query("""
                INSERT INTO public.academic_programs (college_id, department_id, code, name) VALUES (?, ?, ?, ?)
                ON CONFLICT (college_id, code) DO NOTHING RETURNING id, code, name
                """, CREATED, college, department, code, wanted.name())));
    }

    private Item year(long college, String code) {
        String name = "Academic Year " + code.substring(0, 4) + "-" + code.substring(7);
        var made = first(jdbc.query("""
                INSERT INTO public.academic_years (college_id, code, name) VALUES (?, ?, ?)
                ON CONFLICT (college_id, code) DO NOTHING RETURNING id, code, name
                """, CREATED, college, code, name));
        return made.orElseGet(() -> jdbc.query("SELECT id, code, name FROM public.academic_years WHERE college_id = ? AND code = ?",
                EXISTING, college, code).get(0));
    }

    private Item semester(long college, long course, long year, int number) {
        var made = first(jdbc.query("""
                INSERT INTO public.academic_semesters (college_id, program_id, academic_year_id, semester_number, name)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (college_id, program_id, academic_year_id, semester_number) DO NOTHING
                RETURNING id, semester_number::text AS code, name
                """, CREATED, college, course, year, (short) number, "Semester " + number));
        return made.orElseGet(() -> jdbc.query("""
                SELECT id, semester_number::text AS code, name FROM public.academic_semesters
                WHERE college_id = ? AND program_id = ? AND academic_year_id = ? AND semester_number = ?
                """, EXISTING, college, course, year, (short) number).get(0));
    }

    /** A class (in the course and year) or a subject (in the course and semester). */
    private Item offering(long college, String table, String parentKey, long course, long parent, Named wanted) {
        var match = first(jdbc.query("""
                SELECT id, code, name FROM public.%s
                WHERE college_id = ? AND program_id = ? AND %s = ? AND lower(btrim(name)) = lower(?) ORDER BY id LIMIT 1
                """.formatted(table, parentKey), EXISTING, college, course, parent, wanted.name()));
        if (match.isEmpty() && wanted.typed()) match = first(jdbc.query("""
                SELECT id, code, name FROM public.%s WHERE college_id = ? AND program_id = ? AND %s = ? AND code = ?
                """.formatted(table, parentKey), EXISTING, college, course, parent, wanted.code()));
        if (match.isPresent()) return match.get();
        ApiError conflict = table.equals("academic_divisions") ? ApiError.DIVISION_CONFLICT : ApiError.SUBJECT_CONFLICT;
        return insert(wanted, conflict, code -> first(jdbc.query("""
                INSERT INTO public.%s (college_id, program_id, %s, code, name) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (college_id, program_id, %s, code) DO NOTHING RETURNING id, code, name
                """.formatted(table, parentKey, parentKey), CREATED, college, course, parent, code, wanted.name())));
    }

    /** Inserts with the wanted code; a made-up code that is taken gets the next free number instead. */
    private static Item insert(Named wanted, ApiError conflict, Function<String, Optional<Item>> tryCode) {
        var made = tryCode.apply(wanted.code());
        if (made.isPresent()) return made.get();
        if (wanted.typed()) throw conflict.exception();
        for (int number = 2; number <= 99; number++) {
            made = tryCode.apply(numbered(wanted.code(), number));
            if (made.isPresent()) return made.get();
        }
        throw conflict.exception();
    }

    private static final RowMapper<Item> CREATED =
            (row, i) -> new Item(row.getLong("id"), row.getString("code"), row.getString("name"), true);
    private static final RowMapper<Item> EXISTING = (row, i) -> existing(row);

    private static Item existing(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Item(row.getLong("id"), row.getString("code"), row.getString("name"), false);
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.stream().findFirst();
    }
}
