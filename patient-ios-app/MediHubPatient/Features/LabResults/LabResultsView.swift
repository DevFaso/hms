import SwiftUI

struct LabResultsView: View {
    var embeddedInNav: Bool = true
    @StateObject private var vm: LabResultsViewModel

    init(embeddedInNav: Bool = true, grantor: String? = nil) {
        self.embeddedInNav = embeddedInNav
        _vm = StateObject(wrappedValue: LabResultsViewModel(grantor: grantor))
    }
    @State private var selectedResult: LabResultDTO?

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
            if vm.isLoading, vm.results.isEmpty {
                ProgressView("loading".localized)
            } else {
                List {
                    if let total = vm.total { Text(String(format: "lab_history_total".localized, total)) }
                    if let error = vm.errorMessage {
                        Text(error)
                        Button("retry".localized) { Task { await vm.retry() } }
                    } else if vm.results.isEmpty {
                        Text("no_lab_results".localized)
                    }
                    ForEach(vm.results) { result in
                        if vm.grantor == nil {
                            Button { selectedResult = result } label: { LabResultSummaryRow(result: result) }
                                .buttonStyle(.plain)
                        } else { LabResultSummaryRow(result: result) }
                    }
                    if vm.offset > 0 {
                        Button("lab_history_previous".localized) { Task { await vm.load(start: vm.offset - 20) } }
                            .disabled(vm.isLoading)
                    }
                    if vm.hasMore {
                        Button("lab_history_next".localized) { Task { await vm.load(start: vm.offset + 20) } }
                            .disabled(vm.isLoading)
                    }
                }.listStyle(.insetGrouped)
            }
        }
        .navigationTitle("lab_results_title".localized)
        .refreshable { await vm.load() }
        .onChange(of: vm.results.map { $0.id }) { _, ids in
            if let selected = selectedResult, !ids.contains(selected.id) { selectedResult = nil }
        }
        .sheet(item: $selectedResult) { result in
            LabResultDetailSheet(result: result)
        }
    }
}

// MARK: - Summary Row (list cell)
struct LabResultSummaryRow: View {
    let result: LabResultDTO

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Image(systemName: result.symbolName)
                        .foregroundColor(result.tone.symbolColor)
                    Text(result.testName ?? "test_name".localized).font(.headline)
                }
                if result.isPending {
                    Text("lab_result_pending".localized)
                        .font(.caption).foregroundColor(.secondary)
                } else {
                    if let value = result.valueWithUnit {
                        Text(value).font(.caption)
                    }
                    if let range = result.displayReferenceRange {
                        Text(String(format: "reference_with_value".localized, range))
                            .font(.caption).foregroundColor(.secondary)
                    }
                }
            }
            Spacer()
            VStack(alignment: .trailing, spacing: 4) {
                StatusBadge(text: result.statusDisplay, color: result.tone.badgeColor)
                Image(systemName: "chevron.right")
                    .foregroundColor(.secondary).font(.caption)
            }
        }
        .padding(.vertical, 4)
    }
}

// MARK: - Detail Sheet
struct LabResultDetailSheet: View {
    let result: LabResultDTO
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section("test_information".localized) {
                    detailRow("test_name".localized, result.testName ?? "—")
                    if let code = result.testCode, !code.isEmpty {
                        detailRow("test_code".localized, code)
                    }
                    HStack {
                        Text("status".localized).foregroundColor(.secondary)
                        Spacer()
                        StatusBadge(text: result.statusDisplay, color: result.tone.badgeColor)
                    }
                    if let lab = result.hospitalName, !lab.isEmpty {
                        detailRow("laboratory".localized, lab)
                    }
                }

                Section("lab_results_section".localized) {
                    if result.isPending {
                        // No value, no reference range and no interpretation:
                        // an unreleased result is redacted server-side and
                        // colouring it "normal" would tell the patient
                        // something untrue.
                        Label("lab_pending_explainer".localized, systemImage: "hourglass")
                            .foregroundColor(.secondary)
                    } else {
                        if let value = result.valueWithUnit {
                            detailRow("lab_value".localized, value)
                        }
                        if let range = result.displayReferenceRange {
                            detailRow("reference_range".localized, range)
                        }
                        if result.isCritical {
                            Label("lab_interpretation_critical".localized,
                                  systemImage: "exclamationmark.triangle.fill")
                                .foregroundColor(.red)
                        } else if result.isAbnormal {
                            Label("lab_interpretation_abnormal".localized,
                                  systemImage: "exclamationmark.circle")
                                .foregroundColor(.orange)
                        } else if result.isGradedNormal {
                            // Only when there WAS a range to be inside:
                            // PatientLabResultServiceImpl.resolveStatus returns
                            // NORMAL from statusOf(null) too, i.e. when nothing
                            // graded the row at all, and a qualitative result
                            // must not be told it is "within normal range".
                            Label("lab_interpretation_normal".localized,
                                  systemImage: "checkmark.circle.fill")
                                .foregroundColor(.green)
                        }
                    }
                }

