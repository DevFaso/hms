import XCTest
@testable import MediHubPatient

final class LabHistoryTests: XCTestCase {
    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    @MainActor
    func testProxyUsesOnlyScopedPagesAndClearsResultsOnRefusal() async {
        StubURLProtocol.reset()
        var refused = false
        StubURLProtocol.responder = { request in
            if request.url?.path.hasSuffix("/proxy-access/child/lab-results/count") == true {
                return (200, StubURLProtocol.json(["success": true, "data": 29]))
            }
            guard let url = request.url, url.path.hasSuffix("/proxy-access/child/lab-results"),
                  let params = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
                  params.contains(URLQueryItem(name: "limit", value: "21")) else { return (404, Data()) }
            if refused { return (403, Data()) }
            let second = params.contains(URLQueryItem(name: "offset", value: "20"))
            let rows = (second ? [21] : Array(1...21)).map { ["id":"visible-\($0)", "status":"CORRECTED", "released":true] as [String: Any] }
            return (200, StubURLProtocol.json(["success":true, "data":rows]))
        }
        let vm = LabResultsViewModel(grantor: "child", client: StubURLProtocol.client())
        await vm.load()
        XCTAssertEqual(vm.results.count, 20)
        XCTAssertTrue(vm.hasMore)
        XCTAssertEqual(vm.total, 29)
        await vm.load(start: 20)
        XCTAssertEqual(vm.results.compactMap { $0.id }, ["visible-21"])
        XCTAssertFalse(vm.hasMore)
        refused = true
        await vm.load()
        XCTAssertNotNil(vm.errorMessage)
        XCTAssertTrue(vm.results.isEmpty)
        XCTAssertNil(vm.total)
        XCTAssertEqual(StubURLProtocol.sent.count, 4)
    }

    @MainActor
    func testOwnListRetainsPendingAndUnknownAndUsesOwnTotal() async {
        StubURLProtocol.reset()
        StubURLProtocol.responder = { request in
            let data: Any = request.url?.path.hasSuffix("/count") == true ? 2 : [
                ["id":"pending", "released":false], ["id":"unknown", "released":true, "status":"UNRECOGNIZED"]
            ] as [[String: Any]]
            return (200, StubURLProtocol.json(["success":true, "data":data]))
        }
        let vm = LabResultsViewModel(client: StubURLProtocol.client())
        await vm.load()
        XCTAssertEqual(vm.total, 2)
        XCTAssertEqual(vm.results.compactMap { $0.id }, ["pending", "unknown"])
        XCTAssertEqual(vm.results.first?.isPending, true)
    }
}
