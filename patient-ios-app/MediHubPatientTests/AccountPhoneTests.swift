import XCTest
@testable import MediHubPatient

final class AccountPhoneTests: XCTestCase {
    func testAccountAndRecordUseOneSelfScopedWrite() async throws {
        StubURLProtocol.reset()
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["phoneNumber": "+22600000002"])) }
        let service = OwnAccountPhoneClient(client: StubURLProtocol.client())
        _ = try await service.read()
        _ = try await service.save("+22600000002")
        XCTAssertEqual(StubURLProtocol.sent.map(\.method), ["GET", "PUT"])
        XCTAssertTrue(StubURLProtocol.sent.allSatisfy { $0.path.hasSuffix("/me/patient/account-phone") })
        XCTAssertEqual(StubURLProtocol.sent.last?.bodyJSON as? [String: String], ["phoneNumber": "+22600000002"])
    }
}
