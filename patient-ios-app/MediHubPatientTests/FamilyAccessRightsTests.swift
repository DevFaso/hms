import XCTest
@testable import MediHubPatient

final class FamilyAccessRightsTests: XCTestCase {
    @MainActor
    func testFamilyActionsUseServerRightsAndVerifiedParentFlag() throws {
        let vm = FamilyAccessViewModel()
        let row = try JSONDecoder().decode(ProxyResponse.self, from: Data(#"{"id":"fixture","verifiedParentOrGuardian":true}"#.utf8))
        XCTAssertFalse(vm.mayRevoke(row))
        for band in ["UNDER_13", "AGE_13_14", "AGE_15_17", "ADULT"] {
            let grant = band == "ADULT"
            let revoke = grant || band == "AGE_15_17"
            let data = try JSONSerialization.data(withJSONObject: [
                "band": band, "grantFamilyAccess": grant, "revokeFamilyAccess": revoke
            ])
            let rights = try JSONDecoder().decode(FamilyAccessRights.self, from: data)
            vm.rights = rights
            XCTAssertEqual(rights.grantFamilyAccess, grant)
            XCTAssertEqual(rights.mayRevoke(verifiedParent: false), revoke)
            XCTAssertEqual(vm.mayRevoke(row), grant)
        }
    }
}
