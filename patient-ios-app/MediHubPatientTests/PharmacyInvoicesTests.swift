import XCTest
@testable import MediHubPatient

final class PharmacyInvoicesTests: XCTestCase {
    func testPharmacySelfServiceEndpointsUsePatientScope() {
        XCTAssertEqual(APIEndpoints.pharmacyPayments, "/me/patient/pharmacy/payments")
        XCTAssertEqual(APIEndpoints.pharmacyClaims, "/me/patient/pharmacy/claims")
    }

    func testPharmacyDisplayHelpersFormatBackendEnums() {
        // Labels come from the bundle now (PORTAL.ENUM.* wording), so pin
        // the language the expected strings are written in.
        let restorer = LanguageRestorer()
        defer { restorer.restore() }
        LocalizationManager.shared.setLanguage("en")

        let payment = PharmacyPaymentDTO(
            id: "p1",
            dispenseId: nil,
            patientId: nil,
            hospitalId: nil,
            paymentMethod: "MOBILE_MONEY",
            amount: 1250,
            currency: nil,
            referenceNumber: nil,
            receivedBy: nil,
            notes: nil,
            createdAt: nil,
            updatedAt: nil
        )
        let claim = PharmacyClaimDTO(
            id: "c1",
            dispenseId: nil,
            patientId: nil,
            hospitalId: nil,
            coverageReference: nil,
            // A real PharmacyClaimStatus value; the old fixture's
            // SUBMITTED_FOR_REVIEW is not one, and only read well because
            // the helper humanised whatever token it was given.
            claimStatus: "SUBMITTED",
            amount: 1250,
            currency: nil,
            submittedAt: nil,
            submittedBy: nil,
            rejectionReason: nil,
            notes: nil,
            createdAt: nil,
            updatedAt: nil
        )

        XCTAssertEqual(payment.displayMethod, "Mobile Money")
        XCTAssertEqual(payment.displayCurrency, "XOF")
        XCTAssertEqual(claim.displayStatus, "Submitted")
        XCTAssertEqual(claim.displayCurrency, "XOF")

        LocalizationManager.shared.setLanguage("fr")
        XCTAssertEqual(claim.displayStatus, "Soumise")
        XCTAssertEqual(payment.displayMethod, "Mobile Money")
    }

    func testAnUnknownClaimStatusIsNotPrintedRaw() {
        let restorer = LanguageRestorer()
        defer { restorer.restore() }
        LocalizationManager.shared.setLanguage("en")
        let claim = PharmacyClaimDTO(id: "c2", dispenseId: nil, patientId: nil, hospitalId: nil,
                                     coverageReference: nil, claimStatus: "SUBMITTED_FOR_REVIEW",
                                     amount: nil, currency: nil, submittedAt: nil, submittedBy: nil,
                                     rejectionReason: nil, notes: nil, createdAt: nil, updatedAt: nil)
        XCTAssertEqual(claim.displayStatus, "Unknown")
    }

    /// QA D5041 (review of #1482): the patient sees what the payer still owes after their returns.
    func testAClaimShowsItsAmountAfterReturns() throws {
        let rows = try JSONDecoder().decode([PharmacyClaimDTO].self, from:
            Data(#"[{"amount":180,"netAmount":120,"currency":"XOF"},{"amount":90,"currency":"XOF"}]"#.utf8))
        XCTAssertEqual(rows.map(\.displayAmount), [120, 90])
    }

    func testPharmacyAmountsKeepTheirOwnCurrency() throws {
        let rows = try JSONDecoder().decode([PharmacyPaymentDTO].self, from:
            Data(#"[{"amount":1000,"currency":"XOF"},{"amount":5.50,"currency":"EUR"}]"#.utf8))
        XCTAssertEqual(rows.map(\.displayCurrency), ["XOF", "EUR"])
        XCTAssertEqual(rows.compactMap(\.amount), [1000, 5.50])
    }
}
