import SwiftUI

struct LoginPreferences: Codable {
    let loginByEmail: Bool
    let loginByPhone: Bool
    let emailUnavailableReason: String?
    let phoneUnavailableReason: String?
}

struct LoginChoicesUpdate: Encodable {
    let loginByEmail: Bool
    let loginByPhone: Bool
}

struct LoginPreferencesView: View {
    @State private var state: LoginPreferences?
    @State private var busy = false
    @State private var failure: String?
    @State private var owner: String?
    @State private var phoneChallenge: String?
    @State private var phoneCode = ""
    private let path = "/auth/me/login-preferences"

    var body: some View {
        Form {
            Text("login_choices_help".localized)
            if let state {
                Toggle("login_choices_email".localized, isOn: Binding(get: { state.loginByEmail }, set: {
                    request(LoginChoicesUpdate(loginByEmail: $0, loginByPhone: state.loginByPhone))
                })).disabled(busy || state.emailUnavailableReason == "STAFF" || (!state.loginByEmail && state.emailUnavailableReason != nil))
                reason(state.emailUnavailableReason)
                Toggle("login_choices_phone".localized, isOn: Binding(get: { state.loginByPhone }, set: {
                    request(LoginChoicesUpdate(loginByEmail: state.loginByEmail, loginByPhone: $0))
                })).disabled(busy || state.phoneUnavailableReason == "STAFF" || (!state.loginByPhone && state.phoneUnavailableReason != nil))
                reason(state.phoneUnavailableReason)
                if state.emailUnavailableReason == "UNVERIFIED" {
                    NavigationLink { AccountEmailChangeView(verifyCurrent: true) } label: {
                        Text("login_choices_verify_email".localized)
                    }
                }
                if state.phoneUnavailableReason == "UNVERIFIED" {
                    if phoneChallenge != nil {
                        TextField("login_choices_code".localized, text: $phoneCode)
                            .keyboardType(.numberPad).textContentType(.oneTimeCode)
                        Button("save".localized) { verifyPhone() }.disabled(busy || phoneCode.count != 6)
                        Button("cancel".localized) { phoneChallenge = nil; phoneCode = "" }.disabled(busy)
                    } else {
                        Button("login_choices_verify_phone".localized) { verifyPhone() }.disabled(busy)
                    }
                }
            }
            if busy { ProgressView() }
            if let failure { Text(failure) }
            Button("retry".localized) { request() }.disabled(busy)
        }
        .navigationTitle("login_choices_title".localized)
        .onAppear { request() }
    }

    @ViewBuilder private func reason(_ code: String?) -> some View {
        if let code { Text(("login_choices_" + code.lowercased()).localized).font(.footnote) }
    }

    private struct PhoneChallenge: Decodable { let challengeId: String }
    private struct PhoneConfirmation: Encodable { let challengeId: String; let code: String }

    private func verifyPhone() {
        guard !busy else { return }
        busy = true; failure = nil
        Task { @MainActor in
            defer { busy = false }
            do {
                guard let id = await AuthManager.shared.ensureUserId(), id == owner else { throw APIError.unauthorized }
                if let challenge = phoneChallenge {
                    try await APIClient.shared.sendNoContent(.POST, path: path + "/verify-phone/confirm",
                        body: PhoneConfirmation(challengeId: challenge, code: phoneCode))
                    phoneChallenge = nil; phoneCode = ""
                    let result: LoginPreferences = try await APIClient.shared.get(path)
                    guard id == AuthManager.shared.currentUserId else { throw APIError.unauthorized }
                    state = result
                } else {
                    let result: PhoneChallenge = try await APIClient.shared.request(.POST, path: path + "/verify-phone", body: [String: String]())
                    guard id == AuthManager.shared.currentUserId else { throw APIError.unauthorized }
                    phoneChallenge = result.challengeId
                }
            } catch {
                if owner != AuthManager.shared.currentUserId { state = nil; phoneChallenge = nil; phoneCode = "" }
                failure = error.localizedDescription
            }
        }
    }

    private func request(_ update: LoginChoicesUpdate? = nil) {
        guard !busy else { return }
        busy = true; failure = nil
        Task { @MainActor in
            defer { busy = false }
            do {
                guard let id = await AuthManager.shared.ensureUserId(), update == nil || owner == id else {
                    throw APIError.unauthorized
                }
                let result: LoginPreferences
                if let update { result = try await APIClient.shared.put(path, body: update) }
                else { result = try await APIClient.shared.get(path) }
                guard id == AuthManager.shared.currentUserId else { throw APIError.unauthorized }
                state = result; owner = id
            } catch {
                if owner != AuthManager.shared.currentUserId { state = nil }
                failure = error.localizedDescription
            }
        }
    }
}
