package com.example.hms.payload.dto.watch;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;

/**
 * What marking an issue as fixed may add.
 *
 * @param pullRequest the pull request that fixed it; null when none did
 */
public record WatchFixDTO(
    @Positive(message = "{watch.finding.pullRequest}")
    @Max(value = 9_999_999, message = "{watch.finding.pullRequest}") Integer pullRequest) {
}
