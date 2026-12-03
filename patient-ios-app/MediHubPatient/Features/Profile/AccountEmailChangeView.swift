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
    func confirm(code: String) async throws {
        try await client.sendNoContent(.POST, path: "/auth/me/change-email/confirm",
            body: ["code": code.trimmingCharacters(in: .whitespacesAndNewlines)])
    }
}

struct AccountEmailChangeView: View {
    private let service = AccountEmailService()
    @State private var email = ""
    @State private var password = ""
    @State private var code = ""
    @State private var pending = false
    @State private var done = false
    @State private var busy = false
    @State private var message: String?

    var body: some View {
        Form {
            if done { Text("account_email_done".localized) }
            else if pending {
                SecureField("account_email_code".localized, text: $code).textContentType(.oneTimeCode)
                Button("account_email_confirm".localized) { submit() }.disabled(code.isEmpty)
                Button("account_email_restart".localized) { pending = false; code = ""; message = nil }
            } else {
                TextField("account_email_new".localized, text: $email).keyboardType(.emailAddress)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                SecureField("current_password".localized, text: $password)
                Button("account_email_request".localized) { submit() }
                    .disabled(email.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || password.isEmpty)
            }
            if let message { Text(message.localized) }
        }.disabled(busy).navigationTitle("account_email_title".localized)
    }

    private func submit() {
        guard !busy else { return }
        busy = true
        message = nil
        Task {
            defer { busy = false }
            do {
                if pending {
                    try await service.confirm(code: code)
                    code = ""
                    done = true
                    pending = false
                } else {
                    let result = try await service.request(email: email, password: password)
                    password = ""
                    pending = true
                    message = result.sent ? "account_email_sent" : "account_email_undelivered"
                }
            } catch APIError.httpError(let status, _) where status == 410 {
                pending = false
                code = ""
                message = "account_email_expired"
            } catch { message = "account_email_failed" }
        }
    }
}
