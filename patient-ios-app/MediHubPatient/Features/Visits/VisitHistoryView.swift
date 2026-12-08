import SwiftUI

// MARK: - Visit history (matches the web's my-visits)

/// The patient's visits, as the web portal lists them and nothing else.
///
/// A row carries the visit type and department, the practitioner and the
/// hospital, the date and the reason for the visit, and the status. Tapping
/// it opens the same detail the web shows under the row: type, date,
/// practitioner, hospital, department, reason, the doctor's assessment once
/// its note is signed (or that it is not finalised yet) and the status.
///
/// The screen used to carry a second « Summaries » tab. The web keeps
/// after-visit summaries on their own page, and so does the app
/// (`VisitSummariesView`, in the side menu), so the tab is gone from here.
struct VisitHistoryView: View {
    var embeddedInNav: Bool = true
    @StateObject private var vm = VisitHistoryViewModel()
    @State private var expandedId: String?

    var body: some View {
        if embeddedInNav {
            NavigationStack { content }
                .task { await vm.load() }
        } else {
            content
                .task { await vm.load() }
        }
    }

    private var content: some View {
        Group {
            if vm.isLoading, vm.encounters.isEmpty {
                ProgressView("loading".localized)
            } else if vm.encounters.isEmpty {
                ContentUnavailableView("screen_no_visits".localized, systemImage: "building.2.fill",
                                       description: Text("screen_no_visit_history_found".localized))
            } else {
                List(vm.encounters) { encounter in
                    VisitRow(encounter: encounter, expanded: expandedId == encounter.id) {
                        withAnimation { expandedId = expandedId == encounter.id ? nil : encounter.id }
                    }
                }
                .listStyle(.insetGrouped)
            }
        }
        .navigationTitle("visit_history".localized)
        .refreshable { await vm.load() }
    }
}

// MARK: - One visit

/// What a visit shows, kept out of the view so the field list is testable
/// against the web's: `my-visits.component.html`.
struct VisitPresentation: Equatable {
    /// « Consultation · Cardiologie »; the department falls back to « Général ».
    let title: String
    /// « Dr Awa Traoré · Hôpital … »; the practitioner falls back to « Praticien ».
    let subtitle: String
    /// « 25/11/2026 · Douleur thoracique ».
    let meta: String
    let status: String
    /// The rows of the detail, in the web's order.
    let details: [Detail]

    struct Detail: Equatable, Identifiable {
        let labelKey: String
        let value: String
        var id: String { labelKey }
    }

    init(_ encounter: EncounterDTO) {
        func text(_ raw: String?) -> String? {
            guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
            return value
        }
        let type = EnumLabel.text(.encounterType, encounter.encounterType)
        let department = text(encounter.departmentName) ?? "visit_general".localized
        let provider = text(encounter.staffName)
        let hospital = text(encounter.hospitalName)
        let day = text(encounter.encounterDate).map(PatientDate.day)
        let reason = text(encounter.reason)
        let status = EnumLabel.text(.encounterStatus, encounter.status)

        title = type + " · " + department
        subtitle = [provider ?? "visit_provider".localized, hospital].compactMap { $0 }.joined(separator: " · ")
        meta = [day, reason].compactMap { $0 }.joined(separator: " · ")
        self.status = status

        var rows = [Detail(labelKey: "visit_type_label", value: type)]
        if let day { rows.append(Detail(labelKey: "date", value: day)) }
        rows.append(Detail(labelKey: "visit_provider", value: provider ?? "visit_not_assigned".localized))
        if let hospital { rows.append(Detail(labelKey: "visit_hospital", value: hospital)) }
        rows.append(Detail(labelKey: "department", value: department))
        if let reason { rows.append(Detail(labelKey: "visit_reason", value: reason)) }
        // The assessment only once its note is signed; until then the
        // patient reads that it is not finalised, never a draft.
        if let assessment = text(encounter.signedAssessment) {
            rows.append(Detail(labelKey: "patient_visit_assessment", value: assessment))
        } else if encounter.notePendingSignature == true {
            rows.append(Detail(labelKey: "patient_visit_assessment", value: "patient_note_pending".localized))
        }
        rows.append(Detail(labelKey: "status", value: status))
        details = rows
    }
}

