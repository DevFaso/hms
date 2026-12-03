import XCTest
@testable import MediHubPatient

final class PharmacyHistoryTests: XCTestCase {
    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    @MainActor
    func testTotalsIncludeOlderRowsAndFailedPageDoesNotProducePartialPaymentTotal() async {
        StubURLProtocol.reset()
        var refusePayment = false
        StubURLProtocol.responder = { request in
            guard let url = request.url, let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
            else { return (404, Data()) }
            let second = query.contains(URLQueryItem(name: "page", value: "1"))
            let payments = url.path.hasSuffix("/me/patient/pharmacy/payments")
            guard payments || url.path.hasSuffix("/me/patient/pharmacy/claims") else { return (404, Data()) }
            if payments && second && refusePayment { return (503, Data()) }
            let rows = (second ? [51] : Array(1...50)).map {
                ["id":String($0), "amount": payments ? 100 : 5, "status": $0 == 1 ? "VOIDED" : "PAID"] as [String:Any]
            }
            return (200, StubURLProtocol.json(["success":true, "data":["number":second ? 1 : 0, "totalPages":2, "content":rows]]))
        }
        let vm = PharmacyInvoicesViewModel(client: StubURLProtocol.client())
        await vm.load()
        XCTAssertEqual(vm.payments.count, 51)
        XCTAssertEqual(vm.totalPaid, 5000)
        XCTAssertEqual(vm.totalClaimed, 255)
        refusePayment = true
        await vm.load()
        XCTAssertTrue(vm.payments.isEmpty)
        XCTAssertNotNil(vm.errorMessage)
        XCTAssertEqual(vm.claims.count, 51)
    }
}
