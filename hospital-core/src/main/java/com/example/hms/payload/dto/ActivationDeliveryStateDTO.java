package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * The last activation-message outcome of one invitation on one channel, as
 * the administrator sees it on the assignments list (V716, R112-K3-02). The
 * target is masked; the reason is a fixed code the portal translates.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ActivationDeliveryStateDTO {

    /** SMS or EMAIL. */
    private String channel;

    /** SENT, QUEUED, FAILED, SKIPPED or UNKNOWN. */
    private String outcome;

    /** A fixed code such as RECIPIENT_NOT_ALLOWED or PROVIDER_UNREACHABLE; null on SENT / QUEUED. */
    private String reasonCode;

    /** Masked recipient (never the full address or number). */
    private String target;

    private LocalDateTime attemptedAt;

    private int attemptCount;

    /** CODE_SHOWN or ACTIVATED once the problem no longer needs the administrator; null while it does. */
    private String resolution;

    private LocalDateTime resolvedAt;

    /** True when this channel's last attempt did not reach the person and nothing has resolved it since. */
    private boolean needsAttention;
}
