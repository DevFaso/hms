import XCTest
@testable import MediHubPatient

final class AccountActivityTests: XCTestCase {
    func testPrivateNetworkAddressesAreHiddenAndPublicAddressesRemainVisible() throws {
        for address in ["::1", "10.0.0.2", "::ffff:192.168.1.2", "172.31.5.2", "fd00::1", "169.254.0.1"] {
            XCTAssertNil(try row(address).visibleAddress, address)
        }
        XCTAssertEqual(try row("203.0.113.9").visibleAddress, "203.0.113.9")
    }

    @MainActor
    func testLaterActivityPagesKeepTheServerTotal() async throws {
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { request in
            let page = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "page" }?.value
            let second = page == "1"
            return (200, StubURLProtocol.json(["success": true, "data": [
                "content": [["id": second ? "later" : "first"]], "totalPages": 2, "totalElements": 31, "last": second
            ]]))
        }
        let (rows, count): ([AccountActivityRow], Int?) = try await StubURLProtocol.client().allRecordPages("/audit-logs/user/fixture")
        XCTAssertEqual(rows.map(\.id), ["first", "later"])
        XCTAssertEqual(count, 31)
    }

    private func row(_ address: String) throws -> AccountActivityRow {
        try JSONDecoder().decode(AccountActivityRow.self, from: StubURLProtocol.json(["id": "row", "ipAddress": address]))
    }
}
