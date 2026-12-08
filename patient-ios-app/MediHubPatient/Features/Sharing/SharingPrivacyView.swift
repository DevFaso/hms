import SwiftUI

// MARK: - Sharing & privacy (matches the web's my-sharing)

/// The one thing a patient controls and everything they can see. Their record
/// follows them on the treatment relationship, so there is nothing to grant:
/// the opt-out closes the door to other hospitals while their own hospital
/// keeps its access and an emergency access stays possible. Beneath it, the
/// accounting of disclosures, with emergency and external counts across the
/// whole history rather than the loaded page.
struct SharingPrivacyView: View {
    @StateObject private var vm = SharingPrivacyViewModel()

    var body: some View {
        List {
            optOutSection
            disclosuresSection
        }
        .listStyle(.insetGrouped)
        .navigationTitle("disclosures_page_title".localized)
        .task { await vm.loadAll() }
        .refreshable { await vm.loadAll() }
        // A swipe-down after a failed save must not leave the error under the card.
        .sheet(isPresented: $vm.showOptOutForm, onDismiss: { vm.optOutFormDismissed() }) {
            OptOutReasonSheet(vm: vm)
        }
        // One tap must not open the record to other hospitals again: the web asks first.
        .confirmationDialog("sharing_optout_revoke_confirm".localized,
                            isPresented: $vm.confirmingRevoke, titleVisibility: .visible) {
            Button("confirm".localized) { vm.revokeOptOut() }
            Button("cancel".localized, role: .cancel) {}
        }
    }

    // ── Opt-out ──────────────────────────────────────────────────────────────

    private var optOutSection: some View {
        Section {
            Text("sharing_optout_desc".localized)
                .font(.subheadline)
                .foregroundColor(.secondary)
            if vm.optOutLoading {
                HStack(spacing: 8) {
                    ProgressView()
                    Text("sharing_optout_loading".localized).foregroundColor(.secondary)
                }
            } else if vm.optOutFailed {
                // A load failure is shown as such, never as "sharing is on".
                VStack(alignment: .leading, spacing: 8) {
                    Label(vm.optOutError ?? "sharing_optout_load_failed".localized, systemImage: "exclamationmark.triangle")
                        .foregroundColor(.red)
                    Button("retry".localized) { Task { await vm.loadOptOut() } }
                }
            } else {
                HStack(spacing: 8) {
                    Image(systemName: vm.optedOut ? "lock.fill" : "lock.open")
                        .foregroundColor(vm.optedOut ? .orange : .green)
                    Text(vm.optOutStatusText)
                }
                if let notice = vm.optOutNotice {
                    Text(notice).font(.caption).foregroundColor(.green)
                }
                if let error = vm.optOutError, !vm.showOptOutForm {
                    Text(error).font(.caption).foregroundColor(.red)
                }
                // As on the web: the action is offered only when the account
                // may take it; a minor reads why it is not, and who does it.
                if vm.rights?.canChange(optedOut: vm.optedOut) == true {
                    Button {
                        if vm.optedOut { vm.confirmingRevoke = true } else { vm.openOptOutForm() }
                    } label: {
                        if vm.optOutSaving {
                            HStack(spacing: 8) {
                                ProgressView()
                                Text("sharing_optout_saving".localized)
                            }
                        } else {
                            Text(vm.optedOut ? "sharing_optout_disable".localized : "sharing_optout_enable".localized)
                        }
                    }
                    .disabled(vm.optOutSaving)
                }
                if let notice = vm.rightsNotice {
                    Label(notice.localized, systemImage: "info.circle")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                }
            }
        } header: {
            Text("sharing_optout_title".localized)
        } footer: {
            if !vm.optOutLoading, !vm.optOutFailed {
                Text("sharing_optout_own_hospital_note".localized)
            }
        }
    }

    // ── Accesses and disclosures ─────────────────────────────────────────────

