import XCTest
@testable import MediHubPatient

final class PaymentDeclarationTests: XCTestCase {
    func testPendingDeclarationSurvivesReadingAnOtherwiseUnpaidInvoice() throws {
        let data = Data(#"{"id":"fixture","status":"SENT","balanceDue":900,"amountPaid":0,"pendingDeclaredAmount":600}"#.utf8)
        let invoice = try JSONDecoder().decode(InvoiceDTO.self, from: data)
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(invoice)) as? [String: Any])
        XCTAssertEqual(object["pendingDeclaredAmount"] as? Double, 600)
    }
}
