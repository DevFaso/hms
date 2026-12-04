import XCTest
@testable import MediHubPatient

final class InvoiceBalanceTests: XCTestCase {
    func testMissingBalanceStaysUnknownEvenWithInvoiceAmount() throws {
        let invoice = try JSONDecoder().decode(InvoiceDTO.self, from: Data(#"{"amount":1000,"balance":600}"#.utf8))
        XCTAssertNil(invoice.balanceDue)
    }

    func testDetailReadsInvoiceLinesAndRecordedPayment() throws {
        let data = Data("""
            {"invoice":{"id":"one","balanceDue":700},"items":[{"itemDescription":"Consultation","totalPrice":1000}],
             "payments":[{"amount":300,"status":"CONFIRMED","paymentMethod":"CASH"}]}
            """.utf8)
        let bill = try JSONDecoder().decode(HospitalInvoiceDetail.self, from: data)
        XCTAssertEqual(bill.invoice.balanceDue, 700)
        XCTAssertEqual(bill.items.first?.itemDescription, "Consultation")
        XCTAssertEqual(bill.payments.first?.amount, 300)
        XCTAssertEqual(bill.payments.first?.status, "CONFIRMED")
    }

    func testPartiallyPaidInvoiceUsesServerBalance() throws {
        let payload = #"{"content":[{"id":"one","totalAmount":1000,"amountPaid":300,"balanceDue":700}]}"#
        let page = try JSONDecoder().decode(PageDTO<InvoiceDTO>.self, from: Data(payload.utf8))
        XCTAssertEqual(try XCTUnwrap(page.content.first).balanceDue, 700)
    }
}
