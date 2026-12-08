import SwiftUI
import UniformTypeIdentifiers

struct InvoiceReceiptDetail: Decodable {
    struct Payment: Decodable, Identifiable {
        let id: UUID
        let amount: Decimal
        let status: String?
        let paymentDate: String?
    }

    let payments: [Payment]
    var receipts: [Payment] { payments.filter { $0.status == "CONFIRMED" } }
}

struct InvoicePDFDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.pdf]
    let bytes: Data

    init(bytes: Data, mime: String?) throws {
        guard mime?.lowercased() == "application/pdf", bytes.starts(with: Data("%PDF-".utf8)) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        self.bytes = bytes
    }

    init(configuration: ReadConfiguration) throws {
        try self.init(bytes: configuration.file.regularFileContents ?? Data(), mime: "application/pdf")
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: bytes)
    }
}

struct InvoiceDocumentsView: View {
    let invoiceId: UUID
    @Environment(\.dismiss) private var dismiss
    @State private var receipts: [InvoiceReceiptDetail.Payment]?
    @State private var failed = false
    @State private var downloadFailed = false
    @State private var reload = 0
    @State private var request: Download?
    @State private var document: InvoicePDFDocument?
    @State private var exporting = false
    @State private var filename = ""

    private enum Download: Equatable {
        case invoice
        case receipt(UUID)
    }

    static func path(_ invoice: UUID, payment: UUID? = nil) -> String {
        let base = APIEndpoints.invoices + "/" + invoice.uuidString.lowercased()
        if let payment { return base + "/payments/" + payment.uuidString.lowercased() + "/receipt" }
        return base + "/pdf"
    }

    var body: some View {
        NavigationStack {
            List {
                Button("billing_invoice_pdf".localized) { request = .invoice }
                    .disabled(request != nil || exporting)
                Section("billing_receipts".localized) {
                    if failed {
                        Text("billing_file_error".localized)
                        Button("retry".localized) { reload += 1 }
                    } else if let receipts {
                        if receipts.isEmpty { Text("billing_no_receipts".localized) }
                        ForEach(receipts) { row in
                            let amount = row.amount.formatted(.currency(code: BillingView.currencyCode))
                            Button(String(format: "billing_receipt_row".localized, row.paymentDate.map(PatientDate.day) ?? "", amount)) {
                                request = .receipt(row.id)
                            }.disabled(request != nil || exporting)
                        }
                    } else { ProgressView() }
                }
                if request != nil { ProgressView() }
                if downloadFailed { Text("billing_file_error".localized) }
            }
            .sheetBar("billing_invoice_documents".localized) {
                Button("close".localized) { dismiss() }
            }
        }
        .task(id: reload) {
            failed = false
            receipts = nil
            do {
                let detail: InvoiceReceiptDetail = try await APIClient.shared.get(
                    APIEndpoints.invoices + "/" + invoiceId.uuidString.lowercased()
                )
                try Task.checkCancellation()
                receipts = detail.receipts
            } catch { if !Task.isCancelled { failed = true } }
        }
        .task(id: request) {
            guard let request else { return }
            document = nil
            downloadFailed = false
            let payment: UUID?
            switch request {
            case .invoice: payment = nil
            case .receipt(let id): payment = id
            }
            do {
                let file = try await APIClient.shared.downloadFile(Self.path(invoiceId, payment: payment))
                try Task.checkCancellation()
                document = try InvoicePDFDocument(bytes: file.data, mime: file.mimeType)
                filename = payment == nil ? "billing_invoice_filename".localized : "billing_receipt_filename".localized
                exporting = true
            } catch { if !Task.isCancelled { downloadFailed = true } }
            self.request = nil
        }
        .fileExporter(isPresented: $exporting, document: document, contentType: .pdf, defaultFilename: filename) { result in
            document = nil
            if case .failure = result { downloadFailed = true }
        }
        .onChange(of: exporting) { _, presented in
            if !presented { document = nil }
        }
    }
}
