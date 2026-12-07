package com.campussphere.backend.service;

import com.campussphere.backend.dto.CollegeInput;
import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.ApiError;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Super Admin adds a college by hand together with its first College Admin, without the public application or
 * an emailed invitation. The college is created and activated (both audited as before) and the College Admin can
 * sign in at once with the starting password the Super Admin chose and passed on. All of it happens in one
 * transaction: if the code or the email is already taken, nothing is created.
 */
@Service
@Transactional
public class CollegeSetupService {
    public record NewCollege(String name, String code, String adminName, String adminEmail, String adminPassword) {
        @Override public String toString() { return "NewCollege[redacted]"; }
    }

    public record Created(PlatformCollegeService.CollegeDetails college, long adminId, String adminEmail) {}

    private final JdbcTemplate jdbc;
    private final PlatformAccess access;
    private final PlatformCollegeService colleges;
    private final PasswordEncoder encoder;

    public CollegeSetupService(JdbcTemplate jdbc, PlatformAccess access, PlatformCollegeService colleges,
                               PasswordEncoder encoder) {
        this.jdbc = jdbc;
        this.access = access;
        this.colleges = colleges;
        this.encoder = encoder;
    }

    public Created create(Account actor, NewCollege input) {
        long superAdmin = access.requireCurrentSuperAdmin(actor);
        if (input == null || input.name() == null || input.name().isBlank() || input.name().strip().length() > 150
                || input.code() == null || !input.code().strip().matches("[A-Za-z0-9][A-Za-z0-9_-]{0,29}")) {
            throw ApiError.INVALID_REQUEST.exception();
        }
        String adminName = NewAccounts.name(input.adminName());
        String adminEmail = NewAccounts.email(input.adminEmail());
        String password = NewAccounts.password(input.adminPassword());

        var college = colleges.create(actor, new CollegeInput(input.code().strip(), input.name()));
        college = colleges.status(actor, college.id(), true);
        long admin = NewAccounts.create(jdbc, encoder, college.id(), "COLLEGE_ADMIN", adminName, adminEmail, null, password);
        access.audit(superAdmin, "COLLEGE_ADMIN_CREATED", admin);
        return new Created(college, admin, adminEmail);
    }
}
