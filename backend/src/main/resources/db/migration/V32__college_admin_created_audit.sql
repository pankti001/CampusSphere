-- The Super Admin can now add a college together with its first College Admin (a starting password instead of an
-- emailed invitation). Creating that College Admin account is recorded in the append-only audit log, so the
-- allowed actions gain COLLEGE_ADMIN_CREATED. Every action allowed before stays allowed.
ALTER TABLE public.privileged_audit_events DROP CONSTRAINT privileged_audit_events_action_check,
    ADD CONSTRAINT privileged_audit_events_action_check CHECK (action IN (
    'SUPER_ADMIN_PROVISIONED','COLLEGE_CREATED','COLLEGE_UPDATED','COLLEGE_ACTIVATED','COLLEGE_DEACTIVATED',
    'INVITATION_ISSUED','INVITATION_ACCEPTED','INVITATION_REVOKED',
    'COLLEGE_REGISTRATION_APPROVED','COLLEGE_REGISTRATION_REJECTED',
    'COLLEGE_ADMIN_CREATED'
));
