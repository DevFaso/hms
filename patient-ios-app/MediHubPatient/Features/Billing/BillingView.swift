import SwiftUI

struct BillingView: View {
    var embeddedInNav: Bool = true
    @StateObject private var vm = BillingViewModel()
    @State private var detailTarget: InvoiceDTO?
    @State private var documentsTarget: InvoiceDTO?
    @State private var payTarget: InvoiceDTO?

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
            if vm.isLoading, vm.invoices.isEmpty {
                ProgressView("billing_loading_invoices".localized)
            } else {
                VStack(spacing: 0) {
                    if let count = vm.invoiceCount {
                        Text(String(format: "records_server_total".localized, count))
                    }
                    if let error = vm.errorMessage {
                        Text(error).foregroundStyle(.red)
                        Button("retry".localized) { Task { await vm.load() } }
                    } else if vm.invoices.isEmpty {
                        ContentUnavailableView("no_invoices".localized,
                                               systemImage: "creditcard",
                                               description: Text("no_invoices_desc".localized))
                    } else {
                        List(vm.invoices) { invoice in
                            VStack(alignment: .leading) {
                                InvoiceRowView(invoice: invoice)
                                    .contentShape(Rectangle())
                                Button("hospital_invoice_details".localized) { detailTarget = invoice }
                                    .buttonStyle(.borderless)
                                if ["SENT", "PARTIALLY_PAID"].contains(invoice.status?.uppercased() ?? "") {
                                    Button("pay_now".localized) { payTarget = invoice }.buttonStyle(.borderless)
                                }
                                if let id = invoice.id, UUID(uuidString: id) != nil {
                                    Button("billing_invoice_documents".localized) { documentsTarget = invoice }
                                        .buttonStyle(.borderless)
                                }
                            }
                        }
                        .listStyle(.insetGrouped)
                    }
                }
            }
        }
        .navigationTitle("billing_title".localized)
        .refreshable { await vm.load() }
        .sheet(item: $detailTarget) { invoice in
            HospitalInvoiceSheet(invoiceId: invoice.id ?? "")
        }
        .alert("declaration_success".localized, isPresented: $vm.declarationSent) {
            Button("ok".localized) {}
        }
        .sheet(item: $documentsTarget) { invoice in
            if let id = invoice.id.flatMap(UUID.init(uuidString:)) {
                InvoiceDocumentsView(invoiceId: id)
            }
        }
        .sheet(item: $payTarget) { invoice in
            PaymentSheet(invoice: invoice, vm: vm)
        }
    }
}

extension BillingView {
    /// Invoices carry no currency field; every hospital on the platform bills
    /// in CFA francs, which the pharmacy screen already assumed. "USD" here
    /// was the scaffold's default, never a real currency for this app.
    static let currencyCode = "XOF"
}

struct InvoiceRowView: View {
    let invoice: InvoiceDTO
    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(invoice.invoiceNumber ?? "document_type_invoice".localized).font(.headline)
                if let desc = invoice.description {
                    Text(desc).font(.caption).foregroundColor(.secondary)
                }
                if let facility = invoice.displayFacility {
                    Text(facility).font(.caption2).foregroundColor(.secondary)
                }
                if let date = invoice.displayDate {
                    Text(date).font(.caption2).foregroundColor(.secondary)
                }
            }
            Spacer()
            VStack(alignment: .trailing, spacing: 4) {
                if let due = invoice.balanceDue {
                    Text(due, format: .currency(code: BillingView.currencyCode))
                        .font(.headline)
                        .foregroundColor(invoice.isPaid ? .secondary : .primary)
                }
                if let confirmed = invoice.amountPaid, confirmed > 0 {
                    LabeledContent("declaration_confirmed".localized) { Text(confirmed, format: .currency(code: BillingView.currencyCode)) }
                }
                if let pending = invoice.pendingDeclaredAmount, pending > 0 {
                    LabeledContent("declaration_pending".localized) { Text(pending, format: .currency(code: BillingView.currencyCode)) }
                }
                StatusBadge(text: EnumLabel.text(.invoiceStatus, invoice.status ?? "SENT"),
                            color: invoice.statusColor)
            }
        }
        .padding(.vertical, 4)
    }
}

// MARK: - Payment Sheet

struct PaymentSheet: View {
    let invoice: InvoiceDTO
    @ObservedObject var vm: BillingViewModel
    @Environment(\.dismiss) private var dismiss
    @State private var amount = ""
    @State private var selectedMethod = "MOBILE_MONEY"
    @State private var selectedOperator = ""
    @State private var reference = ""
    @State private var notes = ""
    @State private var isSubmitting = false
    @State private var errorMsg: String?

    private var numericAmount: Double? { Double(amount.replacingOccurrences(of: ",", with: ".")) }
    private var validationError: String? {
        PaymentDeclaration.error(amount: numericAmount, method: selectedMethod,
                                 provider: selectedOperator, reference: reference, notes: notes)
    }

    private let methods = ["CARD", "BANK_TRANSFER", "MOBILE_MONEY", "CASH"]

