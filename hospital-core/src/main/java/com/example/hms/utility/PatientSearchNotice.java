package com.example.hms.utility;

import com.example.hms.repository.PatientSearchPage;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpHeaders;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * What a patient search tells the screen about itself, in the response header {@value #HEADER}:
 * <ul>
 *   <li>{@value #WORD_START}: the search was read through the name index, so a name is found by the
 *       start of its words, a phone number and an e-mail address whole. The screen shows the matching
 *       help text.</li>
 *   <li>{@value #WORD_START_REFINE}: the same, and more patients matched than were read. The screen
 *       asks for a more precise search.</li>
 * </ul>
 * No header: the search compared the columns, as it always did.
 *
 * <p>The service that runs the search records it on the current request ({@link #record}); the
 * controller puts it on the response ({@link #headers}). Outside a request nothing is recorded. The
 * header says how the search was read, never what was typed or found.
 */
public final class PatientSearchNotice {

    public static final String HEADER = "X-Patient-Search";
    public static final String WORD_START = "WORD_START";
    public static final String WORD_START_REFINE = "WORD_START_REFINE";

    private static final String ATTRIBUTE = PatientSearchNotice.class.getName();

    private PatientSearchNotice() {
    }

    /** Records what this page of a search says; a search already found to need refining stays so. */
    public static void record(Page<?> page) {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request == null || !(page instanceof PatientSearchPage indexed)) {
            return;
        }
        boolean refine = indexed.refine()
            || WORD_START_REFINE.equals(request.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST));
        request.setAttribute(ATTRIBUTE, refine ? WORD_START_REFINE : WORD_START, RequestAttributes.SCOPE_REQUEST);
    }

    /** The header for the current request's search; empty when it compared the columns. */
    public static HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        Object notice = request == null ? null : request.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (notice != null) {
            headers.add(HEADER, notice.toString());
        }
        return headers;
    }
}
