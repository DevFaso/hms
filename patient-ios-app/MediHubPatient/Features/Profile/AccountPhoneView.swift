import SwiftUI

struct AccountPhone: Codable {
    let phoneNumber: String?
    var challengeId: String? = nil
    var code: String? = nil
}

struct OwnAccountPhoneClient {
    var client = APIClient.shared
    private let path = "/me/patient/account-phone"

    func read() async throws -> AccountPhone { try await client.get(path) }
    func save(_ phone: String, challengeId: String? = nil, code: String? = nil) async throws -> AccountPhone {
        try await client.put(path, body: AccountPhone(phoneNumber: phone, challengeId: challengeId, code: code))
    }
}

struct AccountPhoneView: View {
    @State private var phone: AccountPhone?
    @State private var draft = ""
    @State private var pending: AccountPhone?
    @State private var code = ""
    @State private var owner: String?
    @State private var busy = false
    @State private var failure: String?
    private let service = OwnAccountPhoneClient()

    var body: some View {
        Form {
            if let phone {
                TextField("phone".localized, text: $draft).keyboardType(.phonePad)
                    .disabled(pending != nil)
                if pending != nil {
                    TextField("account_email_code".localized, text: $code)
                        .keyboardType(.numberPad).textContentType(.oneTimeCode)
                    Button("save".localized) { Task { await request(save: true) } }
                        .disabled(code.range(of: "^[0-9]{6}$", options: .regularExpression) == nil)
                    Button("account_email_restart".localized) { pending = nil; code = "" }
                } else {
                    Button("account_email_request".localized) { Task { await request(save: true) } }
                        .disabled(clean.isEmpty || clean == phone.phoneNumber)
                }
            }
            if busy { ProgressView() }
            if let failure {
                Text(failure)
                if phone == nil { Button("retry".localized) { Task { await request(save: false) } } }
            }
        }
        .disabled(busy)
        .navigationTitle("account_phone_title".localized)
        .task { await request(save: false) }
    }

    private var clean: String { draft.trimmingCharacters(in: .whitespacesAndNewlines) }

    @MainActor private func request(save: Bool) async {
        guard !busy else { return }
        busy = true
        failure = nil
        defer { busy = false }
        do {
            guard let id = await AuthManager.shared.ensureUserId(), !save || id == owner else {
                throw APIError.unauthorized
            }
            let result: AccountPhone
            if save { result = try await service.save(clean, challengeId: pending?.challengeId, code: pending == nil ? nil : code) } else { result = try await service.read() }
            guard AuthManager.shared.currentUserId == id else { throw APIError.unauthorized }
            owner = id
            phone = result
            if save && pending == nil {
                guard result.challengeId != nil else { throw URLError(.badServerResponse) }
                pending = result
            } else {
                pending = nil
                code = ""
                draft = result.phoneNumber ?? ""
            }
        } catch {
            if let apiError = error as? APIError {
                switch apiError {
                case .unauthorized, .httpError(statusCode: 403, message: _): phone = nil
                default: break
                }
            }
            if owner != AuthManager.shared.currentUserId || phone == nil { phone = nil; pending = nil; code = "" }
            failure = error.localizedDescription
        }
    }
}
