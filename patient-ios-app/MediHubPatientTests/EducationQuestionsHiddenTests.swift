import XCTest
@testable import MediHubPatient

/// Owner decision 2026-12-26: a saved education question reaches nobody, so asking is hidden until
/// it does. Guard: the switch is off, every control that opens the ask sheet sits behind it, the
/// view model refuses on its own, and the patient is told what to do instead.
final class EducationQuestionsHiddenTests: XCTestCase {

    /// The app's education screen, read from this file's own path (see LocalizedKeyResolutionTests).
    private func screenSource() throws -> [String] {
        let url = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("MediHubPatient/Features/Education/EducationView.swift")
        return try String(contentsOf: url, encoding: .utf8).components(separatedBy: .newlines)
    }

    func testTheSwitchIsOff() {
        XCTAssertFalse(EducationQuestions.available)
    }

    func testEveryControlThatOpensTheAskSheetIsBehindTheSwitch() throws {
        let lines = try screenSource()
        let calls = lines.indices.filter { lines[$0].contains("vm.openAsk(") }
        XCTAssertEqual(calls.count, 4, "the four known ask entry points")
        for index in calls {
            // The gate is the enclosing `if`, at most two lines above the control.
            let gated = (max(0, index - 2)...index).contains { lines[$0].contains("if EducationQuestions.available") }
            XCTAssertTrue(gated, "line \(index + 1) opens the ask sheet outside the switch")
        }
    }

    @MainActor
    func testTheViewModelRefusesToOpenTheSheetOrToSendWhileAskingIsHidden() {
        let vm = EducationViewModel()
        vm.openAsk(nil)
        XCTAssertFalse(vm.askOpen)
        vm.submitQuestion(text: "Is this bleeding normal?", urgent: true)
        XCTAssertFalse(vm.askSubmitting)
        XCTAssertNil(vm.askError)
    }

    func testAnUnansweredQuestionSaysItDidNotArriveAndWhatToDoWithNoPhoneNumber() throws {
        XCTAssertTrue(try screenSource().contains { $0.contains("\"question_not_delivered\"") })
        let emergency = ["en": "emergency", "fr": "urgence", "es": "emergencia"]
        for (language, word) in emergency {
            // The app bundle, as StatusLabelLocalizationTests finds it.
            let path = try XCTUnwrap(
                [Bundle(for: LocalizationManager.self), Bundle.main]
                    .compactMap { $0.path(forResource: language, ofType: "lproj") }.first,
                language)
            let bundle = try XCTUnwrap(Bundle(path: path), language)
            let text = bundle.localizedString(forKey: "question_not_delivered", value: nil, table: nil)
            XCTAssertNotEqual(text, "question_not_delivered", "\(language): the key resolves")
            XCTAssertTrue(text.contains(word), "\(language) names emergency care")
            XCTAssertNil(text.rangeOfCharacter(from: .decimalDigits), "\(language) carries no country-specific number")
        }
    }
}
