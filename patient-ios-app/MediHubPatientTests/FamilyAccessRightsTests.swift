import Combine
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

    func testRefreshDuringRevocationStillClearsOtherFamilyScreens() async throws {
        defer { StubURLProtocol.reset() }
        let vm = FamilyAccessViewModel(client: StubURLProtocol.client())
        let other = FamilyAccessViewModel()
        let rows = try JSONDecoder().decode([ProxyResponse].self, from: Data(
            #"[{"id":"fixture","revocableByMe":true}]"#.utf8))
        vm.grantedByMe = rows
        other.accessIHave = rows

        // Let the DELETE complete only after pull-to-refresh has started a new read.
        let refreshStarted = DispatchSemaphore(value: 0)
        let observation = vm.$isLoading.dropFirst().filter { $0 }.prefix(1).sink { _ in
            refreshStarted.signal()
        }
        defer { observation.cancel() }
        StubURLProtocol.responder = { request in
            if request.httpMethod == "DELETE" {
                Task { @MainActor in await vm.loadAll() }
                guard refreshStarted.wait(timeout: .now() + 5) == .success else {
                    return (503, Data())
                }
                return (204, Data())
            }
            let data: Any = request.url?.path.hasSuffix("/profile") == true ? [:] as [String: Any] : []
            return (200, StubURLProtocol.json(["success": true, "data": data]))
        }
        await vm.revoke(proxyId: "fixture")
        XCTAssertTrue(other.accessIHave.isEmpty)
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
        // Count only this test's revocations: a refresh left over from another test
        // can still reach the shared stub after that test has finished.
        StubURLProtocol.responder = { request in
            if request.httpMethod == "DELETE" { attempts += 1 }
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
