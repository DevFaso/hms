import XCTest
@testable import MediHubPatient

final class VitalHistoryTests: XCTestCase {
    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    @MainActor
    func testLoadsOlderReadingsAfterRetryAndShowsServerTotal() async {
        StubURLProtocol.reset()
        var offline = true
        StubURLProtocol.responder = { request in
            guard let url = request.url, url.path.hasSuffix("/me/patient/vitals/history"),
                  let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
                  query.contains(URLQueryItem(name: "size", value: "10")) else { return (404, Data()) }
            let second = query.contains(URLQueryItem(name: "page", value: "1"))
            if second && offline { return (503, Data()) }
            let rows = (second ? [11] : Array(1...10)).map { ["id": String($0)] }
            return (200, StubURLProtocol.json(["success":true,"data":[
                "number":second ? 1 : 0, "totalElements":11, "totalPages":2, "content":rows
            ]]))
        }
        let vm = VitalsViewModel(client: StubURLProtocol.client())
        await vm.load()
        XCTAssertEqual(vm.total, 11)
        XCTAssertEqual(vm.vitals.count, 10)
        await vm.loadMore()
        XCTAssertNotNil(vm.errorMessage)
        XCTAssertEqual(vm.nextPage, 1)
        offline = false
        await vm.loadMore()
        XCTAssertEqual(vm.vitals.compactMap { $0.id }, (1...11).map { String($0) })
        XCTAssertNil(vm.nextPage)
    }
}
