package com.example.hms.security;

/**
 * What the 423 of the tenant lifecycle gate tells the refused caller.
 *
 * <p>{@link #HOSPITAL_SUSPENDED} names the caller's own suspended hospital and
 * carries the reason its suspension was recorded with, when a person wrote
 * one. {@link #TENANT_BLOCKED} is every other block (an organisation, an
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
     * The reason as a person wrote it. The platform's own suspensions (a
     * deactivated form, a provider awaiting verification) store a code such as
     * {@code PROVIDER_PENDING_VERIFICATION}: an internal value, not a sentence
     * for the staff, so it is not shown.
     */
    private static String writtenReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        String trimmed = reason.trim();
        boolean code = true;
        for (int i = 0; i < trimmed.length() && code; i++) {
            char c = trimmed.charAt(i);
            code = c == '_' || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
        }
        return code ? null : trimmed;
    }
}
