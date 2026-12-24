package com.example.hms.security.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * An open page asks this endpoint again every few seconds. {@link GlobalViewAuditInterceptor} records the visit, not
 * each refresh: one row per super-admin and hour.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface PolledView {
}
