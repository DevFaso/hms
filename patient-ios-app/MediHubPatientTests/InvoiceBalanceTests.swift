import XCTest
@testable import MediHubPatient

final class InvoiceBalanceTests: XCTestCase {
    func testPartiallyPaidInvoiceUsesServerBalance() throws {
        let payload = #"{"content":[{"id":"one","totalAmount":1000,"amountPaid":300,"balanceDue":700}]}"#
        let page = try JSONDecoder().decode(PageDTO<InvoiceDTO>.self, from: Data(payload.utf8))
        XCTAssertEqual(try XCTUnwrap(page.content.first).displayBalance, 700)
    }
}
