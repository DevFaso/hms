import XCTest
@testable import MediHubPatient

@MainActor
final class DocumentHistoryTests: XCTestCase {
    func testOlderDocumentAndFailedSecondPageRetry() async {
        defer { StubURLProtocol.reset() }
        var refuse = false
        StubURLProtocol.responder = { request in
            let query = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems ?? []
            let second = query.contains(URLQueryItem(name: "page", value: "1"))
            if second && refuse { return (403, Data()) }
            let rows = second ? [["id": "older"]] : (0..<50).map { ["id": "fixture-\($0)"] }
            return (200, StubURLProtocol.json(["success": true, "data": ["content": rows, "last": second,
                                                        "totalPages": 2, "totalElements": 51, "size": 50]]))
        }
        let vm = DocumentsViewModel(client: StubURLProtocol.client())
        await vm.load()
        XCTAssertEqual(vm.documents.count, 51)
        XCTAssertEqual(vm.documents.last?.id, "older")
        refuse = true
        await vm.load()
        XCTAssertNotNil(vm.errorMessage)
        XCTAssertTrue(vm.documents.isEmpty)
        refuse = false
        await vm.load()
        XCTAssertNil(vm.errorMessage)
        XCTAssertEqual(vm.documents.count, 51)
    }
}
