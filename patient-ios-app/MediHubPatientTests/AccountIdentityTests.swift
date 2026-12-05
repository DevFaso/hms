import XCTest
@testable import MediHubPatient

final class AccountIdentityTests: XCTestCase {
    func testReadsAccountAndSendsOnlyChangedNames() async throws {
        StubURLProtocol.reset()
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { _ in
            (200, StubURLProtocol.json(["id": "signed-in", "firstName": "Marie", "lastName": "Exemple"]))
        }
        let service = OwnAccountService(client: StubURLProtocol.client())
        let account = try await service.read(id: "signed-in")
        _ = try await service.save(id: account.id, names: AccountNames(firstName: "Anne", lastName: nil))
        XCTAssertEqual(StubURLProtocol.sent.map(\.method), ["GET", "PUT"])
        XCTAssertTrue(StubURLProtocol.sent.allSatisfy { $0.path.hasSuffix("/users/signed-in") })
        XCTAssertEqual(StubURLProtocol.sent.last?.bodyJSON as? [String: String], ["firstName": "Anne"])
    }
}
