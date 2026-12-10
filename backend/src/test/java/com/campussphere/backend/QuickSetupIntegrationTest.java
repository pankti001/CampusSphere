package com.campussphere.backend;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import com.campussphere.backend.security.JwtService;

/** Runs against campus_sphere_test; every test is rolled back. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class QuickSetupIntegrationTest {
    private static final String PATH = "/api/college/quick-setup";
    private static final String FORM = """
            {"departmentName":"BCA","academicYear":"2026-2027","semester":1,
             "classes":[{"name":"A"},{"name":"B"}],
             "subjects":[{"name":"Java Programming"},{"name":"Java Practicals"},{"name":"Maths"}]}""";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtService jwt;

    private long alpha;
    private long beta;
    private String alphaAdmin;
    private String betaAdmin;

    @BeforeEach
    void setUp() {
        assertEquals("campus_sphere_test", jdbc.queryForObject("SELECT current_database()", String.class));
        alpha = college("QUICK_ALPHA");
        beta = college("QUICK_BETA");
        alphaAdmin = admin("alpha", alpha);
        betaAdmin = admin("beta", beta);
    }

    @Test
    void oneFormMakesEveryLevelAndASecondSendReusesThem() throws Exception {
        send(alphaAdmin, FORM).andExpect(status().isCreated())
                .andExpect(jsonPath("$.department.code").value("BCA"))
                .andExpect(jsonPath("$.department.created").value(true))
                .andExpect(jsonPath("$.course.name").value("BCA"))
                .andExpect(jsonPath("$.academicYear.code").value("2026-2027"))
                .andExpect(jsonPath("$.semester.name").value("Semester 1"))
                .andExpect(jsonPath("$.classes.length()").value(2))
                // Both Java subjects make the code JP: the second gets the next number instead of joining the first.
                .andExpect(jsonPath("$.subjects[0].code").value("JP"))
                .andExpect(jsonPath("$.subjects[1].code").value("JP-2"))
                .andExpect(jsonPath("$.subjects[2].code").value("MATHS"));
        assertEquals(1, count("departments", alpha));
        assertEquals(1, count("academic_programs", alpha));
        assertEquals(2, count("academic_divisions", alpha));
        assertEquals(3, count("academic_subjects", alpha));

        // The same form again, with different spacing and case, changes nothing.
        send(alphaAdmin, FORM.replace("\"BCA\"", "\" bca \"").replace("Maths", "MATHS"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.department.created").value(false))
                .andExpect(jsonPath("$.course.created").value(false))
                .andExpect(jsonPath("$.academicYear.created").value(false))
                .andExpect(jsonPath("$.semester.created").value(false))
                .andExpect(jsonPath("$.classes[1].created").value(false))
                .andExpect(jsonPath("$.subjects[2].created").value(false))
                .andExpect(jsonPath("$.subjects[2].name").value("Maths"));
        assertEquals(1, count("departments", alpha));
        assertEquals(3, count("academic_subjects", alpha));

        // Another college's admin gets their own copies; alpha's are untouched.
        send(betaAdmin, FORM).andExpect(status().isCreated()).andExpect(jsonPath("$.department.created").value(true));
        assertEquals(1, count("departments", beta));
        assertEquals(1, count("departments", alpha));
    }

    @Test
    void aSeparateCourseAndNewSubjectsJoinAnExistingDepartment() throws Exception {
        send(alphaAdmin, FORM).andExpect(status().isCreated());
        send(alphaAdmin, """
                {"departmentName":"BCA","courseName":"BCA Honours","semester":2,
                 "subjects":[{"name":"Data Structures","code":"ds"}]}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.department.created").value(false))
                .andExpect(jsonPath("$.course.code").value("BH"))
                .andExpect(jsonPath("$.course.created").value(true))
                .andExpect(jsonPath("$.subjects[0].code").value("DS"));
        assertEquals(1, count("departments", alpha));
        assertEquals(2, count("academic_programs", alpha));
    }

    @Test
    void inactiveDepartmentsAndCourseCodesOfOtherDepartmentsAreRefused() throws Exception {
        send(alphaAdmin, FORM).andExpect(status().isCreated());
        send(alphaAdmin, "{\"departmentName\":\"Commerce\",\"courseCode\":\"BCA\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROGRAM_CODE_CONFLICT"));

        jdbc.update("UPDATE public.departments SET is_active = false WHERE college_id = ?", alpha);
        send(alphaAdmin, "{\"departmentName\":\"BCA\",\"subjects\":[{\"name\":\"Networks\"}]}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEPARTMENT_INACTIVE"));
        assertEquals(3, count("academic_subjects", alpha));
    }

    private ResultActions send(String bearer, String json) throws Exception {
        return mvc.perform(post(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private int count(String table, long college) {
        return jdbc.queryForObject("SELECT count(*) FROM public." + table + " WHERE college_id = ?", Integer.class, college);
    }

    private long college(String code) {
        return jdbc.queryForObject("INSERT INTO public.colleges (code, name, is_active) VALUES (?, ?, TRUE) RETURNING id",
                Long.class, code, code);
    }

    private String admin(String name, long collegeId) {
        String email = "quick-setup-" + name + "@example.invalid";
        long id = jdbc.queryForObject("""
                INSERT INTO public.users (full_name, email, password, is_active, is_verified, college_id)
                VALUES (?, ?, 'unused-test-fixture', true, true, ?) RETURNING id
                """, Long.class, name, email, collegeId);
        assertEquals(1, jdbc.update("""
                INSERT INTO public.user_roles (user_id, role_id) SELECT ?, id FROM public.roles WHERE name = 'COLLEGE_ADMIN'
                """, id));
        return "Bearer " + jwt.generateToken(email, id);
    }
}
