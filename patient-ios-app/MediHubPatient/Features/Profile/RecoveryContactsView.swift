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

    func input(primary: Bool? = nil) -> RecoveryContactInput {
        RecoveryContactInput(contactType: contactType, contactValue: contactValue,
                             primaryContact: primary ?? primaryContact, notes: notes)
    }
}

struct RecoveryContactInput: Encodable {
    let contactType: String
    let contactValue: String
    let primaryContact: Bool
    let notes: String?
}

struct RecoveryContactsService {
    var client: APIClient = .shared
    func load() async throws -> PatientCredentialHealth {
        try await client.request(.GET, path: "/auth/credentials/me")
    }
    func save(_ contacts: [RecoveryContactInput]) async throws -> [PatientRecoveryContact] {
        try await client.request(.PUT, path: "/auth/credentials/recovery", body: contacts)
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
    @State private var removing = false
    @State private var verification: PatientRecoveryContact?
    @State private var code = ""
    @State private var value = ""
    @State private var phone = false
    @State private var primary = false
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
                            Button("recovery_send".localized) { choose(contact, remove: false) }
                        }
                        Button("recovery_remove".localized, role: .destructive) { choose(contact, remove: true) }
                        if verification?.id == contact.id {
                            SecureField("recovery_code".localized, text: $code).textContentType(.oneTimeCode)
                            Button("recovery_confirm".localized) { verify(contact) }.disabled(code.isEmpty)
                        }
                    }
                }
                Section {
                    if health.phoneRecoveryAvailable { Toggle("recovery_phone".localized, isOn: $phone) }
                    TextField((phone && health.phoneRecoveryAvailable ? "recovery_phone" : "recovery_email").localized, text: $value)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    Toggle("recovery_primary".localized, isOn: $primary)
                    Button("recovery_add".localized) { add() }
                        .disabled(value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            if busy { ProgressView() }
            if failed { Text("recovery_failed".localized).foregroundStyle(.red) }
            Button("retry".localized) { run { health = try await service.load() } }
        }
        .disabled(busy)
        .navigationTitle("recovery_contacts_title".localized)
        .task { if health == nil { run { health = try await service.load() } } }
        .confirmationDialog((removing ? "recovery_remove" : "recovery_send").localized, isPresented: $confirming,
                            titleVisibility: .visible, presenting: selected) { contact in
            Button("recovery_confirm".localized, role: removing ? .destructive : nil) { apply(contact) }
            Button("recovery_cancel".localized, role: .cancel) {}
        } message: { contact in Text(contact.contactValue) }
    }

    private func choose(_ contact: PatientRecoveryContact, remove: Bool) {
        selected = contact
        removing = remove
        confirming = true
    }

    private func apply(_ contact: PatientRecoveryContact) {
        run {
            var snapshot = try await service.load()
            health = snapshot
            guard snapshot.recoveryContacts.contains(contact) else { throw APIError.unknown }
            if removing {
                let remaining = snapshot.recoveryContacts.filter { $0.id != contact.id }.map { $0.input() }
                snapshot.recoveryContacts = try await service.save(remaining)
                health = snapshot
                if verification?.id == contact.id { verification = nil; code = "" }
            } else {
                guard !contact.verified && (contact.contactType != "PHONE" || snapshot.phoneRecoveryAvailable) else {
                    throw APIError.unknown
                }
                try await service.send(to: contact)
                verification = contact
                code = ""
            }
        }
    }

    private func add() {
        run {
            var snapshot = try await service.load()
            health = snapshot
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            let type = phone ? "PHONE" : "EMAIL"
            guard !trimmed.isEmpty, !phone || snapshot.phoneRecoveryAvailable,
                  ![snapshot.email, snapshot.username].compactMap({ $0?.lowercased() }).contains(trimmed.lowercased()),
                  !snapshot.recoveryContacts.contains(where: { $0.contactType == type && $0.contactValue.lowercased() == trimmed.lowercased() })
            else { throw APIError.unknown }
            var inputs = snapshot.recoveryContacts.map { $0.input(primary: $0.primaryContact && !primary) }
            inputs.append(RecoveryContactInput(contactType: type, contactValue: trimmed, primaryContact: primary, notes: nil))
            snapshot.recoveryContacts = try await service.save(inputs)
            health = snapshot
            value = ""
            primary = false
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
