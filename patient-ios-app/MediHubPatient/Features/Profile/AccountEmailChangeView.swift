import SwiftUI

struct AccountEmailDispatch: Decodable {
    struct Delivery: Decodable { let outcome: String? }
    let delivery: [Delivery]?
    var sent: Bool { delivery?.contains { ["QUEUED", "SENT"].contains($0.outcome ?? "") } == true }
}

struct AccountEmailService {
    var client: APIClient = .shared
    func request(email: String, password: String) async throws -> AccountEmailDispatch {
        try await client.request(.POST, path: "/auth/me/change-email",
            body: ["newEmail": email.trimmingCharacters(in: .whitespacesAndNewlines), "currentPassword": password])
    }
    func verifyCurrent(password: String) async throws -> AccountEmailDispatch {
        try await client.request(.POST, path: "/auth/me/change-email/verify-current", body: ["currentPassword": password])
    }
    func confirm(code: String, verifyCurrent: Bool = false) async throws {
        try await client.sendNoContent(.POST, path: verifyCurrent ? "/auth/me/change-email/verify-current/confirm" : "/auth/me/change-email/confirm",
            body: ["code": code.trimmingCharacters(in: .whitespacesAndNewlines)])
    }
}

struct AccountEmailChangeView: View {
    var verifyCurrent = false
    private let service = AccountEmailService()
    @State private var email = ""
    @State private var password = ""
    @State private var code = ""
    @State private var pending = false
    @State private var done = false
    @State private var busy = false
    @State private var message: String?
    @State private var owner: String?

    var body: some View {
        Form {
            if done { Text((verifyCurrent ? "login_choices_verified" : "account_email_done").localized) }
            else if pending {
                SecureField("account_email_code".localized, text: $code).textContentType(.oneTimeCode)
                Button("account_email_confirm".localized) { submit() }.disabled(code.isEmpty)
                Button("account_email_restart".localized) { pending = false; code = ""; message = nil }
            } else {
                if !verifyCurrent {
                    TextField("account_email_new".localized, text: $email).keyboardType(.emailAddress)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                }
                SecureField("current_password".localized, text: $password)
                Button("account_email_request".localized) { submit() }
                    .disabled((!verifyCurrent && email.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) || password.isEmpty)
            }
            if let message { Text(message.localized) }
        }.disabled(busy).navigationTitle((verifyCurrent ? "login_choices_verify_email" : "account_email_title").localized)
    }

    private func submit() {
        guard !busy else { return }
        busy = true
        message = nil
        Task {
            defer { busy = false }
            do {
                guard let id = await AuthManager.shared.ensureUserId(), !pending || id == owner else {
                    throw APIError.unauthorized
                }
                if pending {
                    try await service.confirm(code: code, verifyCurrent: verifyCurrent)
                    code = ""
                    done = true
                    pending = false
                } else {
                    let result = try await (verifyCurrent ? service.verifyCurrent(password: password) : service.request(email: email, password: password))
                    password = ""
                    guard id == AuthManager.shared.currentUserId else { throw APIError.unauthorized }
                    owner = id
                    pending = true
                    message = result.sent ? "account_email_sent" : "account_email_undelivered"
                }
            } catch APIError.httpError(let status, _) where status == 410 {
                pending = false
                code = ""
                message = "account_email_expired"
            } catch {
                if owner != AuthManager.shared.currentUserId { pending = false; code = ""; done = false }
                message = "account_email_failed"
            }
        }
    }
}
