import SwiftUI

struct AuthenticatorStatus: Decodable { let mfaEnabled: Bool }
struct AuthenticatorEnrollment: Decodable {
    let secret: String
    let backupCodes: [String]
}

struct AuthenticatorService {
    var client: APIClient = .shared

    func status() async throws -> Bool {
        let result: AuthenticatorStatus = try await client.request(.GET, path: "/auth/mfa/status")
        return result.mfaEnabled
    }

    func enroll(proof: String?) async throws -> AuthenticatorEnrollment {
        try await client.request(.POST, path: "/auth/mfa/enroll", mfaProof: proof)
    }

    func confirm(code: String) async throws {
        try await client.sendNoContent(.POST, path: "/auth/mfa/verify-enrollment", body: ["code": code])
    }

    func remove(proof: String) async throws {
        try await client.sendNoContent(.DELETE, path: "/auth/mfa", mfaProof: proof)
    }
}

extension AuthenticatorService {
    /// What a failed request shows. The server's own localised reason
    /// (`mfa.stepup.*`) when it sent one; otherwise the app's sentence,
    /// never "Server error (403)".
    static func failureText(_ error: Error) -> String {
        if case let APIError.httpError(_, message) = error {
            if let message, !message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return message
            }
            return "authenticator_failed".localized
        }
        return error.localizedDescription
    }
}

struct AuthenticatorView: View {
    private let service = AuthenticatorService()
    @State private var enabled: Bool?
    @State private var pending: AuthenticatorEnrollment?
    @State private var proof = ""
    @State private var code = ""
    @State private var busy = false
    @State private var error: String?
    @State private var confirmRemoval = false

    var body: some View {
        Form {
            if let enabled {
                Text((enabled ? "authenticator_enabled" : "authenticator_disabled").localized)
                if let pending {
                    Section("authenticator_setup".localized) {
                        Text(pending.secret).font(.body.monospaced()).privacySensitive()
                        Text("authenticator_backup".localized)
                        Text(pending.backupCodes.joined(separator: "  ")).font(.body.monospaced()).privacySensitive()
                        SecureField("authenticator_new_code".localized, text: $code).keyboardType(.numberPad)
                        Button("authenticator_confirm".localized) {
                            run {
                                try await service.confirm(code: code)
                                self.pending = nil
                                code = ""
                                self.enabled = true
                            }
                        }.disabled(code.count != 6)
                        Button("authenticator_cancel".localized) { self.pending = nil; code = ""; error = nil }
                    }
                } else {
                    if enabled {
                        SecureField("authenticator_proof".localized, text: $proof)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                    Button((enabled ? "authenticator_replace" : "authenticator_add").localized) {
                        run {
                            pending = try await service.enroll(proof: enabled ? proof : nil)
                            proof = ""
                        }
                    }.disabled(enabled && proof.isEmpty)
                    if enabled {
                        Button("authenticator_remove".localized, role: .destructive) { confirmRemoval = true }
                            .disabled(proof.isEmpty)
                    }
                }
            } else {
                Button("authenticator_reload".localized) { run { enabled = try await service.status() } }
            }
            if busy { ProgressView() }
            if let error { Text(error).foregroundStyle(.red) }
        }
        .disabled(busy)
        .navigationTitle("authenticator_title".localized)
        .task { if enabled == nil { run { enabled = try await service.status() } } }
        .confirmationDialog("authenticator_remove".localized, isPresented: $confirmRemoval) {
            Button("authenticator_remove".localized, role: .destructive) {
                run {
                    try await service.remove(proof: proof)
                    proof = ""
                    enabled = false
                }
            }
        }
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        error = nil
        Task { @MainActor in
            defer { busy = false }
            do { try await action() } catch { self.error = AuthenticatorService.failureText(error) }
        }
    }
}
