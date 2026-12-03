import SwiftUI

struct AccountIdentity: Decodable {
    let id: String
    let username: String?
    let firstName: String?
    let lastName: String?
}

struct AccountNames: Encodable {
    let firstName: String?
    let lastName: String?
}

struct OwnAccountService {
    var client = APIClient.shared

    func read(id: String) async throws -> AccountIdentity {
        try await client.get("/users/\(id)")
    }

    func save(id: String, names: AccountNames) async throws -> AccountIdentity {
        try await client.put("/users/\(id)", body: names)
    }
}

struct AccountIdentityView: View {
    @State private var account: AccountIdentity?
    @State private var first = ""
    @State private var last = ""
    @State private var busy = false
    @State private var failure: String?
    private let service = OwnAccountService()

    private var names: AccountNames {
        let given = first.trimmingCharacters(in: .whitespacesAndNewlines)
        let family = last.trimmingCharacters(in: .whitespacesAndNewlines)
        return AccountNames(firstName: given == account?.firstName ? nil : given,
                            lastName: family == account?.lastName ? nil : family)
    }

    var body: some View {
        Form {
            if let account {
                if let username = account.username {
                    Text(String(format: "account_identity_username".localized, username))
                }
                TextField("account_given_name".localized, text: $first)
                TextField("account_family_name".localized, text: $last)
                Button("save".localized) { Task { await request(update: true) } }
                    .disabled((names.firstName == nil && names.lastName == nil)
                        || first.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        || last.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            if busy { ProgressView() }
            if let failure {
                Text(failure)
                if account == nil { Button("retry".localized) { Task { await request(update: false) } } }
            }
        }
        .disabled(busy)
        .navigationTitle("account_identity_title".localized)
        .task { await request(update: false) }
    }

    @MainActor private func request(update: Bool) async {
        guard !busy else { return }
        busy = true
        failure = nil
        defer { busy = false }
        do {
            guard let id = await AuthManager.shared.ensureUserId(),
                  !update || account?.id == id else { throw APIError.unauthorized }
            let result: AccountIdentity
            if update { result = try await service.save(id: id, names: names) }
            else { result = try await service.read(id: id) }
            guard id == AuthManager.shared.currentUserId, result.id == id else { throw APIError.unauthorized }
            account = result
            first = result.firstName ?? ""
            last = result.lastName ?? ""
        } catch {
            if let apiError = error as? APIError {
                switch apiError {
                case .unauthorized, .httpError(statusCode: 403, message: _), .httpError(statusCode: 404, message: _):
                    account = nil
                default: break
                }
            }
            if account?.id != AuthManager.shared.currentUserId { account = nil }
            failure = error.localizedDescription
        }
    }
}
