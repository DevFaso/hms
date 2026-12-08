import SwiftUI

struct PatientRecordRequest: Decodable, Identifiable {
    let id: String
    let status: String
    let requestKind: String?
    let hospitalName: String?
    let requestedOn: String
    let purpose: String?
    let scopeDescription: String?
    let dueOn: String?
    let decisionNote: String?
    let decidedAt: String?
    let decidedByName: String?
    let copyDownloadable: Bool?
    let copyAvailableUntil: String?
}

struct NewPatientRecordRequest: Encodable {
    let hospitalId: String
    let requestKind: String
    let purpose: String
    let scopeDescription: String

    init?(hospital: String, kind: String, reason: String, description: String) {
        let trimmed = reason.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !hospital.isEmpty, !trimmed.isEmpty else { return nil }
        switch kind {
        case "COPY": scopeDescription = "FULL_RECORD"
        case "CORRECTION":
            let scope = description.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !scope.isEmpty else { return nil }
            scopeDescription = scope
        default: return nil
        }
        hospitalId = hospital
        requestKind = kind
        purpose = trimmed
    }
}

struct PatientRecordService {
    let client: APIClient
    func history() async throws -> [PatientRecordRequest] {
        try await client.get("/me/patient/roi-requests")
    }
    func submit(_ body: NewPatientRecordRequest) async throws -> PatientRecordRequest {
        try await client.post("/me/patient/roi-requests", body: body)
    }
}

struct RecordRightsView: View {
    private let service = PatientRecordService(client: .shared)
    @State private var rows: [PatientRecordRequest]?
    @State private var hospitals: [RecordHospital] = []
    @State private var hospital = ""
    @State private var kind = "COPY"
    @State private var reason = ""
    @State private var description = ""
    @State private var saving = false
    @State private var sent = false
    @State private var error: String?
    @State private var attempt = 0

    private var request: NewPatientRecordRequest? {
        NewPatientRecordRequest(hospital: hospital, kind: kind, reason: reason, description: description)
    }

    var body: some View {
        Form {
            Section {
                Text("rr_intro".localized)
                if let error {
                    Text(error)
                    Button("retry".localized) { attempt += 1 }
                }
                if sent { Text("rr_sent".localized) }
                Picker("rr_hospital".localized, selection: $hospital) {
                    Text("rr_hospital".localized).tag("")
                    ForEach(hospitals, id: \.hospitalId) { option in
                        Text(option.hospitalName ?? option.hospitalId).tag(option.hospitalId)
                    }
                }
                Picker("rr_kind".localized, selection: $kind) {
                    Text("rr_copy".localized).tag("COPY")
                    Text("rr_correction".localized).tag("CORRECTION")
                }
                TextField("rr_purpose".localized, text: $reason, axis: .vertical)
                if kind == "CORRECTION" {
                    TextField("rr_description".localized, text: $description, axis: .vertical)
                }
                Button("rr_submit".localized) {
                    guard let request, !saving else { return }
                    saving = true
                    sent = false
                    error = nil
                    Task { await submit(request) }
                }.disabled(request == nil)
            }.disabled(saving)
            Section("rr_history".localized) {
                if let rows {
                    if rows.isEmpty { Text("rr_empty".localized) }
                    ForEach(rows) { RecordRequestRow(row: $0) }
                } else if error == nil { ProgressView() }
            }
        }
        .navigationTitle("rr_title".localized)
        .task(id: attempt) {
            error = nil
            do {
                rows = try await service.history()
                let summary: HealthSummaryDTO = try await APIClient.shared.get(APIEndpoints.healthSummary)
                hospitals = summary.profile?.hospitalRecords ?? []
                if !hospitals.contains(where: { $0.hospitalId == hospital }) {
                    hospital = hospitals.count == 1 ? hospitals[0].hospitalId : ""
                }
            } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
    }

    private func submit(_ request: NewPatientRecordRequest) async {
        defer { saving = false }
        do {
            let added = try await service.submit(request)
            rows = [added] + (rows ?? []).filter { $0.id != added.id }
            reason = ""
            description = ""
            sent = true
        } catch { self.error = error.localizedDescription }
    }
}

private struct RecordRequestRow: View {
    let row: PatientRecordRequest
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text((row.requestKind == "CORRECTION" ? "rr_correction" : "rr_copy").localized).font(.headline)
            if let name = row.hospitalName { Text(name) }
            Text(["PENDING","FULFILLED","DENIED","CANCELLED"].contains(row.status)
                 ? ("rr_" + row.status.lowercased()).localized : row.status)
            Text(row.requestedOn)
            if let target = row.dueOn { Text("rr_target".localized + " " + target) }
            if let reason = row.purpose { Text(reason) }
            if row.requestKind == "CORRECTION", let description = row.scopeDescription { Text(description) }
            if let note = row.decisionNote { Text("rr_decision".localized + " " + note) }
            if let date = row.decidedAt { Text(PatientDate.dayTime(date)) }
            if let name = row.decidedByName { Text(name) }
            if row.copyDownloadable == true { ApprovedRecordCopyButton(id: row.id) }
            if row.copyDownloadable == true, let date = row.copyAvailableUntil {
                Text("rr_download_until".localized + " " + PatientDate.dayTime(date))
            } else if row.copyDownloadable == false { Text("rr_copy_expired".localized) }
        }
    }
}
