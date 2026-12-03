import XCTest
@testable import MediHubPatient

final class InvoiceDocumentsTests: XCTestCase {
    @MainActor
    func testConfirmedPaymentBelongsToTheSelectedInvoice() throws {
        let invoice = UUID()
        let payment = UUID()
        let statuses = ["CONFIRMED", "PENDING", "REJECTED", "REVERSED"]
        let rows = statuses.map { ["status": $0, "id": payment.uuidString, "amount": 200] as [String: Any] }
        let detail = try JSONDecoder().decode(InvoiceReceiptDetail.self, from: JSONSerialization.data(withJSONObject: ["payments": rows]))
        XCTAssertEqual(detail.receipts.map(\.status), ["CONFIRMED"])
        let base = "/me/patient/billing/invoices/" + invoice.uuidString.lowercased()
        XCTAssertEqual(InvoiceDocumentsView.path(invoice), base + "/pdf")
        XCTAssertEqual(InvoiceDocumentsView.path(invoice, payment: payment), base + "/payments/" + payment.uuidString.lowercased() + "/receipt")
    }

    func testOnlyPDFBytesCanBeExported() throws {
        let pdf = Data("%PDF-1.4".utf8)
        XCTAssertEqual(try InvoicePDFDocument(bytes: pdf, mime: "application/pdf").bytes, pdf)
        XCTAssertThrowsError(try InvoicePDFDocument(bytes: Data("{}".utf8), mime: "application/pdf"))
        XCTAssertThrowsError(try InvoicePDFDocument(bytes: pdf, mime: "application/json"))
    }
}
