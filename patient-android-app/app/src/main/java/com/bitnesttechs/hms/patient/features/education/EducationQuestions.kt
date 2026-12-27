package com.bitnesttechs.hms.patient.features.education

/**
 * Owner decision 2026-12-26: asking the care team a question from the education screen (with
 * its "This is urgent" box) is hidden for now. A saved question reaches nobody: no notification
 * and no in-basket item, urgent or not. The server refuses a new question as well.
 *
 * This is the one switch in the app: set it to `true` (together with the server's and the
 * portal's) once a question really reaches staff. The questions already saved stay readable.
 */
object EducationQuestions {
    val AVAILABLE: Boolean = false
}