    @ViewBuilder
    private var disclosuresSection: some View {
        Section {
            // Shown above every state, including the empty one: routine chart
            // reads emit no audit event, and the list must not read as "nobody looked".
            Label("disclosures_scope_note".localized, systemImage: "info.circle")
                .font(.footnote)
                .foregroundColor(.secondary)
            if vm.logLoading, vm.entries.isEmpty {
                HStack(spacing: 8) {
                    ProgressView()
                    Text("disclosures_loading".localized).foregroundColor(.secondary)
                }
            } else if vm.logFailed, vm.entries.isEmpty {
                // Kept apart from "no rows": an empty log tells a patient nobody
                // has looked, which is not a safe thing to say about a failed request.
                VStack(alignment: .leading, spacing: 8) {
                    Label(vm.logReason ?? "disclosures_failed_title".localized, systemImage: "exclamationmark.triangle")
                        .font(.headline)
                        .foregroundColor(.red)
                    Text("disclosures_failed_desc".localized)
                        .font(.subheadline)
                        .foregroundColor(.secondary)
                    Button("retry".localized) { Task { await vm.loadDisclosures() } }
                }
            } else if vm.entries.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    Label("disclosures_empty_title".localized, systemImage: "shield")
                        .font(.headline)
                    Text("disclosures_empty_desc".localized)
                        .font(.subheadline)
                        .foregroundColor(.secondary)
                }
            } else {
                if vm.emergencyCount > 0 {
                    summaryRow(String(format: "disclosures_summary_emergency".localized, vm.emergencyCount),
                               systemImage: "cross.case.fill", tint: .red)
                }
                if vm.externalCount > 0 {
                    summaryRow(String(format: "disclosures_summary_external".localized, vm.externalCount),
                               systemImage: "arrowshape.turn.up.right.fill", tint: .orange)
                }
                if vm.logFailed {
                    // A refresh that failed keeps the rows already shown and says so.
                    HStack(spacing: 8) {
                        Text(vm.logReason ?? "disclosures_failed_title".localized).font(.caption).foregroundColor(.red)
                        Spacer()
                        Button("retry".localized) { Task { await vm.loadDisclosures() } }
                            .font(.caption)
                    }
                }
            }
        } header: {
            Text("disclosures_title".localized)
        }

        if !vm.entries.isEmpty {
            Section {
                ForEach(vm.entries) { entry in
                    DisclosureRow(entry: entry)
                }
                if vm.hasMorePages {
                    Button {
                        Task { await vm.loadMore() }
                    } label: {
                        if vm.loadingMore {
                            HStack(spacing: 8) {
                                ProgressView()
                                Text("loading".localized)
                            }
                        } else {
                            Text("disclosures_load_more".localized)
                        }
                    }
                    .disabled(vm.loadingMore)
                    if vm.loadMoreFailed {
                        Text(vm.logReason ?? "disclosures_load_more_failed".localized).font(.caption).foregroundColor(.red)
                    }
                }
            }
        }
    }

    private func summaryRow(_ text: String, systemImage: String, tint: Color) -> some View {
        HStack(spacing: 12) {
            Image(systemName: systemImage).foregroundColor(tint).frame(width: 24)
            Text(text).font(.subheadline).bold()
        }
    }
}

// MARK: - One access or disclosure

private struct DisclosureRow: View {
    let entry: DisclosureEntryDTO

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: iconName)
                .foregroundColor(tint)
                .frame(width: 24)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(entry.actor ?? "—").font(.headline)
                ForEach(Array(DisclosureFormat.lines(entry).enumerated()), id: \.offset) { _, line in
                    Text(line).font(.subheadline).foregroundColor(.secondary)
                }
                if let when = entry.timestamp {
                    Text(DisclosureFormat.dateTime(when)).font(.caption).foregroundColor(.secondary)
                }
            }
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .combine)
    }

    private var iconName: String {
        switch entry.category ?? "" {
        case "EMERGENCY_ACCESS": "cross.case.fill"
        case "SHARED_WITH_PROVIDER": "arrowshape.turn.up.right"
        case "INSURANCE": "building.columns"
        case "COPY_RELEASED": "square.and.arrow.down"
        case "IDENTITY_CHANGE": "arrow.triangle.merge"
        case "RELEASED_TO_FAMILY", "FAMILY_ACCESS": "person.2.fill"
        default: "eye"
        }
    }

    private var tint: Color {
        if entry.category == "EMERGENCY_ACCESS" { return .red }
        if entry.externalDisclosure == true { return .orange }
        return .accentColor
    }
}

// MARK: - The reason sheet (the web's opt-out form)

