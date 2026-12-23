package com.example.hms.service.watch;

/** The watch agent's answer when the main agent asks it to check a report again. */
public enum WatchVerdict {
    /** Found again. */
    REPEATED,
    /** Not found again. */
    GONE,
    /** The function has not been used enough since the report to tell. */
    UNDECIDED
}
