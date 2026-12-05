import XCTest
@testable import MediHubPatient

final class SharingRightsTests: XCTestCase {
    @MainActor
    func testRefusedSharingReadShowsReasonAndClearsFamilyLists() async throws {
        defer { StubURLProtocol.reset() }
        let reason = "Le partage est protégé."
        StubURLProtocol.responder = { _ in (403, StubURLProtocol.json(["message": reason])) }
        let family = FamilyAccessViewModel()
        family.accessIHave = try JSONDecoder().decode([ProxyResponse].self, from: Data(#"[{"id":"fixture"}]"#.utf8))
        let sharing = SharingPrivacyViewModel(client: StubURLProtocol.client())
        await sharing.loadOptOut()
        XCTAssertEqual(sharing.optOutError, reason)
        XCTAssertTrue(family.accessIHave.isEmpty)
    }

    @MainActor
    func testSharingFormUsesThePermissionForTheRequestedDirection() throws {
        for (close, reopen) in [(false, false), (true, false), (true, true)] {
            let data = try JSONSerialization.data(withJSONObject: [
                "id": "fixture", "portalRights": ["closeSharing": close, "reopenSharing": reopen]
            ])
            let profile = try JSONDecoder().decode(SharingPrivacyViewModel.SharingProfile.self, from: data)
            let rights = try XCTUnwrap(profile.portalRights)
            XCTAssertEqual(rights.canChange(optedOut: false), close)
            XCTAssertEqual(rights.canChange(optedOut: true), reopen)
            let vm = SharingPrivacyViewModel()
            vm.rights = rights
            vm.openOptOutForm()
            XCTAssertEqual(vm.showOptOutForm, close)
        }
    }
}
