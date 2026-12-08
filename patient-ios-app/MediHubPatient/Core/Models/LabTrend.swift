import Foundation

// The reference-range bar and the trend of a lab result (r95-m item 6).
//
// One rule for the web portal and both apps. Its text is the web portal's
// `lab-range-trend.ts` (hospital-portal/src/app/patient-portal/
// my-lab-results/), and this file follows it term for term. Nothing here
// grades a value: the colour of a marker or a point is the status the server
// sent, read as is.

// MARK: - A number the lab reported

/// One exact number, with a dot or a comma as its decimal mark: `7.9`,
/// `7,9`, `-0.5`, `+2`, `140`. A comparator (`<0.5`), a ratio (`1/64`), a
/// word (`Négatif`), grouped digits (`1 200`) or a value with its unit glued
/// on is not one, and gets neither a bar nor a point on the trend.
enum LabNumber {
    static let pattern = "[-+]?[0-9]+(?:[.,][0-9]+)?"

    static func parse(_ raw: String?) -> Double? {
        guard let text = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              text.range(of: "^" + pattern + "$", options: .regularExpression) != nil
        else { return nil }
        return Double(text.replacingOccurrences(of: ",", with: "."))
    }
}

// MARK: - The server's flag as a colour

/// How a marker or a point is coloured: the server's status, never the
/// position of the value. NORMAL is green, ABNORMAL_LOW blue, ABNORMAL_HIGH
/// and ABNORMAL amber, CRITICAL red; anything else, and a result nothing
/// graded, is grey.
enum LabFlagTone: Equatable {
    case normal, low, high, abnormal, critical, none

    init(status: String?) {
        switch (status ?? "").trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "NORMAL": self = .normal
        case "ABNORMAL_LOW", "LOW": self = .low
        case "ABNORMAL_HIGH", "HIGH": self = .high
        case "ABNORMAL": self = .abnormal
        case "CRITICAL": self = .critical
        default: self = .none
        }
    }

    /// A result nothing graded is grey whatever its status says (a NORMAL
    /// that was never compared with a range).
    init(result: LabResultDTO) {
        self = result.isPending || result.isUngraded ? .none : LabFlagTone(status: result.status)
    }
}

extension LabResultDTO {
    /// Released, not flagged abnormal, and never compared with a reference
    /// range: the server said so (`unitMismatch`, `gradeUnknown`) or sent a
    /// status that is not a grade.
    var isUngraded: Bool {
        guard !isPending, !isAbnormal, !isCritical else { return false }
        let wire = (status ?? "").trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        return unitMismatch == true || gradeUnknown == true || wire == "UNKNOWN"
    }
}

// MARK: - The reference range as numbers

/// The limits read back from the reference text the server sends with a
/// result.
///
/// The patient list carries the range as one string, written by
/// `PatientLabResultGrade.formatReferenceRange`: `3.5 - 5.1 mmol/L`,
/// `>= 40 mg/dL`, `<= 5`. Two limits are written with a spaced hyphen and
/// kept only when the high one is above the low one. A qualitative test's
/// range is its expected answer (« Négatif »), which has no limits and reads
/// as nil here: it keeps its text and gets no bar.
struct LabReferenceBounds: Equatable {
    let low: Double?
    let high: Double?
    /// The unit written after the limits, when the range carries one.
    let unit: String?

    private static let number = "(" + LabNumber.pattern + ")"
    private static let unitTail = "(?:\\s+(\\S.*))?"

    static func parse(_ raw: String?) -> LabReferenceBounds? {
        guard let text = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else { return nil }
        if let parts = groups("^" + number + "\\s+[-–]\\s+" + number + unitTail + "$", in: text) {
            guard let low = LabNumber.parse(parts[0]), let high = LabNumber.parse(parts[1]), high > low
            else { return nil }
            return LabReferenceBounds(low: low, high: high, unit: unitText(parts[2]))
        }
        if let parts = groups("^(<=|>=|<|>|≤|≥)\\s*" + number + unitTail + "$", in: text),
           let sign = parts[0], let limit = LabNumber.parse(parts[1]) {
            let upper = sign.hasPrefix("<") || sign == "≤"
            return LabReferenceBounds(low: upper ? nil : limit, high: upper ? limit : nil, unit: unitText(parts[2]))
        }
        return nil
    }