struct VisitRow: View {
    let encounter: EncounterDTO
    let expanded: Bool
    let toggle: () -> Void

    private var statusColor: String {
        switch encounter.status?.uppercased() {
        case "COMPLETED": return "green"
        case "CANCELLED", "LEFT_WITHOUT_BEING_SEEN": return "red"
        case "IN_PROGRESS", "TRIAGE", "WAITING_FOR_PHYSICIAN": return "blue"
        default: return "gray"
        }
    }

    var body: some View {
        let visit = VisitPresentation(encounter)
        VStack(alignment: .leading, spacing: 8) {
            Button(action: toggle) {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(visit.title).font(.headline)
                        Text(visit.subtitle).font(.subheadline).foregroundColor(.secondary)
                        if !visit.meta.isEmpty {
                            Text(visit.meta).font(.caption).foregroundColor(.secondary)
                        }
                    }
                    Spacer()
                    VStack(alignment: .trailing, spacing: 6) {
                        StatusBadge(text: visit.status, color: statusColor)
                        Image(systemName: expanded ? "chevron.up" : "chevron.down")
                            .font(.caption).foregroundColor(.secondary)
                    }
                }
            }
            .buttonStyle(.plain)
            .accessibilityHint(Text((expanded ? "visit_hide_details" : "visit_show_details").localized))

            if expanded {
                Divider()
                ForEach(visit.details) { row in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(row.labelKey.localized).font(.caption).bold().foregroundColor(.secondary)
                        Text(row.value).font(.subheadline)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
        .padding(.vertical, 4)
    }
}

// MARK: - The row the health-records screen shares

struct EncounterRowView: View {
    let encounter: EncounterDTO
    
    private var statusText: String {
        EnumLabel.text(.encounterStatus, encounter.status)
    }
    
    private var statusColor: String {
        switch encounter.status?.uppercased() {
        case "COMPLETED": return "green"
        case "CANCELLED", "LEFT_WITHOUT_BEING_SEEN": return "red"
        case "IN_PROGRESS", "TRIAGE", "WAITING_FOR_PHYSICIAN": return "blue"
        default: return "gray"
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                if let type = encounter.type {
                    Text(type).font(.caption).bold()
                        .padding(.horizontal, 6).padding(.vertical, 2)
                        .background(Color("BrandPrimary").opacity(0.1))
                        .foregroundColor(Color("BrandPrimaryText"))
                        .cornerRadius(4)
                }
                Spacer()
                StatusBadge(text: statusText, color: statusColor)
            }
            Text(encounter.providerName ?? "provider".localized).font(.headline)
            if let dept = encounter.department {
                Text(dept).font(.subheadline).foregroundColor(.secondary)
            }
            if encounter.notePendingSignature == true { Text("patient_note_pending".localized) }
            if let assessment = encounter.signedAssessment, !assessment.isEmpty {
                Text("patient_visit_assessment".localized).font(.caption)
                Text(assessment)
            }
            if let complaint = encounter.reason {
                Text(complaint).font(.caption).foregroundColor(.secondary).lineLimit(2)
            }
            if let date = encounter.date {
                Text(PatientDate.day(date)).font(.caption2).foregroundColor(.secondary)
            }
        }
        .padding(.vertical, 4)
    }
}

@MainActor
final class VisitHistoryViewModel: ObservableObject {
    @Published var encounters: [EncounterDTO] = []
    @Published var isLoading = false

    func load() async {
        isLoading = true
        encounters = await (try? APIClient.shared.get(APIEndpoints.encounters)) ?? []
        isLoading = false
    }
}
