import XCTest
@testable import MediHubPatient

@MainActor
final class FamilyAccessRightsTests: XCTestCase {
    func testGrantShowsLocalizedFallbackAndTheServerRefusal() async {
        defer { StubURLProtocol.reset() }
        let vm = FamilyAccessViewModel(client: StubURLProtocol.client())
        vm.rights = FamilyAccessRights(band: "ADULT", grantFamilyAccess: true, revokeFamilyAccess: true)
        let grant = ProxyGrantRequest(proxyUsername: "fixture", relationship: "OTHER", permissions: "ALL",
                                     expiresAt: nil, notes: nil)
        StubURLProtocol.responder = { _ in (403, StubURLProtocol.json(["message": "Accès refusé."])) }
        let refused = await vm.grant(grant)
        XCTAssertEqual(refused, "Accès refusé.")
        vm.rights = FamilyAccessRights(band: "ADULT", grantFamilyAccess: true, revokeFamilyAccess: true)
        StubURLProtocol.responder = { _ in (500, Data()) }
        let fallback = await vm.grant(grant)
        XCTAssertEqual(fallback, "error_unknown".localized)
    }

    func testSignOutClearsAllFamilyLists() throws {
        let vm = FamilyAccessViewModel()
        let row = try JSONDecoder().decode(ProxyResponse.self, from: Data(#"{"id":"fixture"}"#.utf8))
        vm.grantedByMe = [row]
        vm.accessIHave = [row]
        AuthManager.shared.logout()
        XCTAssertTrue(vm.grantedByMe.isEmpty)
        XCTAssertTrue(vm.accessIHave.isEmpty)
    }

    func testRefusedRevokeDisplaysTheServerReasonAndClearsOtherRows() async throws {
        defer { StubURLProtocol.reset() }
        let reason = "Cette action nécessite un parent."
        var attempts = 0
        StubURLProtocol.responder = { _ in
            attempts += 1
            return (403, StubURLProtocol.json(["message": reason]))
        }
        let rows = try JSONDecoder().decode([ProxyResponse].self, from: Data(
            #"[{"id":"allowed","revocableByMe":true,"verifiedParentOrGuardian":true},{"id":"blocked"}]"#.utf8))
        let vm = FamilyAccessViewModel(client: StubURLProtocol.client())
        let other = FamilyAccessViewModel()
        other.accessIHave = rows
        vm.grantedByMe = rows
        await vm.revoke(proxyId: "blocked")
        XCTAssertEqual(attempts, 0)
        await vm.revoke(proxyId: "allowed")
        XCTAssertEqual(attempts, 1)
        XCTAssertEqual(vm.errorMessage, reason)
        XCTAssertTrue(other.accessIHave.isEmpty)
    }
}