/// Confirming the opt-out with an optional reason. The view model owns the
/// request, so closing the sheet cannot abandon a save the server may already
/// have applied; dismissal is refused while one is out.
private struct OptOutReasonSheet: View {
    @ObservedObject var vm: SharingPrivacyViewModel

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text("sharing_optout_desc".localized)
                        .font(.subheadline)
                        .foregroundColor(.secondary)
                    Text("sharing_optout_own_hospital_note".localized)
                        .font(.footnote)
                        .foregroundColor(.secondary)
                }
                Section {
                    TextField("sharing_optout_reason_placeholder".localized, text: $vm.optOutReason, axis: .vertical)
                        .lineLimit(3 ... 6)
                        .disabled(vm.optOutSaving)
                        .onChange(of: vm.optOutReason) { _, value in
                            // The server refuses more than 1000 UTF-16 units (@Size); stop at the same line.
                            let clipped = SharingPrivacyViewModel.clipReason(value)
                            if clipped != value { vm.optOutReason = clipped }
                        }
                } header: {
                    Text("sharing_optout_reason_label".localized)
                } footer: {
                    Text(String(format: "sharing_optout_reason_count".localized,
                                vm.optOutReason.utf16.count, SharingPrivacyViewModel.reasonMaxLength))
                }
                Section {
                    if let error = vm.optOutError {
                        Text(error).font(.caption).foregroundColor(.red)
                    }
                    Button {
                        vm.confirmOptOut()
                    } label: {
                        if vm.optOutSaving {
                            HStack(spacing: 8) {
                                ProgressView()
                                Text("sharing_optout_saving".localized)
                            }
                            .frame(maxWidth: .infinity)
                        } else {
                            Text("sharing_optout_confirm".localized).bold().frame(maxWidth: .infinity)
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(vm.optOutSaving)
                }
            }
            .sheetBar("sharing_optout_title".localized) {
                Button("cancel".localized) { vm.cancelOptOutForm() }
                    .disabled(vm.optOutSaving)
            }
            .interactiveDismissDisabled(vm.optOutSaving)
        }
    }
}

// MARK: - Labels and dates

enum DisclosureFormat {
    private static let knownCategories: Set<String> = [
        "EMERGENCY_ACCESS", "TREATMENT_ACCESS", "SHARED_WITH_PROVIDER",
        "INSURANCE", "COPY_RELEASED", "IDENTITY_CHANGE",
        "RELEASED_TO_FAMILY", "FAMILY_ACCESS",
    ]

    /// The parts of a record a family-access grant opens, as the server names them.
    private static let familySections: Set<String> = [
        "APPOINTMENTS", "MEDICATIONS", "LAB_RESULTS", "BILLING", "RECORDS",
    ]

    /// The state today of the grant a relative read under.
    private static let grantStates: Set<String> = ["ACTIVE", "REVOKED", "EXPIRED"]

    /// Everything the web prints under the actor's name, line by line, in its order:
    ///
    ///  1. the category, the role the access was made under (or that none was
    ///     recorded) and the hospital. A relative is named by their
    ///     relationship on the next line, not by an account role;
    ///  2. for a result released to the family, to whom it went and the
    ///     result's category, never its value;
    ///  3. for a family-access read, the relationship and the part opened;
    ///  4. and the grant the relative read under, even once withdrawn or ended.
    static func lines(_ entry: DisclosureEntryDTO) -> [String] {
        var first = [categoryLabel(entry.category)]
        if entry.category != "FAMILY_ACCESS" {
            first.append(roleLabel(entry.actorRole) ?? "disclosures_role_not_recorded".localized)
        }
        if let hospital = text(entry.hospitalName) { first.append(hospital) }
        var lines = [first.joined(separator: " · ")]

        if entry.category == "RELEASED_TO_FAMILY" {
            var parts: [String] = []
            if let recipient = text(entry.recipientName) {
                var released = String(format: "disclosures_released_to".localized, recipient)
                if let relationship = EnumLabel.label(.relationship, entry.recipientRelationship, rawFallback: true) {
                    released += " (" + relationship + ")"
                }
                parts.append(released)
            } else {
                parts.append("disclosures_released_to_unnamed".localized)
            }
            if let category = resultCategoryLabel(entry.resultCategory) {
                parts.append(String(format: "disclosures_result_category".localized, category))
            }
            lines.append(parts.joined(separator: " · "))
        }

        if entry.category == "FAMILY_ACCESS" {
            var parts: [String] = []
            if let relationship = EnumLabel.label(.relationship, entry.recipientRelationship, rawFallback: true) {
                parts.append(relationship)
            }
            if let section = familySectionLabel(entry.accessedSection) {
                parts.append(String(format: "disclosures_family_section_read".localized, section))
            }
            if !parts.isEmpty { lines.append(parts.joined(separator: " · ")) }
            if let grant = familyGrantLine(entry) { lines.append(grant) }
        }
        return lines
    }

