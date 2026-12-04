import SwiftUI

struct SetupRequirements: Decodable {
    let forceUsernameChange: Bool
    let forcePasswordChange: Bool
}

struct FirstLoginSetupView: View {
    @EnvironmentObject var auth: AuthManager
    @State private var username = ""
    @State private var current = ""
    @State private var password = ""
    @State private var confirm = ""
    @State private var busy = false
    @State private var failed = false

    var body: some View {
        NavigationStack {
            Form {
                Text("first_setup_info".localized)
                if auth.needsUsernameChange {
                    TextField("first_setup_username".localized, text: $username)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                }
                SecureField("current_password".localized, text: $current)
                if auth.needsPasswordChange {
                    SecureField("new_password".localized, text: $password)
                    SecureField("confirm_password".localized, text: $confirm)
                }
                Button("first_setup_submit".localized) {
                    guard !busy else { return }
                    busy = true
                    failed = false
                    Task {
                        defer { busy = false }
                        do {
                            try await FirstLoginSetupView.complete(current: current,
                                username: auth.needsUsernameChange ? username : nil,
                                password: auth.needsPasswordChange ? password : nil)
                            KeychainHelper.shared.savedUsername = nil
                            KeychainHelper.shared.savedPassword = nil
                            auth.logout()
                        } catch { failed = true }
                    }
                }.disabled(!valid)
                if failed { Text("first_setup_failed".localized).foregroundStyle(.red) }
                Button("sign_out".localized) { auth.logout() }
            }.disabled(busy)
            .navigationTitle("first_setup_title".localized)
        }
    }

    private var valid: Bool {
        let trimmed = username.trimmingCharacters(in: .whitespacesAndNewlines)
        let validName = !auth.needsUsernameChange || trimmed.range(of: #"^[A-Za-z0-9._-]{3,50}$"#, options: .regularExpression) != nil
        let validPassword = !auth.needsPasswordChange || (password.count >= 8 && password == confirm && password != current)
        return !current.isEmpty && validName && validPassword
    }

    static func complete(current: String, username: String?, password: String?, client: APIClient = .shared) async throws {
        var fields = ["currentPassword": current]
        fields["newUsername"] = username?.trimmingCharacters(in: .whitespacesAndNewlines)
        fields["newPassword"] = password
        try await client.sendNoContent(.POST, path: "/auth/me/complete-setup", body: fields)
    }
}
