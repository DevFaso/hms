package com.example.hms.security;

/**
 * What the 423 of the tenant lifecycle gate tells the refused caller.
 *
 * <p>{@link #HOSPITAL_SUSPENDED} names the caller's own suspended hospital and
 * carries the reason its suspension was recorded with, when a person wrote
 * one (the platform's own stored values are not shown). {@link #TENANT_BLOCKED} is every other block (an organisation, an
 * archived or purged hospital): the general sentence, nothing named.
 *
 * @param code         {@link #HOSPITAL_SUSPENDED} or {@link #TENANT_BLOCKED}
 * @param facilityName the suspended hospital's name; null for the general notice
 * @param reason       the reason typed at suspension; null when there is none to show
 */
public record TenantBlockNotice(String code, String facilityName, String reason) {

    public static final String HOSPITAL_SUSPENDED = "HOSPITAL_SUSPENDED";
    public static final String TENANT_BLOCKED = "TENANT_BLOCKED";

    public static TenantBlockNotice general() {
        return new TenantBlockNotice(TENANT_BLOCKED, null, null);
    }

    public static TenantBlockNotice hospitalSuspended(String facilityName, String reason) {
        String name = facilityName == null || facilityName.isBlank() ? null : facilityName.trim();
        return new TenantBlockNotice(HOSPITAL_SUSPENDED, name, writtenReason(reason));
    }

    /**
     * The reasons the platform itself stores on a suspension it makes: a
     * facility deactivated from its form, a provider awaiting verification, a
     * verification revoked. Internal values, not sentences for the staff.
     * {@code TenantBlockNoticeTest} fails when a writer of the suspension
     * reason stores a value that is neither typed by a person nor listed here.
     */
    static final java.util.Set<String> PLATFORM_REASONS = java.util.Set.of(
        "HOSPITAL_DEACTIVATED", "PROVIDER_PENDING_VERIFICATION", "PROVIDER_VERIFICATION_REVOKED");

    /**
     * The reason as a person wrote it, whatever its form (a single word in
     * capitals is a reason too). Only the platform's own values are left out.
     */
    private static String writtenReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        String trimmed = reason.trim();
        return PLATFORM_REASONS.contains(trimmed) ? null : trimmed;
    }
}
