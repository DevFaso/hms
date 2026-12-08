import Foundation

// MARK: - Every date the patient reads

/// The one place a date or a time is turned into text for the patient.
///
/// The web portal is the reference: a day reads `25/11/2026`, a time reads
/// `14:05` on the 24-hour clock, and both are those of Ouagadougou, where the
/// hospitals are, whatever the phone is set to. The app used to print the
/// wire text (`2026-11-25`), the device's medium style or a hand-written
/// English pattern, depending on the screen.
///
/// The pattern is the same in the three languages the app ships: it holds
/// digits only, so there is nothing to translate, and a patient who switches
/// language reads the same date.
enum PatientDate {
    /// Burkina Faso keeps GMT all year (no daylight saving).
    static let zone: TimeZone = TimeZone(identifier: "Africa/Ouagadougou") ?? .gmt

    static let dayPattern = "dd/MM/yyyy"
    static let timePattern = "HH:mm"

    // MARK: Wire text

    /// `25/11/2026`. A date-only wire value is a calendar date and is printed
    /// as written; a timestamp is shown as its day in Ouagadougou. Text that
    /// is not a date comes back unchanged, so nothing is ever blanked.
    static func day(_ raw: String) -> String {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.count == 10 { return calendarDay(value) }
        guard let date = parse(value) else { return raw }
        return day(of: date)
    }

    /// A calendar date (a birth date, an appointment day): the `yyyy-MM-dd`
    /// the server wrote, digit for digit, so no timezone can move it to the
    /// day before or after, even when it arrives as a midnight timestamp.
    static func calendarDay(_ raw: String) -> String {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parts = calendarParts(String(value.prefix(10))) else { return raw }
        return String(format: "%02d/%02d/%04d", parts.day, parts.month, parts.year)
    }

    /// `25/11/2026 14:05`, or nil when the text is not a timestamp. A
    /// date-only value has no time to show and reads as its day.
    static func display(_ raw: String) -> String? {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.count == 10 {
            return calendarParts(value) == nil ? nil : calendarDay(value)
        }
        guard let date = parse(value) else { return nil }
        return dayTime(of: date)
    }

    /// `display`, with the text as written when it is not a date.
    static func dayTime(_ raw: String) -> String {
        display(raw) ?? raw
    }

    /// `14:05` from a wall time (`14:05:00`) or from a timestamp.
    static func time(_ raw: String) -> String {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.contains("T"), let date = parse(value) { return time(of: date) }
        let pieces = value.split(separator: ":")
        guard pieces.count >= 2, let hour = Int(pieces[0]), let minute = Int(pieces[1].prefix(2)),
              (0 ..< 24).contains(hour), (0 ..< 60).contains(minute)
        else { return raw }
        return String(format: "%02d:%02d", hour, minute)
    }

    // MARK: Instants

    static func day(of date: Date) -> String { formatter(dayPattern).string(from: date) }

    static func time(of date: Date) -> String { formatter(timePattern).string(from: date) }

    static func dayTime(of date: Date) -> String {
        formatter(dayPattern + " " + timePattern).string(from: date)
    }

    /// The instant a wire timestamp names. One with an offset (`Z`, `+01:00`)
    /// is that instant. One without is a server `LocalDateTime`: the server
    /// writes those in UTC, which is also Ouagadougou's clock, so it is read
    /// as UTC and never as the phone's own zone.
    static func parse(_ raw: String) -> Date? {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard value.count >= 10 else { return nil }
        // Fractional seconds are never shown, and their length varies
        // (`.123`, `.123456`): dropped before parsing.
        value = value.replacingOccurrences(of: "\\.\\d+", with: "", options: .regularExpression)
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime]
        if let date = iso.date(from: value) { return date }
        let naive = DateFormatter()
        naive.calendar = Calendar(identifier: .gregorian)
        naive.locale = Locale(identifier: "en_US_POSIX")
        naive.timeZone = zone
        for (pattern, length) in [("yyyy-MM-dd'T'HH:mm:ss", 19), ("yyyy-MM-dd'T'HH:mm", 16), ("yyyy-MM-dd", 10)]
        where value.count == length {
            naive.dateFormat = pattern
            if let date = naive.date(from: value) { return date }
        }
        return nil
    }

    // MARK: Private

    private static func formatter(_ pattern: String) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.calendar = Calendar(identifier: .gregorian)
        // A fixed pattern needs the fixed locale: with the user's, a phone on
        // the 12-hour clock rewrites HH as a 12-hour field with AM/PM.
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = zone
        formatter.dateFormat = pattern
        return formatter
    }

    private static func calendarParts(_ text: String) -> (year: Int, month: Int, day: Int)? {
        let pieces = text.split(separator: "-", omittingEmptySubsequences: false)
        guard text.count == 10, pieces.count == 3,
              pieces[0].count == 4, pieces[1].count == 2, pieces[2].count == 2,
              let year = Int(pieces[0]), let month = Int(pieces[1]), let day = Int(pieces[2]),
              (1 ... 12).contains(month), (1 ... 31).contains(day)
        else { return nil }
        return (year, month, day)
    }
}
