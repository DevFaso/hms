import XCTest
@testable import MediHubPatient

/// Every date the patient reads follows the web portal: `dd/MM/yyyy`, a
/// 24-hour `HH:mm`, the clock of Ouagadougou. Never the wire's ISO text, and
/// never a day or an hour that moves with the phone's own timezone, language
/// or 12-hour setting.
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

    func testACalendarDateIsDayMonthYearInEveryLanguage() {
        for language in ["en", "fr", "es"] {
            LocalizationManager.shared.setLanguage(language)
            XCTAssertEqual(PatientDate.day("2026-11-25"), "25/11/2026", language)
            XCTAssertEqual(PatientDate.calendarDay("2026-11-25"), "25/11/2026", language)
            XCTAssertEqual(PatientDate.day("2026-05-09"), "09/05/2026", language)
        }
    }

    func testATimestampIsShownAsItsDayAndItsTimeOnTheTwentyFourHourClock() {
        for language in ["en", "fr", "es"] {
            LocalizationManager.shared.setLanguage(language)
            XCTAssertEqual(PatientDate.day("2026-05-09T14:05:00"), "09/05/2026", language)
            XCTAssertEqual(PatientDate.day("2026-05-09T14:05:00.123456"), "09/05/2026", language)
            XCTAssertEqual(PatientDate.display("2026-05-09T14:05:00"), "09/05/2026 14:05", language)
            XCTAssertEqual(PatientDate.display("2026-05-09T14:05:00.123456"), "09/05/2026 14:05", language)
            XCTAssertEqual(PatientDate.dayTime("2026-05-09T00:07:59"), "09/05/2026 00:07", language)
        }
    }

    /// An offset is honoured and converted to Ouagadougou (GMT all year).
    func testATimestampWithAnOffsetIsConvertedToOuagadougou() {
        XCTAssertEqual(PatientDate.display("2026-05-09T14:05:00Z"), "09/05/2026 14:05")
        XCTAssertEqual(PatientDate.display("2026-05-09T14:05:00+02:00"), "09/05/2026 12:05")
        XCTAssertEqual(PatientDate.display("2026-05-09T00:30:00.250+01:00"), "08/05/2026 23:30")
        XCTAssertEqual(PatientDate.zone.identifier, "Africa/Ouagadougou")
    }

    func testNothingMovesWithThePhonesTimezone() throws {
        for zone in ["Pacific/Kiritimati", "America/Los_Angeles", "Pacific/Pago_Pago", "Africa/Bamako"] {
            NSTimeZone.default = try XCTUnwrap(TimeZone(identifier: zone))
            XCTAssertEqual(PatientDate.calendarDay("1990-03-01"), "01/03/1990", zone)
            XCTAssertEqual(PatientDate.day("1990-03-01"), "01/03/1990", zone)
            // Even when the server sends a midnight timestamp for a birth date.
            XCTAssertEqual(PatientDate.calendarDay("1990-03-01T00:00:00Z"), "01/03/1990", zone)
            // A server LocalDateTime is the server's wall clock, not the phone's.
            XCTAssertEqual(PatientDate.display("2026-11-25T23:45:00"), "25/11/2026 23:45", zone)
            XCTAssertEqual(PatientDate.day("2026-11-25T23:45:00"), "25/11/2026", zone)
        }
    }

    func testAWallTimeLosesItsSeconds() {
        XCTAssertEqual(PatientDate.time("08:04:00"), "08:04")
        XCTAssertEqual(PatientDate.time("8:04"), "08:04")
        XCTAssertEqual(PatientDate.time("23:59:59.123"), "23:59")
        XCTAssertEqual(PatientDate.time("2026-05-09T14:05:00"), "14:05")
        XCTAssertEqual(PatientDate.time("midi"), "midi")
    }

    func testTextThatIsNotADateComesBackUnchanged() {
        XCTAssertEqual(PatientDate.day("next week"), "next week")
        XCTAssertEqual(PatientDate.calendarDay("soon"), "soon")
        XCTAssertEqual(PatientDate.dayTime("25/11/2026"), "25/11/2026")
        XCTAssertNil(PatientDate.display("invalid"))
        XCTAssertNil(PatientDate.display("2026-13-45"))
    }

    func testAVitalTimestampFollowsTheSameFormat() throws {
        let vital = try JSONDecoder().decode(
            VitalSignDTO.self, from: Data(#"{"recordedAt":"2026-05-09T14:05:00"}"#.utf8))
        let dayOnly = try JSONDecoder().decode(VitalSignDTO.self, from: Data(#"{"recordedAt":"2026-05-09"}"#.utf8))
        for language in ["en", "fr", "es"] {
            LocalizationManager.shared.setLanguage(language)
            XCTAssertEqual(vital.recordedDateDisplay, "09/05/2026 14:05", language)
            XCTAssertEqual(dayOnly.recordedDateDisplay, "09/05/2026", language)
        }
    }

    func testAnAppointmentTimeRangeDropsTheSeconds() throws {
        let slot = try JSONDecoder().decode(
            AppointmentDTO.self, from: Data(#"{"startTime":"08:04:00","endTime":"08:34:00"}"#.utf8))
        XCTAssertEqual(slot.timeRange, "08:04 – 08:34")
    }

    /// No screen formats a date by itself: a date formatter, a `.formatted`
    /// date style or a slice of the wire text in a view is how `2026-11-25`
    /// and an English « Apr 8, 2026 » reached the patient. `PatientDate` is
    /// the only place that turns a date into text.
    func testNoScreenFormatsADateByItself() throws {
        let features = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("MediHubPatient/Features")
        let walker = try XCTUnwrap(FileManager.default.enumerator(atPath: features.path))
        let banned = ["dateStyle", "timeStyle", "date: .abbreviated", "date: .long", "date: .numeric",
                      "time: .shortened", "prefix(10))", "prefix(16))", "\"MMM d, yyyy\""]
        var scanned = 0
        var offences: [String] = []
        for case let relative as String in walker where relative.hasSuffix(".swift") {
            scanned += 1
            let text = try String(contentsOf: features.appendingPathComponent(relative), encoding: .utf8)
            for (number, line) in text.components(separatedBy: "\n").enumerated() {
                let code = line.components(separatedBy: "//").first ?? line
                // Reading a wire date to compute with it is not showing it.
                if code.contains(".date(from:") { continue }
                for token in banned where code.contains(token) {
                    offences.append("\(relative):\(number + 1) \(token)")
                }
            }
        }
        XCTAssertGreaterThan(scanned, 20, "suspiciously few sources under \(features.path)")
        XCTAssertEqual(offences, [], "format dates with PatientDate")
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
