import SwiftUI

struct VitalsView: View {
    var embeddedInNav: Bool = true
    @StateObject private var vm = VitalsViewModel()
    @State private var selectedVital: VitalSignDTO?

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
            if vm.isLoading, vm.vitals.isEmpty {
                ProgressView("loading".localized)
            } else if vm.vitals.isEmpty, vm.errorMessage != nil {
                VStack {
                    Text("vital_history_failed".localized)
                    Button("retry".localized) { Task { await vm.load() } }
                }
            } else if vm.vitals.isEmpty {
                ContentUnavailableView("no_vitals".localized,
                                       systemImage: "heart.fill",
                                       description: Text("no_vitals_desc".localized))
            } else {
                ScrollView {
                    if let total = vm.total {
                        Text(String(format: "vital_record_total".localized, total))
                    }
                    // Latest readings card
                    if let latest = vm.vitals.first {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("latest_readings".localized).font(.headline).padding(.horizontal)
                            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                                if latest.systolicBpMmHg != nil {
                                    VitalTileView(label: "blood_pressure".localized, value: latest.bloodPressureDisplay, icon: "waveform.path.ecg", color: .red)
                                }
                                if latest.heartRateBpm != nil {
                                    VitalTileView(label: "heart_rate".localized, value: latest.heartRateDisplay, icon: "heart.fill", color: .pink)
                                }
                                if latest.temperatureCelsius != nil {
                                    VitalTileView(label: "temperature".localized, value: latest.temperatureDisplay, icon: "thermometer", color: .orange)
                                }
                                if latest.spo2Percent != nil {
                                    VitalTileView(label: "oxygen_saturation".localized, value: latest.oxygenDisplay, icon: "lungs.fill", color: .blue)
                                }
                                if latest.respiratoryRateBpm != nil {
                                    VitalTileView(label: "respiratory_rate".localized, value: latest.respiratoryRateDisplay, icon: "wind", color: .teal)
                                }
                                if latest.bloodGlucoseMgDl != nil {
                                    VitalTileView(label: "blood_glucose".localized, value: latest.bloodGlucoseDisplay, icon: "drop.fill", color: .indigo)
                                }
                                if latest.weightKg != nil {
                                    VitalTileView(label: "weight".localized, value: latest.weightDisplay, icon: "scalemass.fill", color: .purple)
                                }
                            }
                            .padding(.horizontal)
                        }
                        .padding(.top)
                    }

                    // History list
                    if vm.vitals.count > 1 {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("history".localized).font(.headline).padding(.horizontal).padding(.top)
                            ForEach(vm.vitals) { vital in
                                Button { selectedVital = vital } label: {
                                    VitalHistoryRow(vital: vital)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    } else if let only = vm.vitals.first {
                        Button { selectedVital = only } label: {
                            Text("vitals_full_details".localized)
                                .font(.subheadline).bold()
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 10)
                        }
                        .buttonStyle(.borderedProminent)
                        .padding()
                    }
                    if vm.errorMessage != nil { Text("vital_history_failed".localized) }
                    if vm.nextPage != nil {
                        Button((vm.errorMessage == nil ? "disclosures_load_more" : "retry").localized) {
                            Task { await vm.loadMore() }
                        }.disabled(vm.isLoading)
                    }
                }
            }
        }
        .navigationTitle("vitals_title".localized)
        .refreshable { await vm.load() }
        .sheet(item: $selectedVital) { vital in
            VitalDetailSheet(vital: vital)
        }
    }
}

// MARK: - Vital Tile (latest readings grid)
struct VitalTileView: View {
    let label: String
    let value: String
    let icon: String
    let color: Color

