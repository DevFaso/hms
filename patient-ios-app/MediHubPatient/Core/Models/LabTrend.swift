import Foundation

// MARK: - A number the lab reported

/// A result value that is one plain number: `7.9`, `7,9`, `-0.5`, `140`.
/// A censored value (`<0.5`), a titre (`1:160`), a word (`Négatif`) or a
/// value with its unit glued on is not one, and gets neither a bar nor a
/// point on the trend.
enum LabNumber {
    static func parse(_ raw: String?) -> Double? {
        guard let text = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              text.range(of: "^-?[0-9]+([.,][0-9]+)?$", options: .regularExpression) != nil
        else { return nil }
        return Double(text.replacingOccurrences(of: ",", with: "."))
    }
}

// MARK: - The reference range as numbers

/// The low and high limits read back from the reference text the server
/// sends with a result.
///
/// The patient list carries the range as one string, written by
/// `PatientLabResultGrade.formatReferenceRange`: `3.5 - 5.1 mmol/L`,
/// `>= 40 mg/dL`, `<= 5`. A qualitative test's range is its expected answer
/// (« Négatif »), which has no limits and reads as nil here: it keeps its
/// text and gets no bar. Nothing is graded from these numbers; the colour of
/// a result is the status the server sent.
struct LabReferenceBounds: Equatable {
    let low: Double?
    let high: Double?
    /// The unit written after the limits, when the range carries one.
    let unit: String?

    private static let number = "(-?[0-9]+(?:[.,][0-9]+)?)"
    private static let unitTail = "(?:\\s+(\\S.*))?"

    static func parse(_ raw: String?) -> LabReferenceBounds? {
        guard let text = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else { return nil }
        if let parts = groups("^" + number + "\\s*[-–]\\s*" + number + unitTail + "$", in: text),
           let low = LabNumber.parse(parts[0]), let high = LabNumber.parse(parts[1]), low <= high {
            return LabReferenceBounds(low: low, high: high, unit: unitText(parts[2]))
        }
        if let parts = groups("^(<=|>=|<|>|≤|≥)\\s*" + number + unitTail + "$", in: text),
           let sign = parts[0], let limit = LabNumber.parse(parts[1]) {
            let upper = sign.hasPrefix("<") || sign == "≤"
            return LabReferenceBounds(low: upper ? nil : limit, high: upper ? limit : nil, unit: unitText(parts[2]))
        }
        return nil
    }

