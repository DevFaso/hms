import XCTest
@testable import MediHubPatient

final class PaymentDeclarationTests: XCTestCase {
    func testChecksRemainingAmountOperatorReferenceAndSensitiveDigits() throws {
        let invoice = try JSONDecoder().decode(InvoiceDTO.self, from: Data(#"{"balanceDue":900,"pendingDeclaredAmount":600}"#.utf8))
        XCTAssertEqual(invoice.declarable, 300)
        func check(_ amount: Double = 300, method: String = "MOBILE_MONEY", provider: String = "MOOV_MONEY",
                   reference: String = "TEST-REF", notes: String = "") -> String? {
            PaymentDeclaration.error(amount: amount, limit: invoice.declarable, method: method, provider: provider, reference: reference, notes: notes)
        }
        XCTAssertNil(check())
        XCTAssertNotNil(check(301))
        XCTAssertNotNil(check(2.5))
        XCTAssertNotNil(check(provider: ""))
        XCTAssertNotNil(check(reference: " "))
        XCTAssertNil(check(method: "CASH", provider: "", reference: ""))
        XCTAssertNotNil(check(notes: "test 4111 1111-1111 1111"))
    }

    @MainActor
    func testRefusedDeclarationCanBeRetriedAndSuccessfulResponseKeepsConfirmedAmountSeparate() async throws {
        defer { StubURLProtocol.reset() }
        let model = BillingViewModel(client: StubURLProtocol.client())
        let initial = Data(#"{"id":"fixture","balanceDue":900,"amountPaid":0}"#.utf8)
        model.invoices = [try JSONDecoder().decode(InvoiceDTO.self, from: initial)]
        let form = PatientPaymentRequest(mobileMoneyOperator: "MOOV_MONEY", amount: 300, paymentMethod: "MOBILE_MONEY",
                                         transactionReference: "TEST-REF", notes: nil)
        StubURLProtocol.responder = { _ in (409, StubURLProtocol.json(["message": "fixture"])) }
        do {
            _ = try await model.declare(form, invoiceID: "fixture")
            XCTFail("Expected the cashier's refusal")
        } catch {
            XCTAssertNil(model.invoices.first?.pendingDeclaredAmount)
        }
        StubURLProtocol.responder = { _ in
            (200, StubURLProtocol.json(["success": true, "data": ["id": "fixture", "balanceDue": 900,
                                                                  "amountPaid": 0, "pendingDeclaredAmount": 300]]))
        }
        let submitted = try await model.declare(form, invoiceID: "fixture")
        XCTAssertTrue(submitted)
        XCTAssertEqual(model.invoices.first?.pendingDeclaredAmount, 300)
        XCTAssertEqual(model.invoices.first?.amountPaid, 0)
        let sent = try XCTUnwrap(StubURLProtocol.sent.last)
        XCTAssertEqual(sent.method, "POST")
        XCTAssertTrue(sent.path.hasSuffix("/billing/invoices/fixture/pay"))
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: sent.body ?? Data()) as? [String: Any])
        XCTAssertEqual(body["mobileMoneyOperator"] as? String, "MOOV_MONEY")
    }

    func testPendingDeclarationSurvivesReadingAnOtherwiseUnpaidInvoice() throws {
        let data = Data(#"{"id":"fixture","status":"SENT","balanceDue":900,"amountPaid":0,"pendingDeclaredAmount":600}"#.utf8)
        let invoice = try JSONDecoder().decode(InvoiceDTO.self, from: data)
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(invoice)) as? [String: Any])
        XCTAssertEqual(object["pendingDeclaredAmount"] as? Double, 600)
    }
}
