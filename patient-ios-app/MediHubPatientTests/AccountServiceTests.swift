import XCTest
@testable import MediHubPatient

/// Review round on the account flows: what happens to the Face ID password
/// after a password change or reset, and how an e-mail with `+` travels.
final class AccountServiceTests: XCTestCase {

    private var savedUsername: String?
    private var savedPassword: String?

    override func setUp() {
        super.setUp()
        StubURLProtocol.reset()
        savedUsername = KeychainHelper.shared.savedUsername
        savedPassword = KeychainHelper.shared.savedPassword
    }

    override func tearDown() {
        KeychainHelper.shared.savedUsername = savedUsername
        KeychainHelper.shared.savedPassword = savedPassword
        StubURLProtocol.reset()
        super.tearDown()
    }

    func testAccountEmailChangeRequestsDeliveryAndConfirmsTheCode() async throws {
        let service = AccountEmailService(client: StubURLProtocol.client())
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["delivery": [["outcome": "QUEUED"]]])) }
        let result = try await service.request(email: " camille@example.test ", password: "fixture")
        XCTAssertTrue(result.sent)
        let request = try XCTUnwrap(StubURLProtocol.sent.first)
        XCTAssertEqual(request.method, "POST")
        XCTAssertTrue(request.path.hasSuffix("/auth/me/change-email"))
        XCTAssertEqual(request.bodyJSON?["currentPassword"] as? String, "fixture")
        XCTAssertEqual(request.bodyJSON?["newEmail"] as? String, "camille@example.test")
        try await service.confirm(code: "012345")
        let confirm = try XCTUnwrap(StubURLProtocol.sent.last)
        XCTAssertTrue(confirm.path.hasSuffix("/auth/me/change-email/confirm"))
        XCTAssertEqual(confirm.bodyJSON?["code"] as? String, "012345")
    }

    func testRecoveryContactSendsOnlyTheConfirmedValueAndVerifiesWithServer() async throws {
        let service = RecoveryContactsService(client: StubURLProtocol.client())
        let row = PatientRecoveryContact(id: "fixture-id", contactValue: "camille@example.test",
                                         contactType: "EMAIL", verified: false, primaryContact: true, notes: nil)
        StubURLProtocol.responder = { _ in (200, Data()) }
        try await service.send(to: row)
        let send = try XCTUnwrap(StubURLProtocol.sent.first)
        XCTAssertTrue(send.path.hasSuffix("/auth/credentials/recovery/fixture-id/send-code"))
        XCTAssertEqual(send.method, "POST")
        XCTAssertEqual(send.bodyJSON?["confirmedContactValue"] as? String, row.contactValue)
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json([
            "id": row.id, "contactValue": row.contactValue, "contactType": "EMAIL",
            "verified": true, "primaryContact": true
        ])) }
        let verified = try await service.verify(row, code: "012345")
        XCTAssertTrue(verified.verified)
        let confirm = try XCTUnwrap(StubURLProtocol.sent.last)
        XCTAssertTrue(confirm.path.hasSuffix("/fixture-id/verify"))
        XCTAssertEqual(confirm.bodyJSON?["code"] as? String, "012345")
    }

    func testResetSendsPhoneAsAccountIdentifier() throws {
        let phone = "+22600001234"
        let body = try JSONEncoder().encode(PasswordResetRequest(identifier: phone))
        XCTAssertEqual(try JSONDecoder().decode([String: String].self, from: body), ["identifier": phone])
    }

    func testResendingAnActivationCodeUsesOnlyTheTrimmedPhoneNumber() async throws {
        try await AccountService.resendPhoneCode(phone: " +22600001234 ", client: StubURLProtocol.client())
        let request = try XCTUnwrap(StubURLProtocol.sent.first)
        XCTAssertTrue(request.path.hasSuffix("/auth/resend-verification"))
        XCTAssertEqual(request.method, "POST")
        XCTAssertEqual(request.bodyJSON as? [String: String], ["phone": "+22600001234"])
        XCTAssertNil(request.url.query)
    }

    func testPhoneActivationSubmitsCodeAsText() async throws {
        try await AccountService.activateByPhone(phone: "+22600001234", code: "012345", client: StubURLProtocol.client())
        let request = try XCTUnwrap(StubURLProtocol.sent.first)
        XCTAssertTrue(request.path.hasSuffix("/assignments/public/activate-by-phone"))
        XCTAssertEqual(request.method, "POST")
        XCTAssertNil(request.url.query)
        XCTAssertEqual(request.bodyJSON?["confirmationCode"] as? String, "012345")
        XCTAssertEqual(request.bodyJSON?["phone"] as? String, "+22600001234")
    }

    func testEmailActivationExchangesOnlyTheFragmentToken() async throws {
        StubURLProtocol.responder = { _ in (200, Data()) }
        try await AccountService.verifyEmail(link: "https://example.test/verify#token=fixture",
                                              client: StubURLProtocol.client())
        let request = try XCTUnwrap(StubURLProtocol.sent.first)
        XCTAssertTrue(request.path.hasSuffix("/auth/verify-email"))
        XCTAssertEqual(request.method, "POST")
        XCTAssertNil(request.url.query)
        XCTAssertEqual(request.bodyJSON?["token"] as? String, "fixture")
        XCTAssertNil(request.bodyJSON?["email"])
    }

    func testUsernameReminderSendsContactInBodyAndAcceptsNeutralResponse() async throws {
        StubURLProtocol.responder = { _ in (204, Data()) }
        for contact in ["patient@example.test", "+22600001234"] {
            try await AccountService.remindUsername(contact: " " + contact + " ", client: StubURLProtocol.client())
            let request = try XCTUnwrap(StubURLProtocol.sent.last)
            XCTAssertEqual(request.method, "POST")
            XCTAssertTrue(request.path.hasSuffix("/auth/username/reminder"))
            XCTAssertNil(request.url.query)
            XCTAssertEqual(request.bodyJSON?["identifier"] as? String, contact)
        }
    }

    func testAuthenticatorManagementUsesTheServerStatusAndRequiredProof() async throws {
        let service = AuthenticatorService(client: StubURLProtocol.client())
        StubURLProtocol.responder = { request in
            switch request.url?.lastPathComponent {
            case "status": return (200, StubURLProtocol.json(["mfaEnabled": true]))
            case "enroll": return (200, StubURLProtocol.json(["secret": "fixture", "backupCodes": ["backup-fixture"]]))
            default: return (200, Data())
            }
        }
        let enabled = try await service.status()
        XCTAssertTrue(enabled)
        let pending = try await service.enroll(proof: "backup-fixture")
        XCTAssertEqual(pending.backupCodes, ["backup-fixture"])
        try await service.confirm(code: "012345")
        try await service.remove(proof: "654321")
        let requests = StubURLProtocol.sent
        XCTAssertEqual(requests.map(\.method), ["GET", "POST", "POST", "DELETE"])
        XCTAssertEqual(requests.map { $0.url.lastPathComponent }, ["status", "enroll", "verify-enrollment", "mfa"])
        func proof(_ index: Int) -> String? {
            requests[index].headers.first { $0.key.lowercased() == "x-mfa-token" }?.value
        }
        XCTAssertEqual(proof(1), "backup-fixture")
        XCTAssertNil(proof(2))
        XCTAssertEqual(requests[2].bodyJSON?["code"] as? String, "012345")
        XCTAssertEqual(proof(3), "654321")
    }

    func testAuthenticatorRefusalShowsTheServersReasonNeverAStatusCode() async {
        let service = AuthenticatorService(client: StubURLProtocol.client())
        let refused = "Ce code n'a pas été accepté. Saisissez un code actuel de votre application."
        StubURLProtocol.responder = { _ in (403, StubURLProtocol.json(["error": "Forbidden", "message": refused])) }
        do {
            try await service.remove(proof: "000000")
            XCTFail("a 403 must throw")
        } catch {
            XCTAssertEqual(AuthenticatorService.failureText(error), refused)
        }

        // No sentence from the server: the app's own text, not "Server error (403)".
        let silent = APIError.httpError(statusCode: 403, message: nil)
        XCTAssertEqual(AuthenticatorService.failureText(silent), "authenticator_failed".localized)
        XCTAssertFalse(AuthenticatorService.failureText(silent).contains("403"))
        XCTAssertEqual(AuthenticatorService.failureText(APIError.httpError(statusCode: 400, message: "  ")),
                       "authenticator_failed".localized)
    }

    func testFirstLoginCanRequireOnlyAUsernameChange() async throws {
        let response = try JSONDecoder().decode(LoginResponse.self, from: StubURLProtocol.json([
            "forceUsernameChange": true, "forcePasswordChange": false
        ]))
        XCTAssertEqual(response.forceUsernameChange, true)
        XCTAssertEqual(response.forcePasswordChange, false)
        StubURLProtocol.responder = { _ in (200, Data()) }
        try await FirstLoginSetupView.complete(current: "fixture", username: " camille.test ", password: nil,
                                               client: StubURLProtocol.client())
        let request = try XCTUnwrap(StubURLProtocol.sent.first)
        XCTAssertTrue(request.path.hasSuffix("/auth/me/complete-setup"))
        XCTAssertEqual(request.method, "POST")
        XCTAssertEqual(request.bodyJSON?["newUsername"] as? String, "camille.test")
        XCTAssertEqual(request.bodyJSON?["currentPassword"] as? String, "fixture")
        XCTAssertNil(request.bodyJSON?["newPassword"])
    }

    // MARK: - Face ID credentials

    func testChangePasswordUpdatesTheFaceIdPassword() async throws {
        KeychainHelper.shared.savedUsername = "awa"
        KeychainHelper.shared.savedPassword = "old-password"
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["message": "ok"])) }

        try await AccountService.changePassword(current: "old-password", new: "new-password-1",
                                                bearer: "tok", client: StubURLProtocol.client())

        XCTAssertEqual(KeychainHelper.shared.savedPassword, "new-password-1")
        XCTAssertEqual(StubURLProtocol.sent.first?.headers["Authorization"], "Bearer tok")
    }

    func testARefusedChangeLeavesTheFaceIdPasswordAlone() async {
        KeychainHelper.shared.savedPassword = "old-password"
        StubURLProtocol.responder = { _ in (401, StubURLProtocol.json(["message": "Current password is incorrect."])) }

        do {
            try await AccountService.changePassword(current: "wrong", new: "new-password-1",
                                                    bearer: "tok", client: StubURLProtocol.client())
            XCTFail("a 401 must throw")
        } catch {}

        XCTAssertEqual(KeychainHelper.shared.savedPassword, "old-password")
        XCTAssertEqual(StubURLProtocol.sent.count, 1, "no refresh, no retry")
    }

    func testPasswordResetClearsTheFaceIdCredentials() async throws {
        KeychainHelper.shared.savedUsername = "awa"
        KeychainHelper.shared.savedPassword = "stale-password"
        StubURLProtocol.responder = { _ in (204, Data()) }

        try await AccountService.confirmPasswordReset(
            tokenText: "https://e-keneya.com/reset-password?token=abc123",
            newPassword: "brand-new-1", client: StubURLProtocol.client())

        XCTAssertNil(KeychainHelper.shared.savedPassword, "a stale password replayed by Face ID locks the account")
        XCTAssertNil(KeychainHelper.shared.savedUsername)
        XCTAssertEqual(StubURLProtocol.sent.first?.bodyJSON?["token"] as? String, "abc123")
    }

    func testATokenInTheLinkFragmentIsRead() {
        XCTAssertEqual(AccountLinkParser.token(from: "https://e-keneya.com/reset-password#token=abc-123_x"), "abc-123_x")
        XCTAssertEqual(AccountLinkParser.token(from: " https://dev.e-keneya.com/verify#token=tok "), "tok")
        XCTAssertEqual(AccountLinkParser.token(from: "https://e-keneya.com/reset-password?token=old"), "old")
        XCTAssertEqual(AccountLinkParser.token(from: "bare-code"), "bare-code")
        XCTAssertNil(AccountLinkParser.email(from: "https://dev.e-keneya.com/verify#token=tok"))
    }

    // MARK: - '+' in an e-mail address

    func testPlusInAQueryValueIsPercentEncoded() throws {
        let request = try StubURLProtocol.client().makeRequest(
            .POST, path: "/auth/resend-verification",
            queryItems: [URLQueryItem(name: "email", value: "a+b@example.test")], language: "en")
        let query = try XCTUnwrap(request.url?.query)

        XCTAssertTrue(query.contains("a%2Bb"), "sent as \(query)")
        XCTAssertFalse(query.contains("+"), "a raw + is read as a space by the server: \(query)")
    }

    func testPlusSurvivesToTheWire() async throws {
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["message": "sent"])) }
        try await StubURLProtocol.client().sendNoContent(
            .GET, path: "/auth/verify-email",
            queryItems: [URLQueryItem(name: "email", value: "a+b@example.test"),
                         URLQueryItem(name: "token", value: "t+1&x=2")],
            auth: .none)

        let components = try XCTUnwrap(URLComponents(url: XCTUnwrap(StubURLProtocol.sent.first?.url),
                                                     resolvingAgainstBaseURL: false))
        let items = try XCTUnwrap(components.percentEncodedQueryItems)
        XCTAssertEqual(items.first { $0.name == "email" }?.value?.removingPercentEncoding, "a+b@example.test")
        XCTAssertTrue(items.first { $0.name == "email" }?.value?.contains("%2B") == true)
        XCTAssertEqual(items.first { $0.name == "token" }?.value?.removingPercentEncoding, "t+1&x=2")
    }
}