    /// A unit starts with a letter, a percent sign or the like; a tail that
    /// starts with a digit means the text was not a plain range.
    private static func unitText(_ raw: String?) -> String? {
        guard let unit = raw?.trimmingCharacters(in: .whitespaces), !unit.isEmpty else { return nil }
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

/// Where the reference band and the value's marker sit on a bar, as
/// fractions of its width.
///
/// Drawn only for a released result whose value is a plain number and whose
/// range has numeric limits in the result's own unit. A two-sided range puts
/// the band in the middle half of the bar; a one-sided range (`<= 5`) is
/// half-open and runs to the edge on its open side. A value far outside the
/// range is pinned to the edge of the bar and never stretches the scale.
struct LabRangeBar: Equatable {
    let low: Double?
    let high: Double?
    let value: Double
    /// Start and end of the reference band, 0...1.
    let bandStart: Double
    let bandEnd: Double
    /// The value's position, 0...1.
    let marker: Double

    var openLow: Bool { low == nil }
    var openHigh: Bool { high == nil }

    init?(result: LabResultDTO) {
        guard !result.isPending, result.unitMismatch != true,
              let value = LabNumber.parse(result.value),
              let bounds = LabReferenceBounds.parse(result.referenceRange),
              LabUnit.agree(bounds.unit, result.unit)
        else { return nil }
        self.init(low: bounds.low, high: bounds.high, value: value)
    }

    init?(low: Double?, high: Double?, value: Double) {
        let axisStart: Double
        let axisEnd: Double
        switch (low, high) {
        case (let low?, let high?):
            guard low <= high else { return nil }
            let span = high > low ? high - low : max(abs(high), 1)
            axisStart = low - span / 2
            axisEnd = high + span / 2
        case (nil, let high?):
            let span = max(abs(high), 1)
            axisStart = high - span
            axisEnd = high + span / 2
        case (let low?, nil):
            let span = max(abs(low), 1)
            axisStart = low - span / 2
            axisEnd = low + span
        case (nil, nil):
            return nil
        }
        let width = axisEnd - axisStart
        func position(_ number: Double) -> Double { min(max((number - axisStart) / width, 0), 1) }
        self.low = low
        self.high = high
        self.value = value
        bandStart = low.map(position) ?? 0
        bandEnd = high.map(position) ?? 1
        marker = position(value)
    }
}

/// Whether two unit texts name the same unit. Compared as written, apart
/// from surrounding spaces: `mg/dL` and `mmol/L` are never the same, and
/// neither are `mg` and `Mg`.
enum LabUnit {
    static func key(_ raw: String?) -> String {
        (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// A range that carries no unit of its own is in the result's unit (the
    /// server writes a unit only when the range was configured with one).
    static func agree(_ rangeUnit: String?, _ resultUnit: String?) -> Bool {
        let range = key(rangeUnit)
        return range.isEmpty || range == key(resultUnit)
    }
}

// MARK: - The trend

/// One earlier value of the same test.
struct LabTrendPoint: Equatable, Identifiable {
    let id: String
    let value: Double
    let date: Date
    /// The value as the lab wrote it, alone (« 7,9 ») and with its unit
    /// (« 7,9 mmol/L »).
    let numberText: String
    let valueText: String
    /// The day, as every other date in the app (« 25/11/2026 »).
    let dateText: String
    let tone: StatusTone
    /// The result the patient opened.
    let isCurrent: Bool
}

/// The values of one test over time, for the result a patient opened.
///
/// Taken only from results the patient can already see. A point is a
/// **released** result of the **same test code** in the **same unit** whose
/// value is a plain number, dated no later than the opened result (the day
/// the sample was taken when the lab recorded it, else the day of the
/// result, which is the date the result itself shows). Oldest
/// first, the last ten, and nothing at all when fewer than two remain: one
/// point is not a trend. A result in another unit is left out, never
/// converted and never drawn on the same scale.
enum LabTrend {
    static let maxPoints = 10

    static func points(for result: LabResultDTO, in visible: [LabResultDTO]) -> [LabTrendPoint] {
        guard let current = point(result, isCurrent: true), let code = code(result) else { return [] }
        let unit = LabUnit.key(result.unit)
        var seen: Set<String> = [current.id]
        var points = [current]
        for row in visible {
            guard code == self.code(row), unit == LabUnit.key(row.unit),
                  let candidate = point(row, isCurrent: false),
                  candidate.date <= current.date,
                  seen.insert(candidate.id).inserted
            else { continue }
            points.append(candidate)
        }
        guard points.count >= 2 else { return [] }
        points.sort { $0.date == $1.date ? $0.id < $1.id : $0.date < $1.date }
        return Array(points.suffix(maxPoints))
    }

    /// The test code, or nil when the row has none: a name is never used to
    /// match, two tests can share one.
    private static func code(_ row: LabResultDTO) -> String? {
        let code = (row.testCode ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return code.isEmpty ? nil : code
    }

    private static func point(_ row: LabResultDTO, isCurrent: Bool) -> LabTrendPoint? {
        guard !row.isPending,
              let value = LabNumber.parse(row.value),
              let stamp = row.collectedAt ?? row.resultedAt,
              let date = PatientDate.parse(stamp)
        else { return nil }
        return LabTrendPoint(
            id: row.id ?? stamp + "|" + (row.value ?? ""),
            value: value,
            date: date,
            numberText: (row.value ?? "").trimmingCharacters(in: .whitespacesAndNewlines),
            valueText: row.valueWithUnit ?? "",
            dateText: PatientDate.day(of: date),
            tone: row.tone,
            isCurrent: isCurrent
        )
    }
}
