import XCTest
@testable import MediHubPatient

final class VitalReadingLanguageTests: XCTestCase {
    func testRespiratoryReadingUsesTheSelectedLanguageInTileAndDetail() throws {
        let vital = try JSONDecoder().decode(VitalSignDTO.self, from: Data(#"{"respiratoryRateBpm":18}"#.utf8))
        let manager = LocalizationManager.shared
        let previous = manager.currentLanguage
        let saved = UserDefaults.standard.string(forKey: "app_language")
        defer {
            manager.setLanguage(previous)
            UserDefaults.standard.set(saved, forKey: "app_language")
        }
        for (language, label, value) in [
            ("en", "Respiratory Rate", "18 breaths/min"),
            ("fr", "Fréquence respiratoire", "18 respirations/min"),
            ("es", "Frecuencia respiratoria", "18 respiraciones/min")
        ] {
            manager.setLanguage(language)
            XCTAssertEqual(vital.respiratoryRateDisplay, value)
            XCTAssertEqual(vital.allReadings.first?.label, label)
            XCTAssertEqual(vital.allReadings.first?.value, value)
        }
    }
}
