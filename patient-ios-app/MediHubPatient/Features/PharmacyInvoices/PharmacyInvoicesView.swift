import SwiftUI

struct PharmacyInvoicesView: View {
    var embeddedInNav: Bool = true
    @StateObject private var vm = PharmacyInvoicesViewModel()
    @State private var selectedTab = 0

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
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                if vm.paymentsAvailable { PharmacySummaryTile(title: "total_paid".localized, amount: vm.totalPaid, currency: vm.payments.first?.displayCurrency ?? "XOF") }
                if vm.claimsAvailable { PharmacySummaryTile(title: "total_claimed".localized, amount: vm.totalClaimed, currency: vm.claims.first?.displayCurrency ?? "XOF") }
            }
            .padding()

            Picker("pharmacy_invoices".localized, selection: $selectedTab) {
                Text("payments".localized).tag(0)
                Text("claims".localized).tag(1)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)

            if vm.isLoading, vm.payments.isEmpty, vm.claims.isEmpty {
                Spacer()
                ProgressView("loading".localized)
                Spacer()
            } else if (selectedTab == 0 && !vm.paymentsAvailable) || (selectedTab == 1 && !vm.claimsAvailable) {
                Button("retry".localized) { Task { await vm.load() } }
            } else if selectedTab == 0 {
                paymentList
            } else {
                claimList
            }
        }
        .navigationTitle("pharmacy_invoices".localized)
        .refreshable { await vm.load() }
        .overlay(alignment: .bottom) {
            if let error = vm.errorMessage {
                Text(error)
                    .font(.caption)
                    .foregroundStyle(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(Color.red)
                    .clipShape(Capsule())
                    .padding()
            }
        }
    }

    private var paymentList: some View {
        Group {
            if vm.payments.isEmpty {
                ContentUnavailableView("no_pharmacy_payments".localized, systemImage: "cross.case", description: Text("no_pharmacy_payments_desc".localized))
            } else {
                List(vm.payments) { payment in
                    PharmacyPaymentRow(payment: payment)
                }
                .listStyle(.insetGrouped)
            }
        }
    }

    private var claimList: some View {
        Group {
            if vm.claims.isEmpty {
                ContentUnavailableView("no_pharmacy_claims".localized, systemImage: "doc.text.magnifyingglass", description: Text("no_pharmacy_claims_desc".localized))
            } else {
                List(vm.claims) { claim in
                    PharmacyClaimRow(claim: claim)
                }
                .listStyle(.insetGrouped)
            }
        }
    }
}

private struct PharmacySummaryTile: View {
    let title: String
    let amount: Double
    let currency: String

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.caption)
                .foregroundStyle(.secondary)
            Text("\(amount, specifier: "%.0f") \(currency)")
                .font(.headline)
                .foregroundStyle(Color("BrandPrimaryText"))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .background(Color("BrandPrimary").opacity(0.08))
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }
}

private struct PharmacyPaymentRow: View {
    let payment: PharmacyPaymentDTO

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(payment.displayMethod).font(.headline)
                Spacer()
                Text("\(payment.amount ?? 0, specifier: "%.0f") \(payment.displayCurrency)")
                    .font(.headline)
                    .foregroundStyle(.green)
            }
            if let createdAt = payment.createdAt {
                Text(String(createdAt.prefix(16)).replacingOccurrences(of: "T", with: " "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            if let reference = payment.referenceNumber, !reference.isEmpty {
                Text(String(format: "reference_format".localized, reference))
                    .font(.caption)
            }
            if let notes = payment.notes, !notes.isEmpty {
                Text(notes).font(.caption).foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 4)
    }
}

private struct PharmacyClaimRow: View {
    let claim: PharmacyClaimDTO

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(claim.coverageReference ?? "claim".localized).font(.headline)
                Spacer()
                Text("\(claim.amount ?? 0, specifier: "%.0f") \(claim.displayCurrency)")
                    .font(.headline)
            }
            StatusBadge(text: claim.displayStatus, color: claim.claimStatus == "PAID" ? "green" : "orange")
            if let date = claim.submittedAt ?? claim.createdAt {
                Text(String(date.prefix(16)).replacingOccurrences(of: "T", with: " "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            if let reason = claim.rejectionReason, !reason.isEmpty {
                Text(reason).font(.caption).foregroundStyle(.red)
            }
            if let notes = claim.notes, !notes.isEmpty {
                Text(notes).font(.caption).foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 4)
    }
}

@MainActor
final class PharmacyInvoicesViewModel: ObservableObject {
    @Published var payments: [PharmacyPaymentDTO] = []
    @Published var claims: [PharmacyClaimDTO] = []
    @Published var isLoading = false
    @Published var errorMessage: String?

    var totalPaid: Double { payments.paidTotal }
    var totalClaimed: Double { claims.reduce(0) { $0 + ($1.amount ?? 0) } }

    @Published private(set) var paymentsAvailable = false
    @Published private(set) var claimsAvailable = false
    private let client: APIClient

    init(client: APIClient = .shared) { self.client = client }

    func load() async {
        guard !isLoading else { return }
        isLoading = true
        defer { isLoading = false }
        errorMessage = nil
        async let loadedPayments: [PharmacyPaymentDTO] = allRows(APIEndpoints.pharmacyPayments)
        async let loadedClaims: [PharmacyClaimDTO] = allRows(APIEndpoints.pharmacyClaims)
        var errors: [String] = []
        do {
            payments = try await loadedPayments
            paymentsAvailable = true
        } catch {
            payments = []
            paymentsAvailable = false
            errors.append(String(format: "pharmacy_payments_load_failed".localized, error.localizedDescription))
        }
        do {
            claims = try await loadedClaims
            claimsAvailable = true
        } catch {
            claims = []
            claimsAvailable = false
            errors.append(String(format: "pharmacy_claims_load_failed".localized, error.localizedDescription))
        }
        errorMessage = errors.isEmpty ? nil : errors.joined(separator: "\n")
    }

    private func allRows<Row: Codable & Identifiable>(_ path: String) async throws -> [Row] where Row.ID == String? {
        var rows: [Row] = []
        var seen = Set<String>()
        var index = 0
        while true {
            let page: PageDTO<Row> = try await client.get(path, queryItems: [
                URLQueryItem(name: "page", value: String(index)), URLQueryItem(name: "size", value: "50")
            ])
            guard page.number == index, let pages = page.totalPages else { throw APIError.unknown }
            rows.append(contentsOf: page.content.filter { row in row.id.map { seen.insert($0).inserted } ?? true })
            index += 1
            if index >= pages { return rows }
        }
    }
}
