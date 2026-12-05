import XCTest
@testable import MediHubPatient

/// Dates read in the app's language, not as the wire's ISO text, and a
/// calendar date never moves with the device's timezone.
final class RecordDateLanguageTests: XCTestCase {

    private var previousLanguage = "fr"
    private var savedLanguage: String?
    private var previousZone = TimeZone.current

    override func setUp() {
        super.setUp()
        previousLanguage = LocalizationManager.shared.currentLanguage
        savedLanguage = UserDefaults.standard.string(forKey: "app_language")
        previousZone = NSTimeZone.default
    }

    override func tearDown() {
        NSTimeZone.default = previousZone
        LocalizationManager.shared.setLanguage(previousLanguage)
        UserDefaults.standard.set(savedLanguage, forKey: "app_language")
        super.tearDown()
    }

    /// Recent systems put a narrow or a plain no-break space before "PM";
    /// the assertion is about the words and digits, not which space it is.
    private func plainSpaces(_ text: String?) -> String? {
        text?.replacingOccurrences(of: "\u{202F}", with: " ")
            .replacingOccurrences(of: "\u{00A0}", with: " ")
    }

    func testACalendarDateIsWrittenInTheSelectedLanguage() {
        for (language, expected) in [("en", "May 9, 2026"), ("fr", "9 mai 2026"), ("es", "9 may 2026")] {
            LocalizationManager.shared.setLanguage(language)
            XCTAssertEqual(RecordDateTime.day("2026-05-09"), expected, language)
            XCTAssertEqual(RecordDateTime.calendarDay("2026-05-09"), expected, language)
        }
    }

    func testATimestampIsShownAsItsDayInTheSelectedLanguage() {
        for (language, expected) in [("en", "May 9, 2026"), ("fr", "9 mai 2026"), ("es", "9 may 2026")] {
            LocalizationManager.shared.setLanguage(language)
            XCTAssertEqual(RecordDateTime.day("2026-05-09T14:05:00"), expected, language)
            XCTAssertEqual(RecordDateTime.day("2026-05-09T14:05:00.123456"), expected, language)
        }
    }

    func testACalendarDateNeverMovesWithTheTimezone() throws {
        LocalizationManager.shared.setLanguage("fr")
        for zone in ["Pacific/Kiritimati", "America/Los_Angeles", "Pacific/Pago_Pago", "Africa/Bamako"] {
            NSTimeZone.default = try XCTUnwrap(TimeZone(identifier: zone))
            XCTAssertEqual(RecordDateTime.calendarDay("1990-03-01"), "1 mars 1990", zone)
            XCTAssertEqual(RecordDateTime.day("1990-03-01"), "1 mars 1990", zone)
            // Even when the server sends a midnight timestamp for a birth date.
            XCTAssertEqual(RecordDateTime.calendarDay("1990-03-01T00:00:00Z"), "1 mars 1990", zone)
        }
    }

    func testTextThatIsNotADateComesBackUnchanged() {
        XCTAssertEqual(RecordDateTime.day("next week"), "next week")
        XCTAssertEqual(RecordDateTime.calendarDay("soon"), "soon")
    }

    func testAVitalTimestampIsFormattedInTheSelectedLanguage() throws {
        let vital = try JSONDecoder().decode(
            VitalSignDTO.self, from: Data(#"{"recordedAt":"2026-05-09T14:05:00"}"#.utf8))
        for (language, expected) in [
            ("en", "5/9/26, 2:05 PM"),
            ("fr", "09/05/2026 14:05"),
            ("es", "9/5/26, 14:05")
        ] {
            LocalizationManager.shared.setLanguage(language)
            XCTAssertEqual(plainSpaces(vital.recordedDateDisplay), expected, language)
            XCTAssertEqual(plainSpaces(RecordDateTime.display("2026-05-09T14:05:00")), expected, language)
        }
    }

    func testAVitalDateWithoutATimeIsFormattedInTheSelectedLanguage() throws {
        let vital = try JSONDecoder().decode(VitalSignDTO.self, from: Data(#"{"recordedAt":"2026-05-09"}"#.utf8))
        for (language, expected) in [("en", "May 9, 2026"), ("fr", "9 mai 2026"), ("es", "9 may 2026")] {
            LocalizationManager.shared.setLanguage(language)
            XCTAssertEqual(vital.recordedDateDisplay, expected, language)
        }
    }

    func testAnUnmappedVitalSourceIsHumanisedNotUnknown() throws {
        LocalizationManager.shared.setLanguage("fr")
        let unmapped = try JSONDecoder().decode(VitalSignDTO.self, from: Data(#"{"source":"WARD_MONITOR"}"#.utf8))
        XCTAssertEqual(unmapped.sourceDisplay, "Ward monitor")
        let typed = try JSONDecoder().decode(VitalSignDTO.self, from: Data(#"{"source":"tensiomètre-maison"}"#.utf8))
        XCTAssertEqual(typed.sourceDisplay, "Tensiomètre maison")
        let known = try JSONDecoder().decode(VitalSignDTO.self, from: Data(#"{"source":"PATIENT_REPORTED"}"#.utf8))
        XCTAssertEqual(known.sourceDisplay, "Déclaré par le patient")
        let blank = try JSONDecoder().decode(VitalSignDTO.self, from: Data(#"{"source":"  "}"#.utf8))
        XCTAssertEqual(blank.sourceDisplay, "—")
    }
}