    var body: some View {
        NavigationStack {
            Form {
                Section("payment_invoice".localized) {
                    HStack {
                        Text(invoice.invoiceNumber ?? "payment_invoice".localized)
                        Spacer()
                        if let due = invoice.balanceDue { Text(due, format: .currency(code: BillingView.currencyCode)) }
                    }
                }

                Section("payment_amount".localized) {
                    TextField("payment_amount_placeholder".localized, text: $amount)
                        .keyboardType(.decimalPad)

                }

                Section("payment_method".localized) {
                    Picker("payment_method".localized, selection: $selectedMethod) {
                        ForEach(methods, id: \.self) { m in
                            Text(EnumLabel.text(.paymentMethod, m)).tag(m)
                        }
                    }
                    .pickerStyle(.segmented)
                }

                // Method, reference and notes are all stored with the
                // payment now, so the cashier can match a mobile-money
                // reference against the provider's statement.
                if selectedMethod == "MOBILE_MONEY" {
                    Picker("declaration_operator".localized, selection: $selectedOperator) {
                        Text("declaration_operator".localized).tag("")
                        ForEach(PaymentDeclaration.operators, id: \.self) { code in
                            Text(("declaration_" + code.lowercased()).localized).tag(code)
                        }
                    }
                }
                Section((selectedMethod == "CASH" ? "payment_reference_optional" : "declaration_reference").localized) {
                    TextField("payment_reference_placeholder".localized, text: $reference)
                }

                Section("notes_optional".localized) {
                    TextField("notes".localized, text: $notes)
                }

                if let validationError { Text(validationError.localized).foregroundStyle(.red) }
                if let err = errorMsg {
                    Section {
                        Text(err).foregroundColor(.red)
                    }
                }
            }
            .navigationTitle("declaration_title".localized)
            .interactiveDismissDisabled(isSubmitting)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("cancel".localized) { dismiss() }.disabled(isSubmitting)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("declaration_submit".localized) {
                        Task { await submitPayment() }
                    }
                    .disabled(isSubmitting || validationError != nil)
                }
            }
        }
    }

    private func submitPayment() async {
        guard !isSubmitting, validationError == nil, let value = numericAmount, let id = invoice.id else { return }
        isSubmitting = true
        errorMsg = nil
        let req = PatientPaymentRequest(
            mobileMoneyOperator: selectedMethod == "MOBILE_MONEY" ? selectedOperator : nil,
            amount: value,
            paymentMethod: selectedMethod,
            transactionReference: reference.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : reference.trimmingCharacters(in: .whitespacesAndNewlines),
            notes: notes.isEmpty ? nil : notes
        )
        do {
            guard try await vm.declare(req, invoiceID: id) else { isSubmitting = false; return }
            await vm.load()
            dismiss()
            vm.declarationSent = true
        } catch {
            errorMsg = error.localizedDescription
        }
        isSubmitting = false
    }
}

extension InvoiceDTO: Hashable {
    static func == (lhs: InvoiceDTO, rhs: InvoiceDTO) -> Bool {
        lhs.id == rhs.id
    }

    func hash(into hasher: inout Hasher) {
        hasher.combine(id)
    }
}

@MainActor
final class BillingViewModel: ObservableObject {
    private let client: APIClient
    private var declaring = false
    init(client: APIClient = .shared) { self.client = client }

    func declare(_ request: PatientPaymentRequest, invoiceID: String) async throws -> Bool {
        guard !declaring else { return false }
        declaring = true
        defer { declaring = false }
        let updated: InvoiceDTO = try await client.post(APIEndpoints.payInvoice(id: invoiceID), body: request)
        if updated.id == invoiceID, let index = invoices.firstIndex(where: { $0.id == invoiceID }) {
            invoices[index] = updated
        }
        return true
    }

    @Published var declarationSent = false
    @Published var invoices: [InvoiceDTO] = []
    @Published var isLoading = false
    @Published var errorMessage: String?

    @Published var invoiceCount: Int?

    func load() async {
        guard !isLoading else { return }
        isLoading = true
        errorMessage = nil
        do {
            let result: ([InvoiceDTO], Int?) = try await client.allRecordPages(APIEndpoints.invoices)
            invoices = result.0
            invoiceCount = result.1
        } catch {
            errorMessage = error.localizedDescription
        }
        isLoading = false
    }
}

private struct HospitalInvoiceSheet: View {
    let invoiceId: String
    @State private var detail: HospitalInvoiceDetail?
    @State private var failed = false
    @State private var attempt = 0
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if let detail {
                    LabeledContent("outstanding_balance".localized) {
                        if let due = detail.invoice.balanceDue { Text(due, format: .currency(code: BillingView.currencyCode)) }
                    }
                    ForEach(Array(detail.items.enumerated()), id: \.offset) { _, line in
                        LabeledContent(line.itemDescription ?? "") {
                            if let price = line.totalPrice { Text(price, format: .currency(code: BillingView.currencyCode)) }
                        }
                    }
                    Section("hospital_invoice_payments".localized) {
                        if detail.payments.isEmpty { Text("hospital_invoice_no_payments".localized) }
                        ForEach(Array(detail.payments.enumerated()), id: \.offset) { _, payment in
                            LabeledContent([EnumLabel.label(.paymentMethod, payment.paymentMethod), payment.statusLabel].compactMap { $0 }.joined(separator: " / ")) {
                                Text(payment.amount, format: .currency(code: BillingView.currencyCode))
                            }
                        }
                    }
                } else if failed {
                    Text("hospital_invoice_unavailable".localized)
                    Button("retry".localized) { attempt += 1 }
                } else { ProgressView() }
            }.navigationTitle("hospital_invoice_details".localized)
            .toolbar { Button("close".localized) { dismiss() } }
        }
        .task(id: attempt) {
            failed = false
            do {
                let bill: HospitalInvoiceDetail = try await APIClient.shared.get(APIEndpoints.invoices + "/" + invoiceId)
                guard bill.invoice.id == invoiceId else { throw APIError.unknown }
                detail = bill
            } catch { failed = true }
        }
    }
}
