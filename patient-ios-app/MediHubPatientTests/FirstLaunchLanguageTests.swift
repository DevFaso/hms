import XCTest
@testable import MediHubPatient

final class FirstLaunchLanguageTests: XCTestCase {
    func testFreshInstallStartsInFrenchAndSavedChoicesSurviveRelaunch() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let manager = LocalizationManager(defaults: defaults)
        XCTAssertEqual(manager.currentLanguage, "fr")
        for code in ["en", "es", "fr"] {
            manager.setLanguage(code)
            XCTAssertEqual(LocalizationManager(defaults: defaults).currentLanguage, code)
        }
    }
}
