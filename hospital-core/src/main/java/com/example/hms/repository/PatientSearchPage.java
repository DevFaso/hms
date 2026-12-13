package com.example.hms.repository;

import com.example.hms.model.Patient;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.List;

/**
 * A page of a patient search that was read through the indexes. It also says whether the search
 * matched more patients than are read ({@link PatientIndexSearch#CANDIDATE_CAP}): the page is then a
 * part of the answer, and the screen asks for a more precise search.
 */
public class PatientSearchPage extends PageImpl<Patient> {

    private static final long serialVersionUID = 1L;

    private final boolean refine;

    public PatientSearchPage(List<Patient> content, Pageable pageable, long total, boolean refine) {
        super(content, pageable, total);
        this.refine = refine;
    }

    /** Whether more patients matched than were read: the search is to be made more precise. */
    public boolean refine() {
        return refine;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PatientSearchPage page && refine == page.refine && super.equals(other);
    }

    @Override
    public int hashCode() {
        return 31 * super.hashCode() + Boolean.hashCode(refine);
    }
}
