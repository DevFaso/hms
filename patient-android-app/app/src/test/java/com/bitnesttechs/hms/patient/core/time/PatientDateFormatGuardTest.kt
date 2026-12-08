package com.bitnesttechs.hms.patient.core.time

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * r95-m item 2, the class and not the instance: no screen formats a date on
 * its own. The owner saw "2026-11-25" on one screen; the same `take(10)` was
 * on some forty lines, beside five different device-locale styles. Every one
 * now goes through [PatientDates], and this refuses the next one.
 */
class PatientDateFormatGuardTest {

    private val forbidden = listOf(
        // The wire string cut to its date, or to its minutes.
        Regex("""\.take\(1[06]\)"""),
        // A device-locale style: "Nov 25, 2026" on one phone, "25 nov. 2026" on the next.
        Regex("""FormatStyle\b"""),
        Regex("""ofLocalized(Date|Time|DateTime)\b"""),
        Regex("""\bSimpleDateFormat\b"""),
        Regex("""\bDateFormat\.get""")
    )

    /** Reads a date to compute with it (is the visit today?), prints nothing. */
    private val allowed = Regex("""LocalDate\.parse\(""")

    private fun sources(): File {
        val candidates = listOf("src/main/java", "app/src/main/java", "patient-android-app/app/src/main/java")
        return candidates.map(::File).firstOrNull { it.isDirectory }
            ?: error("cannot find the main sources from ${File(".").absolutePath}")
    }

    @Test
    fun `no screen prints a date without PatientDates`() {
        val root = sources()
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "PatientDates.kt" }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    val trimmed = line.trim()
                    // A comment may name what it replaced.
                    val code = if (trimmed.startsWith("*") || trimmed.startsWith("/*")) "" else line.substringBefore("//")
                    if (forbidden.any { it.containsMatchIn(code) } && !allowed.containsMatchIn(code)) {
                        "${file.relativeTo(root).invariantSeparatorsPath}:${index + 1}: ${line.trim()}"
                    } else null
                }
            }
            .toList()
        assertTrue(
            "Dates a patient reads go through PatientDates (dd/MM/yyyy, HH:mm, Africa/Ouagadougou):\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    @Test
    fun `the guard reads the real sources`() {
        assertTrue(sources().walkTopDown().count { it.extension == "kt" } > 50)
    }
}
