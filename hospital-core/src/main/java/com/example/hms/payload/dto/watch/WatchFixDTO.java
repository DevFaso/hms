package com.example.hms.payload.dto.watch;

import com.example.hms.config.WholeIntegerDeserializer;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * What marking an issue as fixed may add.
 *
 * @param pullRequest the pull request that fixed it; null when none did. A whole number: a fraction is refused, not
 *                    rounded to another pull request
 */
public record WatchFixDTO(
    @JsonDeserialize(using = WholeIntegerDeserializer.class)
    @Positive(message = "{watch.finding.pullRequest}")
    @Max(value = 9_999_999, message = "{watch.finding.pullRequest}") Integer pullRequest) {
}