    var body: some View {
        VStack(spacing: 6) {
            Image(systemName: icon)
                .font(.title3)
                .foregroundColor(color)
            Text(value).font(.headline).bold()
            Text(label).font(.caption).foregroundColor(.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding()
        .background(color.opacity(0.08))
        .cornerRadius(14)
    }
}

// MARK: - History row
struct VitalHistoryRow: View {
    let vital: VitalSignDTO
    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(vital.recordedDateDisplay)
                    .font(.subheadline).bold()
                if let src = vital.source, !src.isEmpty {
                    Text(vital.sourceDisplay).font(.caption2).foregroundColor(.secondary)
                }
                HStack(spacing: 12) {
                    if vital.systolicBpMmHg != nil { Label(vital.bloodPressureDisplay, systemImage: "waveform.path.ecg").font(.caption) }
                    if vital.heartRateBpm != nil { Label(vital.heartRateDisplay, systemImage: "heart.fill").font(.caption) }
                    if vital.spo2Percent != nil { Label(vital.oxygenDisplay, systemImage: "lungs.fill").font(.caption) }
                    if vital.temperatureCelsius != nil { Label(vital.temperatureDisplay, systemImage: "thermometer").font(.caption) }
                }
                .foregroundColor(.secondary)
            }
            Spacer()
            Image(systemName: "chevron.right")
                .foregroundColor(.secondary)
                .font(.caption)
        }
        .padding()
        .background(Color(.secondarySystemBackground))
        .cornerRadius(12)
        .padding(.horizontal)
    }
}

// MARK: - Vital Detail Sheet
struct VitalDetailSheet: View {
    let vital: VitalSignDTO
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section("vitals_recorded".localized) {
                    if vital.recordedAt != nil {
                        HStack { Text("date".localized).foregroundColor(.secondary); Spacer(); Text(vital.recordedDateDisplay) }
                    }
                    if let src = vital.source, !src.isEmpty {
                        HStack { Text("vitals_source".localized).foregroundColor(.secondary); Spacer(); Text(vital.sourceDisplay) }
                    }
                    if let position = EnumLabel.label(.bodyPosition, vital.bodyPosition, rawFallback: true) {
                        LabeledContent("vitals_body_position".localized, value: position)
                    }
                    if let by = vital.recordedByName, !by.isEmpty {
                        HStack { Text("vitals_recorded_by".localized).foregroundColor(.secondary); Spacer(); Text(by) }
                    }
                }

                Section("vitals_readings".localized) {
                    ForEach(vital.allReadings, id: \.label) { reading in
                        HStack {
                            Text(reading.label).foregroundColor(.secondary)
                            Spacer()
                            Text(reading.value).bold()
                        }
                    }
                    if vital.allReadings.isEmpty {
                        Text("vitals_no_detail".localized).foregroundColor(.secondary)
                    }
                }

                if let notes = vital.notes, !notes.isEmpty {
                    Section("notes".localized) {
                        Text(notes)
                    }
                }
            }
            .navigationTitle("vitals_details_title".localized)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("done".localized) { dismiss() }
                }
            }
        }
    }
}

@MainActor
final class VitalsViewModel: ObservableObject {
    @Published var vitals: [VitalSignDTO] = []
    @Published var isLoading = false
    @Published var errorMessage: String?

    @Published var total: Int?
    @Published var nextPage: Int? = 0
    private let client: APIClient

    init(client: APIClient = .shared) { self.client = client }
    func load() async { await fetch(page: 0) }
    func loadMore() async {
        if let page = nextPage { await fetch(page: page) }
    }

    private func fetch(page: Int) async {
        guard !isLoading else { return }
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        do {
            let slice: PageDTO<VitalSignDTO> = try await client.get(
                "/me/patient/vitals/history",
                queryItems: [URLQueryItem(name: "page", value: String(page)), URLQueryItem(name: "size", value: "10")]
            )
            guard slice.number == page, let count = slice.totalElements, let pages = slice.totalPages else {
                throw APIError.unknown
            }
            var rows = page == 0 ? [] : vitals
            var seen = Set(rows.compactMap { $0.id })
            rows.append(contentsOf: slice.content.filter { row in
                guard let id = row.id else { return true }
                return seen.insert(id).inserted
            })
            vitals = rows
            total = count
            nextPage = page + 1 < pages ? page + 1 : nil
        } catch { if !Task.isCancelled { errorMessage = error.localizedDescription } }
    }
}