    /// « VIH », from the same wording the clinician's screens use. A
    /// category this build has no word for is left out, never shown as a code.
    static func resultCategoryLabel(_ raw: String?) -> String? {
        guard let token = text(raw) else { return nil }
        let key = "sensitivity_category_" + token.lowercased()
        let translated = key.localized
        return translated == key ? nil : translated
    }

    /// The part of the record a relative opened, in words; an unknown part is not shown.
    static func familySectionLabel(_ raw: String?) -> String? {
        guard let token = text(raw), familySections.contains(token) else { return nil }
        return ("disclosures_family_section_" + token.lowercased()).localized
    }

    /// « Sous l’accès donné le 12/03/2026, retiré le 02/06/2026 · Donné à
    /// l’accueil », or nil when the server did not describe a grant.
    static func familyGrantLine(_ entry: DisclosureEntryDTO) -> String? {
        guard let status = text(entry.grantStatus), grantStates.contains(status),
              let given = text(entry.grantGivenAt) else { return nil }
        let ended = text(entry.grantEndedAt).map(PatientDate.day) ?? "—"
        var parts = [String(format: ("disclosures_family_grant_" + status.lowercased()).localized,
                            PatientDate.day(given), ended)]
        if entry.grantVerifiedParentOrGuardian == true {
            parts.append("disclosures_family_verified_parent".localized)
        }
        parts.append((entry.grantGivenAtDesk == true
            ? "disclosures_family_origin_desk" : "disclosures_family_origin_portal").localized)
        return parts.joined(separator: " · ")
    }

    private static func text(_ raw: String?) -> String? {
        guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        return value
    }

    /// The literal the audit service stamps when it cannot resolve a role; a sentence, not a token.
    private static let unknownRole = "Unknown Role"

    /// Patient-facing wording for a category; anything unknown or absent gets
    /// a neutral label rather than the raw enum name.
    static func categoryLabel(_ raw: String?) -> String {
        guard let raw, knownCategories.contains(raw) else {
            return "disclosures_category_unknown".localized
        }
        return ("disclosures_category_" + raw.lowercased()).localized
    }

    /// The web's `bareRole` + role enum label: strips `ROLE_`, hides the
    /// "Unknown Role" sentence, and falls back to a humanised token when no
    /// translation exists so a new role never renders as a key.
    static func roleLabel(_ raw: String?) -> String? {
        guard var token = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !token.isEmpty, token != unknownRole else { return nil }
        if token.hasPrefix("ROLE_") { token = String(token.dropFirst("ROLE_".count)) }
        let key = "disclosures_role_" + token.lowercased()
        let translated = key.localized
        if translated != key { return translated }
        // A role this build has no label for. Humanising the token gave
        // English ("Lab Technician") to a French or Spanish patient on the
        // screen that tells them who opened their record; a generic label
        // in their language says as much without leaking the raw code.
        return "disclosures_role_fallback".localized
    }

    /// « 21/09/2026 10:15 »; the raw text when it does not parse.
    static func dateTime(_ iso: String) -> String {
        PatientDate.dayTime(iso)
    }

    /// The date alone, for "off since …".
    static func date(_ iso: String) -> String {
        PatientDate.day(iso)
    }
}

// MARK: - View model

@MainActor
final class SharingPrivacyViewModel: ObservableObject {
    private let client: APIClient
    init(client: APIClient = .shared) { self.client = client }

    /// What the web asks for on its one page.
    static let pageSize = 50
    /// `OptOutRequestDTO.reason` is `@Size(max = 1000)`; Bean Validation counts
    /// `String.length()`, UTF-16 code units, not graphemes, so an emoji is two.
    static let reasonMaxLength = 1000

    /// The longest prefix that fits the server's limit, cut between graphemes
    /// so a surrogate pair or a composed character is never split.
    static func clipReason(_ text: String) -> String {
        guard text.utf16.count > reasonMaxLength else { return text }
        var units = 0
        var end = text.startIndex
        for index in text.indices {
            let next = units + text[index].utf16.count
            if next > reasonMaxLength { break }
            units = next
            end = text.index(after: index)
        }
        return String(text[..<end])
    }

