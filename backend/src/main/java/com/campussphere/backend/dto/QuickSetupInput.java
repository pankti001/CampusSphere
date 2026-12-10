package com.campussphere.backend.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonAnySetter;

/**
 * Everything a small college needs in one form: a department, its course (program), the academic year and semester,
 * and the classes (divisions) and subjects to add. Only the department name is required. Leave courseName empty to
 * use the department as the course. A code left empty is made from the name; a code the admin typed is kept, and an
 * existing item with that code is reused.
 */
public record QuickSetupInput(String departmentName, String departmentCode, String courseName, String courseCode,
                              String academicYear, Integer semester, List<Entry> classes, List<Entry> subjects) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unsupported quick setup field");
    }

    /** One class or subject: its name, and optionally the code the admin typed. */
    public record Entry(String name, String code) {
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported quick setup field");
        }
    }
}
