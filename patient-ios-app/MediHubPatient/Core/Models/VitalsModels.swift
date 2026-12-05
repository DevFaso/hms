import Foundation

// MARK: - Vitals Models (matches PatientVitalSignResponseDTO)

struct VitalSignDTO: Codable, Identifiable {
    let id: String?
    let patientId: String?
    let registrationId: String?
    let hospitalId: String?
    let hospitalName: String?
    let recordedByStaffId: String?
    let recordedByAssignmentId: String?
    let recordedByName: String?
    let source: String?
    let temperatureCelsius: Double?
    let heartRateBpm: Int?
    let respiratoryRateBpm: Int?
    let systolicBpMmHg: Int?
    let diastolicBpMmHg: Int?
    let spo2Percent: Int?
    let bloodGlucoseMgDl: Int?
    let weightKg: Double?
    let bodyPosition: String?
    let notes: String?
    let clinicallySignificant: Bool?
    let recordedAt: String?
    let createdAt: String?
    let updatedAt: String?

    // Computed display helpers

    var sourceDisplay: String {
        guard let src = source?.trimmingCharacters(in: .whitespacesAndNewlines), !src.isEmpty else { return "—" }
        // `source` is free text on the server: a value this build has no label
        // for is shown humanised ("WARD_MONITOR" → "Ward monitor"), never
        // hidden behind "Unknown".
        let label = EnumLabel.label(.vitalSource, src, rawFallback: true) ?? src
        guard label == src else { return label }
        let words = src.replacingOccurrences(of: "_", with: " ")
            .replacingOccurrences(of: "-", with: " ")
            .lowercased()
        return words.prefix(1).uppercased() + String(words.dropFirst())
    }

    var bloodPressureDisplay: String {
        guard let s = systolicBpMmHg, let d = diastolicBpMmHg else { return "—" }
        return "\(s)/\(d) mmHg"
    }

    var heartRateDisplay: String {
        heartRateBpm.map { "\($0) bpm" } ?? "—"
    }

    var temperatureDisplay: String {
        guard let t = temperatureCelsius else { return "—" }
        return String(format: "%.1f °C", t)
    }

    var oxygenDisplay: String {
        spo2Percent.map { "\($0)%" } ?? "—"
    }

    var respiratoryRateDisplay: String {
        respiratoryRateBpm.map { String(format: "vitals_breaths_per_minute".localized, $0) } ?? "—"
    }

    var bloodGlucoseDisplay: String {
        bloodGlucoseMgDl.map { "\($0) mg/dL" } ?? "—"
    }

    var weightDisplay: String {
        guard let w = weightKg else { return "—" }
        return String(format: "%.1f kg", w)
    }

    /// Display value for the most prominent reading
    var displayValue: String {
        if let s = systolicBpMmHg, let d = diastolicBpMmHg { return "\(s)/\(d) mmHg" }
        if let hr = heartRateBpm { return "\(hr) bpm" }
        if let t = temperatureCelsius { return String(format: "%.1f °C", t) }
        if let o2 = spo2Percent { return "\(o2)%" }
        if let w = weightKg { return String(format: "%.1f kg", w) }
        if let rr = respiratoryRateBpm { return "\(rr) /min" }
        if let bg = bloodGlucoseMgDl { return "\(bg) mg/dL" }
        return "—"
    }

    /// All available readings for detail display
    var allReadings: [(label: String, value: String)] {
        var readings: [(String, String)] = []
        if let s = systolicBpMmHg, let d = diastolicBpMmHg { readings.append(("blood_pressure".localized, "\(s)/\(d) mmHg")) }
        if let hr = heartRateBpm { readings.append(("heart_rate".localized, "\(hr) bpm")) }
        if let rr = respiratoryRateBpm { readings.append(("respiratory_rate".localized, String(format: "vitals_breaths_per_minute".localized, rr))) }
        if let o2 = spo2Percent { readings.append(("oxygen_saturation".localized, "\(o2)%")) }
        if let t = temperatureCelsius { readings.append(("temperature".localized, String(format: "%.1f °C", t))) }
        if let bg = bloodGlucoseMgDl { readings.append(("blood_glucose".localized, "\(bg) mg/dL")) }
        if let w = weightKg { readings.append(("weight".localized, String(format: "%.1f kg", w))) }
        return readings
    }

    /// Formatted date for display
    var recordedDateDisplay: String {
        guard let raw = recordedAt else { return "—" }
        if let timestamp = RecordDateTime.display(raw) { return timestamp }
        let parser = DateFormatter()
        parser.locale = Locale(identifier: "en_US_POSIX")
        parser.dateFormat = "yyyy-MM-dd"
        guard let date = parser.date(from: raw) else { return raw }
        return date.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted)
            .locale(Locale(identifier: LocalizationManager.shared.currentLanguage)))
    }
}