    // ── Opt-out ──
    @Published var optOut: RecordSharingOptOutDTO?
    struct SharingRights: Decodable {
        /// UNDER_13, AGE_13_14, AGE_15_17 or ADULT, as the server decides it.
        let band: String?
        let closeSharing: Bool
        let reopenSharing: Bool
        func canChange(optedOut: Bool) -> Bool { optedOut ? reopenSharing : closeSharing }
    }
    struct SharingProfile: Decodable {
        let id: String?
        let patientId: String?
        let portalRights: SharingRights?
    }
    @Published var rights: SharingRights?
    /// The revoke asks first (the web's confirmation dialog).
    @Published var confirmingRevoke = false

    /// Why the action is not offered, as the web words it by age band; nil
    /// for an adult. With the rights unread nothing is offered, and the
    /// screen says they could not be read.
    var rightsNotice: String? {
        guard let rights else { return "sharing_rights_unknown" }
        switch rights.band {
        case "UNDER_13": return "sharing_minor_under_13"
        case "AGE_13_14": return "sharing_minor_13_14"
        case "AGE_15_17": return "sharing_minor_15_17"
        case "ADULT": return nil
        default: return rights.canChange(optedOut: optedOut) ? nil : "sharing_requires_guardian"
        }
    }
    @Published var optOutLoading = true
    /// A load failure is shown as such, never as "sharing is on".
    @Published var optOutFailed = false
    @Published var optOutSaving = false
    @Published var showOptOutForm = false
    @Published var optOutReason = ""
    @Published var optOutNotice: String?
    @Published var optOutError: String?
    /// The opt-out is patient-scoped on the API; resolved from the profile like the web does.
    private var patientId = ""

    // ── Accounting of disclosures ──
    @Published var entries: [DisclosureEntryDTO] = []
    @Published var accounting: DisclosureAccountingDTO?
    @Published var logLoading = true
    /// Distinguished from "no rows": a failed request must never read as "nobody looked".
    @Published var logReason: String?
    @Published var logFailed = false
    @Published var loadingMore = false
    @Published var loadMoreFailed = false

    /// Owned here, not by the sheet, so leaving the screen cannot abandon a save.
    private var saveTask: Task<Void, Never>?
    /// Bumped by every page-0 load; a page-0 or load-more answer from an older
    /// generation is dropped, so a refresh and a "Show more" cannot split the
    /// rows and the paging cursor between them.
    private var disclosuresGeneration = 0

    var optedOut: Bool { optOut?.inForce == true }

    var optOutStatusText: String {
        if optedOut {
            let since = optOut?.optedOutAt.map(DisclosureFormat.date) ?? "—"
            return String(format: "sharing_optout_status_on".localized, since)
        }
        return "sharing_optout_status_off".localized
    }

    /// Emergency overrides across the whole history, or 0 if unknown.
    var emergencyCount: Int { accounting?.countsByCategory?["EMERGENCY_ACCESS"] ?? 0 }

    /// Times the record went outside the treating team, across the whole history.
    var externalCount: Int { accounting?.externalDisclosures ?? 0 }

    var hasMorePages: Bool {
        guard let accounting else { return false }
        return (accounting.page ?? 0) + 1 < (accounting.totalPages ?? 0)
    }

    func loadAll() async {
        await withTaskGroup(of: Void.self) { group in
            group.addTask { @MainActor in await self.loadDisclosures() }
            group.addTask { @MainActor in await self.loadOptOut() }
        }
    }

    // ── Disclosures ──

    func loadDisclosures() async {
        disclosuresGeneration += 1
        let generation = disclosuresGeneration
        logLoading = true
        logFailed = false
        loadMoreFailed = false
        do {
            let first = try await fetchPage(0)
            guard generation == disclosuresGeneration else { return }
            accounting = first
            entries = first.entries ?? []
        } catch {
            guard generation == disclosuresGeneration else { return }
            logReason = FamilyRecords.failure(error)
            logFailed = true
        }
        logLoading = false
    }

    func loadMore() async {
        guard !loadingMore, !logLoading, hasMorePages, let current = accounting else { return }
        let generation = disclosuresGeneration
        loadingMore = true
        loadMoreFailed = false
        do {
            let next = try await fetchPage((current.page ?? 0) + 1)
            guard generation == disclosuresGeneration else { loadingMore = false; return }
            accounting = next
            let seen = Set(entries.map { $0.id })
            entries += (next.entries ?? []).filter { !seen.contains($0.id) }
        } catch {
            guard generation == disclosuresGeneration else { loadingMore = false; return }
            logReason = FamilyRecords.failure(error)
            loadMoreFailed = true
        }
        loadingMore = false
    }

