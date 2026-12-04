import SwiftUI

struct AccountActivityRow: Codable, Identifiable {
    let id: String
    let eventType: String?
    let eventTimestamp: String?
    let eventDescription: String?
    let details: String?
    let ipAddress: String?
    let hospitalName: String?
    let status: String?

    var device: String? {
        guard let details, details.hasPrefix("device=") else { return nil }
        return String(details.dropFirst("device=".count)).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var visibleAddress: String? {
        guard let address = ipAddress?.trimmingCharacters(in: .whitespacesAndNewlines),
              !address.isEmpty else { return nil }
        let host = address.lowercased()
        if host == "::1" || host.hasPrefix("fc") || host.hasPrefix("fd") || host.hasPrefix("fe80:") {
            return nil
        }
        let v4 = host.hasPrefix("::ffff:") ? String(host.dropFirst(7)) : host
        let parts = v4.split(separator: ".").compactMap { Int($0) }
        if parts.count == 4 {
            switch (parts[0], parts[1]) {
            case (10, _), (127, _), (172, 16...31), (192, 168), (169, 254): return nil
            default: break
            }
        }
        return address
    }
}

struct AccountActivityView: View {
    @State private var rows: [AccountActivityRow] = []
    @State private var total: Int?
    @State private var loading = true
    @State private var error: String?

    var body: some View {
        Group {
            if loading { ProgressView("loading".localized) }
            else if let error {
                ContentUnavailableView {
                    Label("error".localized, systemImage: "exclamationmark.circle")
                } description: {
                    Text(error)
                } actions: {
                    Button("retry".localized) { Task { await load() } }
                }
            } else if rows.isEmpty {
                ContentUnavailableView("account_activity_empty".localized, systemImage: "clock")
            } else {
                List {
                    if let total { Text(String(format: "records_server_total".localized, total)) }
                    ForEach(rows) { row in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(label(row.eventType)).font(.headline)
                            if let time = row.eventTimestamp.flatMap(RecordDateTime.display) { Text(time).font(.caption) }
                            if let device = row.device { Text(device) }
                            if let address = row.visibleAddress { Text(address) }
                            if let hospital = row.hospitalName { Text(hospital) }
                            if let status = row.status { Text(label(status)) }
                        }
                    }
                }
            }
        }
        .navigationTitle("account_activity".localized)
        .task { await load() }
    }

    private func label(_ code: String?) -> String {
        let key = "activity_" + (code ?? "").lowercased()
        let value = key.localized
        return value == key ? "account_activity".localized : value
    }

    @MainActor private func load() async {
        loading = true
        rows = []
        error = nil
        defer { loading = false }
        guard let id = await AuthManager.shared.ensureUserId() else {
            error = "error_not_signed_in".localized
            return
        }
        do {
            let result: ([AccountActivityRow], Int?) = try await APIClient.shared.allRecordPages("/audit-logs/user/\(id)", size: 20)
            guard AuthManager.shared.currentUserId == id else {
                error = "error_not_signed_in".localized
                return
            }
            rows = result.0
            total = result.1
        } catch {
            self.error = error.localizedDescription
        }
    }
}

enum RecordDateTime {
    static func display(_ raw: String) -> String? {
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        var date = iso.date(from: raw)
        iso.formatOptions = [.withInternetDateTime]
        if date == nil { date = iso.date(from: raw) }
        if date == nil {
            let local = DateFormatter()
            local.locale = Locale(identifier: "en_US_POSIX")
            local.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
            date = local.date(from: String(raw.prefix(19)))
        }
        guard let date else { return nil }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: LocalizationManager.shared.currentLanguage)
        formatter.dateStyle = .short
        formatter.timeStyle = .short
        return formatter.string(from: date)
    }
}
