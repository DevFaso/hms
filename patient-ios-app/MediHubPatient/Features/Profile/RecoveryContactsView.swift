import SwiftUI

struct PatientCredentialHealth: Decodable {
    let email: String?
    let username: String?
    let phoneRecoveryAvailable: Bool
    let verifiedMfaCount: Int
    var recoveryContacts: [PatientRecoveryContact]
}

struct PatientRecoveryContact: Decodable, Identifiable, Equatable {
    let id: String
    let contactValue: String
    let contactType: String
    let verified: Bool
    let primaryContact: Bool
    let notes: String?

}


struct RecoveryContactsService {
    var client: APIClient = .shared
    func load() async throws -> PatientCredentialHealth {
        try await client.request(.GET, path: "/auth/credentials/me")
    }
    func send(to contact: PatientRecoveryContact) async throws {
        try await client.sendNoContent(.POST, path: "/auth/credentials/recovery/\(contact.id)/send-code",
            body: ["confirmedContactValue": contact.contactValue])
    }
    func verify(_ contact: PatientRecoveryContact, code: String) async throws -> PatientRecoveryContact {
        try await client.request(.POST, path: "/auth/credentials/recovery/\(contact.id)/verify",
            body: ["code": code.trimmingCharacters(in: .whitespacesAndNewlines)])
    }
}

struct RecoveryContactsView: View {
    private let service = RecoveryContactsService()
    @State private var health: PatientCredentialHealth?
    @State private var selected: PatientRecoveryContact?
    @State private var confirming = false
    @State private var verification: PatientRecoveryContact?
    @State private var code = ""
    @State private var busy = false
    @State private var failed = false

    var body: some View {
        Form {
            if let health {
                LabeledContent("recovery_mfa".localized, value: String(health.verifiedMfaCount))
                ForEach(health.recoveryContacts) { contact in
                    Section {
                        Text(contact.contactValue)
                        Text((contact.verified ? "recovery_verified" : "recovery_unverified").localized)
                        if contact.primaryContact { Text("recovery_primary".localized) }
                        if !contact.verified && (contact.contactType != "PHONE" || health.phoneRecoveryAvailable) {
                            Button("recovery_send".localized) { choose(contact) }
                        }
                        if verification?.id == contact.id {
                            SecureField("recovery_code".localized, text: $code).textContentType(.oneTimeCode)
                            Button("recovery_confirm".localized) { verify(contact) }.disabled(code.isEmpty)
                        }
                    }
                }
            }
            if busy { ProgressView() }
            if failed { Text("recovery_failed".localized).foregroundStyle(.red) }
            Button("retry".localized) { run { health = try await service.load() } }
        }
        .disabled(busy)
        .navigationTitle("recovery_contacts_title".localized)
        .task { if health == nil { run { health = try await service.load() } } }
        .confirmationDialog("recovery_send".localized, isPresented: $confirming,
                            titleVisibility: .visible, presenting: selected) { contact in
            Button("recovery_confirm".localized) { apply(contact) }
            Button("recovery_cancel".localized, role: .cancel) {}
        } message: { contact in Text(contact.contactValue) }
    }

    private func choose(_ contact: PatientRecoveryContact) {
        selected = contact
        confirming = true
    }

    private func apply(_ contact: PatientRecoveryContact) {
        run {
            let snapshot = try await service.load()
            health = snapshot
            guard snapshot.recoveryContacts.contains(contact) else { throw APIError.unknown }
            guard !contact.verified && (contact.contactType != "PHONE" || snapshot.phoneRecoveryAvailable) else {
                throw APIError.unknown
            }
            try await service.send(to: contact)
            verification = contact
            code = ""
        }
    }

    private func verify(_ contact: PatientRecoveryContact) {
        run {
            let row = try await service.verify(contact, code: code)
            guard row.id == contact.id, row.contactValue == contact.contactValue, row.verified else { throw APIError.unknown }
            if let index = health?.recoveryContacts.firstIndex(where: { $0.id == row.id }) {
                health?.recoveryContacts[index] = row
            }
            verification = nil
            code = ""
        }
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        failed = false
        busy = true
        Task { @MainActor in
            defer { busy = false }
            do { try await action() } catch { failed = true }
        }
    }
}