    /// The numeric range a result can be drawn against: the one the server
    /// sent, unless the result is unreleased, the server says the value was
    /// not compared with it (`unitMismatch`, `gradeUnknown`), or the range
    /// and the result **each** state a unit and the two differ (trimmed,
    /// case ignored). A range or a result with no unit is accepted: the
    /// server grades against it.
    static func comparable(for result: LabResultDTO) -> LabReferenceBounds? {
        guard !result.isPending, result.unitMismatch != true, result.gradeUnknown != true,
              let bounds = parse(result.referenceRange)
        else { return nil }
        let rangeUnit = LabUnit.key(bounds.unit)
        let resultUnit = LabUnit.key(result.unit)
        if !rangeUnit.isEmpty, !resultUnit.isEmpty, rangeUnit.lowercased() != resultUnit.lowercased() {
            return nil
        }
        return bounds
    }

    private static func unitText(_ raw: String?) -> String? {
        guard let unit = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !unit.isEmpty else { return nil }
        return unit
    }

    /// The capture groups of the first match, or nil when the text does not match.
    private static func groups(_ pattern: String, in text: String) -> [String?]? {
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text))
        else { return nil }
        return (1 ..< match.numberOfRanges).map { index in
            Range(match.range(at: index), in: text).map { String(text[$0]) }
        }
    }
}

// MARK: - The range bar

/// Where the shaded in-range part and the value's marker sit on the track,
/// as fractions of its width (0 = left edge, 1 = right edge).
///
/// Drawn for a released result whose value is one exact number and which has
/// a comparable range; otherwise there is no bar and the text range stays.
///
/// Two limits: the track is three equal thirds, one range-width below the
/// low limit, the range, one range-width above the high limit; the range is
/// the middle third. One limit (half-open): the limit is the centre of the
/// track and half the track spans the size of the limit (1 when the limit is
/// 0); the in-range half is shaded and stays open at its outer end. The
/// position is clamped to the track, and `clipped` says it had to be.
struct LabRangeBar: Equatable {
    let low: Double?
    let high: Double?
    let value: Double
    let bandStart: Double
    let bandEnd: Double
    /// The value's position, 0...1.
    let marker: Double
    /// The value is beyond the track: the marker sits at the edge.
    let clipped: Bool

    var openLow: Bool { low == nil }
    var openHigh: Bool { high == nil }

    init?(result: LabResultDTO) {
        guard let value = LabNumber.parse(result.value),
              let bounds = LabReferenceBounds.comparable(for: result)
        else { return nil }
        self.init(low: bounds.low, high: bounds.high, value: value)
    }

    init?(low: Double?, high: Double?, value: Double) {
        let raw: Double
        switch (low, high) {
        case (let low?, let high?):
            guard high > low else { return nil }
            raw = ((value - low) / (high - low) + 1) / 3
            bandStart = 1.0 / 3.0
            bandEnd = 2.0 / 3.0
        case (nil, let high?):
            raw = 0.5 + (value - high) / (2 * (high == 0 ? 1 : abs(high)))
            bandStart = 0
            bandEnd = 0.5
        case (let low?, nil):
            raw = 0.5 + (value - low) / (2 * (low == 0 ? 1 : abs(low)))
            bandStart = 0.5
            bandEnd = 1
        case (nil, nil):
            return nil
        }
        guard raw.isFinite else { return nil }
        self.low = low
        self.high = high
        self.value = value
        marker = min(max(raw, 0), 1)
        clipped = raw < 0 || raw > 1
    }
}

