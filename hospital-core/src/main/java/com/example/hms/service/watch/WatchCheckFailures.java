package com.example.hms.service.watch;

import com.example.hms.cdshooks.rules.CdsCheckFailureListener;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Tells the watch agents of a medicine check that broke: its code only. Absent where the agents are off. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class WatchCheckFailures implements CdsCheckFailureListener {

    private final WatchActivityLog activityLog;

    @Override
    public void checkFailed(String check) {
        activityLog.noteCheckFailed(check);
    }
}