                Section("lab_dates_section".localized) {
                    // Labelled "Ordered", not "Collected": PatientLabResultServiceImpl
                    // fills collectedAt from LabOrder.getOrderDatetime(), and LabOrder
                    // carries no sample-collection timestamp at all.
                    if let d = result.collectedAt {
                        detailRow("ordered_at".localized, String(d.prefix(10)))
                    }
                    // Not while pending: toResponse sets resultedAt BEFORE the
                    // redaction early-return (fetchRows sorts on resultDate), so
                    // an unreleased row still carries one — and printing
                    // "Resulted: 22/09" two rows under "the laboratory has not
                    // released this result yet" contradicts it.
                    if !result.isPending, let d = result.resultedAt {
                        detailRow("resulted".localized, String(d.prefix(10)))
                    }
                }

                // resolveStaffName returns nil whenever the order has no
                // staff, so a result can carry a performer and no orderer;
                // nesting one inside the other hid the performer entirely.
                if result.orderedBy?.isEmpty == false || result.performedBy?.isEmpty == false {
                    Section("provider".localized) {
                        if let orderedBy = result.orderedBy, !orderedBy.isEmpty {
                            detailRow("ordered_by".localized, orderedBy)
                        }
                        if let performedBy = result.performedBy, !performedBy.isEmpty {
                            detailRow("performed_by".localized, performedBy)
                        }
                    }
                }

                if let notes = result.notes, !notes.isEmpty {
                    Section("notes".localized) {
                        Text(notes)
                    }
                }
            }
            .navigationTitle("lab_result_details".localized)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("done".localized) { dismiss() }
                }
            }
        }
    }

    private func detailRow(_ label: String, _ value: String) -> some View {
        HStack {
            Text(label).foregroundColor(.secondary)
            Spacer()
            Text(value).bold()
        }
    }
}

@MainActor
final class LabResultsViewModel: ObservableObject, FamilyRecordHolder {
    private var generation = UUID()
    @Published var results: [LabResultDTO] = []
    @Published var isLoading = false
    @Published var errorMessage: String?

    @Published var total: Int?
    @Published var offset = 0
    @Published var hasMore = false
    let grantor: String?
    private let client: APIClient
    private var attemptedOffset = 0

    init(grantor: String? = nil, client: APIClient = .shared) {
        self.grantor = grantor
        self.client = client
        if grantor != nil { FamilyRecords.register(self) }
    }

    func clearFamilyRecords(reason: String?) {
        generation = UUID()
        results = []
        total = nil
        offset = 0
        hasMore = false
        errorMessage = reason
        isLoading = false
    }

    func retry() async { await load(start: attemptedOffset) }

    func load(start: Int = 0) async {
        guard !isLoading, start >= 0 else { return }
        isLoading = true
        attemptedOffset = start
        errorMessage = nil
        let request = generation
        defer { if request == generation { isLoading = false } }
        let path = grantor.map { APIEndpoints.proxyLabResults(patientId: $0) } ?? APIEndpoints.labResults
        do {
            let page: [LabResultDTO] = try await client.get(path, queryItems: [
                URLQueryItem(name: "offset", value: String(start)), URLQueryItem(name: "limit", value: "21")
            ])
            var serverTotal = total
            if start == 0 {
                do { serverTotal = try await client.get(path + "/count") }
                catch let APIError.httpError(code, message) where [401, 403].contains(code) {
                    throw APIError.httpError(statusCode: code, message: message)
                } catch { serverTotal = nil }
            }
            try Task.checkCancellation()
            guard request == generation else { return }
            total = serverTotal
            results = Array(page.prefix(20))
            offset = start
            hasMore = page.count > 20
        } catch {
            if Task.isCancelled || request != generation { return }
            var refused = false
            if case let APIError.httpError(code, _) = error { refused = [401, 403].contains(code) }
            if grantor != nil || refused {
                results = []
                total = nil
                hasMore = false
            }
            errorMessage = grantor == nil ? error.localizedDescription : FamilyRecords.failure(error)
        }
    }
}