/// A unit as written, apart from surrounding spaces.
enum LabUnit {
    static func key(_ raw: String?) -> String {
        (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

// MARK: - The trend

/// One value of the test on the trend.
struct LabTrendPoint: Equatable, Identifiable {
    let id: String
    let value: Double
    let date: Date
    /// The value as the lab wrote it, alone (« 7,9 ») and with its unit
    /// (« 7,9 mmol/L »).
    let numberText: String
    let valueText: String
    /// The day (« 25/11/2026 »), and the day with its time for the list.
    let dateText: String
    let dateTimeText: String
    /// The server's flag in words, so colour is never the only signal.
    let statusText: String
    /// The laboratory corrected this result after releasing it.
    let corrected: Bool
    let tone: LabFlagTone
    /// The result the patient opened.
    let isCurrent: Bool
}

/// The values of one test over time, ending at the result a patient opened.
///
/// The opened result must be released, be one exact number, have a test code
/// and a date (when it was collected, else when it was resulted). The other
/// points are every other result the patient can see (all pages, each one
/// once) that is released, has the same test code (trimmed, exact), the same
/// unit (trimmed, exact; empty equals empty), is one exact number, has a
/// date, and is dated at or before the opened one. Oldest first (ties by
/// id), the opened result last, the last ten kept; nothing at all under two
/// points. A result in another unit is left out, never converted.
enum LabTrend {
    static let maxPoints = 10

    static func points(for result: LabResultDTO, in visible: [LabResultDTO]) -> [LabTrendPoint] {
        guard let last = point(result, isCurrent: true), let code = code(result) else { return [] }
        let unit = LabUnit.key(result.unit)
        var seen: Set<String> = [last.id]
        var earlier: [LabTrendPoint] = []
        for row in visible {
            guard code == self.code(row), unit == LabUnit.key(row.unit) else { continue }
            guard seen.insert(identity(row)).inserted,
                  let candidate = point(row, isCurrent: false),
                  candidate.date <= last.date
            else { continue }
            earlier.append(candidate)
        }
        earlier.sort { $0.date == $1.date ? $0.id < $1.id : $0.date < $1.date }
        let points = Array((earlier + [last]).suffix(maxPoints))
        return points.count >= 2 ? points : []
    }

    /// The band shaded behind the points: the opened result's own comparable
    /// range, or nil when it has none.
    static func band(for result: LabResultDTO) -> LabReferenceBounds? {
        LabReferenceBounds.comparable(for: result)
    }

    /// The vertical scale of the chart: every value and the band's limits,
    /// with some air. When every value is equal and there is no band, the
    /// axis is centred on the value (10 % of its size each way, or 1 each way
    /// when it is 0), so the points stay on the chart.
    static func axis(values: [Double], band: LabReferenceBounds?) -> ClosedRange<Double> {
        let all = values + [band?.low, band?.high].compactMap { $0 }
        guard let lowest = all.min(), let highest = all.max() else { return 0 ... 1 }
        if highest > lowest {
            let pad = (highest - lowest) * 0.15
            return (lowest - pad) ... (highest + pad)
        }
        let half = lowest == 0 ? 1 : abs(lowest) * 0.1
        return (lowest - half) ... (lowest + half)
    }

    /// The test code, or nil when the row has none: a name is never used to
    /// match, two tests can share one.
    private static func code(_ row: LabResultDTO) -> String? {
        let code = (row.testCode ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return code.isEmpty ? nil : code
    }

    private static func identity(_ row: LabResultDTO) -> String {
        row.id ?? (row.collectedAt ?? row.resultedAt ?? "") + "|" + (row.value ?? "")
    }

    private static func point(_ row: LabResultDTO, isCurrent: Bool) -> LabTrendPoint? {
        guard !row.isPending,
              let value = LabNumber.parse(row.value),
              let stamp = [row.collectedAt, row.resultedAt].compactMap({ $0 }).first(where: { !$0.isEmpty }),
              let date = PatientDate.parse(stamp)
        else { return nil }
        return LabTrendPoint(
            id: identity(row),
            value: value,
            date: date,
            numberText: (row.value ?? "").trimmingCharacters(in: .whitespacesAndNewlines),
            valueText: row.valueWithUnit ?? "",
            dateText: PatientDate.day(of: date),
            dateTimeText: PatientDate.dayTime(of: date),
            statusText: row.statusDisplay,
            corrected: row.corrected == true,
            tone: LabFlagTone(result: row),
            isCurrent: isCurrent
        )
    }
}