    private func fetchPage(_ pageIndex: Int) async throws -> DisclosureAccountingDTO {
        try await client.get(
            APIEndpoints.disclosures,
            queryItems: [
                URLQueryItem(name: "page", value: String(pageIndex)),
                URLQueryItem(name: "size", value: String(Self.pageSize)),
            ]
        )
    }

    // ── Opt-out ──

    /// Skipped while a save is out: a refresh answered after the POST/DELETE
    /// would hand back the pre-save state and overwrite what the save returned.
    func loadOptOut() async {
        guard !optOutSaving else { return }
        optOutLoading = true
        rights = nil
        optOutFailed = false
        do {
            let profile: SharingProfile = try await client.get(APIEndpoints.profile)
            patientId = profile.id ?? profile.patientId ?? ""
            rights = profile.portalRights
            guard !patientId.isEmpty else {
                optOutFailed = true
                optOutLoading = false
                return
            }
            let state: RecordSharingOptOutDTO = try await client.get(
                APIEndpoints.recordSharingOptOut(patientId: patientId))
            optOut = state
        } catch {
            optOutError = FamilyRecords.failure(error)
            optOutFailed = true
        }
        optOutLoading = false
    }

    func openOptOutForm() {
        guard rights?.closeSharing == true else { return }
        optOutReason = ""
        optOutError = nil
        optOutNotice = nil
        showOptOutForm = true
    }

    func cancelOptOutForm() {
        guard !optOutSaving else { return }
        showOptOutForm = false
    }

    /// Runs on every dismissal (Cancel, swipe-down, a successful save): an
    /// error the patient walked away from is not shown under the card.
    func optOutFormDismissed() {
        optOutError = nil
    }

    /// `POST .../record-sharing/opt-out` with the trimmed reason, or none.
    func confirmOptOut() {
        guard rights?.closeSharing == true, !patientId.isEmpty, !optOutSaving else { return }
        let reason = optOutReason.trimmingCharacters(in: .whitespacesAndNewlines)
        guard reason.utf16.count <= Self.reasonMaxLength else {
            optOutError = String(format: "sharing_optout_reason_too_long".localized, Self.reasonMaxLength)
            return
        }
        optOutSaving = true
        optOutError = nil
        optOutNotice = nil
        saveTask = Task {
            do {
                let state: RecordSharingOptOutDTO = try await client.post(
                    APIEndpoints.recordSharingOptOut(patientId: patientId),
                    body: OptOutRequest(reason: reason.isEmpty ? nil : reason))
                optOut = state
                showOptOutForm = false
                optOutNotice = "sharing_optout_saved_on".localized
            } catch {
                if Self.isConflict(error) {
                    await settleConflict(noticeKey: "sharing_optout_already_off")
                } else {
                    optOutError = Self.failureText(error)
                }
            }
            optOutSaving = false
        }
    }

    /// `DELETE .../record-sharing/opt-out`; the row stays for the disclosure report.
    func revokeOptOut() {
        guard rights?.reopenSharing == true, !patientId.isEmpty, !optOutSaving else { return }
        optOutSaving = true
        optOutError = nil
        optOutNotice = nil
        saveTask = Task {
            do {
                let state: RecordSharingOptOutDTO = try await client.delete(
                    APIEndpoints.recordSharingOptOut(patientId: patientId))
                optOut = state
                optOutNotice = "sharing_optout_saved_off".localized
            } catch {
                if Self.isConflict(error) {
                    await settleConflict(noticeKey: "sharing_optout_already_on")
                } else {
                    optOutError = Self.failureText(error)
                }
            }
            optOutSaving = false
        }
    }

    /// A 409 means the setting already is what we asked for (a second opt-out,
    /// a revoke of nothing): the card we showed was stale, not the request wrong.
    private static func isConflict(_ error: Error) -> Bool {
        if case let APIError.httpError(code, _) = error { return code == 409 }
        return false
    }

    /// The server's state, not ours, is the truth then: close the form, say so
    /// in our own words, and reload. The save is over before the reload so the
    /// reload's "not while saving" guard does not swallow it.
    private func settleConflict(noticeKey: String) async {
        optOutSaving = false
        showOptOutForm = false
        optOutError = nil
        optOutNotice = nil
        await loadOptOut()
        if !optOutFailed && optedOut == (noticeKey == "sharing_optout_already_off") {
            optOutNotice = noticeKey.localized
        }
    }

    /// The web's generic wording, plus the server's own message when it sent one.
    private static func failureText(_ error: Error) -> String {
        FamilyRecords.failure(error)
    }
}
