import SwiftUI

// MARK: - Family Access View (matches Angular my-family-access.ts)

struct FamilyAccessView: View {
    var embeddedInNav: Bool = true
    @StateObject private var vm = FamilyAccessViewModel()
    @State private var selectedTab = 0
    @State private var showGrantSheet = false

    var body: some View {
        if embeddedInNav {
            NavigationStack { content }
                .task { await vm.loadAll() }
        } else {
            content
                .task { await vm.loadAll() }
        }
    }

    private var content: some View {
        VStack(spacing: 0) {
            if let reason = vm.errorMessage { Text(reason).foregroundStyle(.red) }
            if !vm.isLoading, let notice = vm.notice { Text(notice.localized).padding(.horizontal) }
            Picker("", selection: $selectedTab) {
                Text("granted_by_me".localized).tag(0)
                Text("access_i_have".localized).tag(1)
            }
            .pickerStyle(.segmented)
            .padding()

            if vm.isLoading {
                ProgressView("loading".localized).padding()
            } else if selectedTab == 0 {
                grantedByMeTab
            } else {
                accessIHaveTab
            }
        }
        .navigationTitle("family_access".localized)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                if vm.rights?.grantFamilyAccess == true {
                    Button { showGrantSheet = true } label: { Image(systemName: "plus.circle.fill") }
                }
            }
        }
        .sheet(isPresented: $showGrantSheet) {
            GrantProxySheet(vm: vm, isPresented: $showGrantSheet)
        }
        .refreshable { await vm.loadAll() }
    }

    // MARK: Granted by Me

    private var grantedByMeTab: some View {
        Group {
            if vm.grantedByMe.isEmpty {
                ContentUnavailableView("screen_no_proxies_granted".localized, systemImage: "person.2.slash",
                                       description: Text("family_no_grants".localized))
            } else {
                List {
                    ForEach(vm.grantedByMe) { proxy in
                        NavigationLink(destination: ProxyDetailView(family: vm, id: proxy.id, isGrantor: true)) {
                            ProxyCard(proxy: proxy, showRevoke: proxy.revocableByMe == true) {
                                Task { await vm.revoke(proxyId: proxy.id ?? "") }
                            }
                        }
                    }
                }
                .listStyle(.insetGrouped)
            }
        }
    }

    // MARK: Access I Have

    private var accessIHaveTab: some View {
        Group {
            if vm.accessIHave.isEmpty {
                ContentUnavailableView("screen_no_access_granted_to_you".localized, systemImage: "person.crop.circle.badge.xmark",
                                       description: Text("family_no_received_access".localized))
            } else {
                List(vm.accessIHave) { proxy in
                    NavigationLink(destination: ProxyDetailView(family: vm, id: proxy.id, isGrantor: false)) {
                        ProxyCard(proxy: proxy, showRevoke: false, revokeAction: {})
                    }
                }
                .listStyle(.insetGrouped)
            }
        }
    }
}

// MARK: - Proxy Card

struct ProxyCard: View {
    let proxy: ProxyResponse
    let showRevoke: Bool
    let revokeAction: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(proxy.proxyDisplayName ?? proxy.proxyUsername ?? proxy.grantorName ?? "disclosures_role_user".localized)
                        .font(.headline)
                    if let relationship = proxy.relationship {
                        Text(EnumLabel.text(.relationship, relationship, rawFallback: true))
                            .font(.caption).foregroundColor(.secondary)
                    }
                }
                Spacer()
                StatusBadge(
                    text: EnumLabel.text(.proxyStatus, proxy.status ?? "ACTIVE"),
                    color: proxy.status?.uppercased() == "ACTIVE" ? "green" : "gray"
                )
            }

            // Permissions
            if !proxy.permissionsList.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(proxy.permissionsList, id: \.self) { perm in
                            Text(EnumLabel.text(.proxyPermission, perm))
                                .font(.caption2).bold()
                                .padding(.horizontal, 8).padding(.vertical, 4)
                                .background(Color("BrandPrimary").opacity(0.12))
                                .foregroundColor(Color("BrandPrimaryText"))
                                .cornerRadius(8)
                        }
                    }
                }
            }

            HStack {
                if let created = proxy.createdAt {
                    Text(String(format: "since_with_value".localized, ProxyCard.formatDate(created))).font(.caption2).foregroundColor(.secondary)
                }
                Spacer()
                if let expires = proxy.expiresAt {
                    Text(String(format: "family_expires_on".localized, ProxyCard.formatDate(expires))).font(.caption2).foregroundColor(.orange)
                }
            }
        }
        .padding(.vertical, 4)
        .swipeActions(edge: .trailing) {
            if showRevoke {
                Button(role: .destructive, action: revokeAction) {
                    Label("revoke".localized, systemImage: "xmark.circle")
                }
            }
        }
    }

    /// Format ISO timestamp to readable date like "Mar 26, 2026"
    static func formatDate(_ isoString: String) -> String {
        let prefix = String(isoString.prefix(10)) // "2026-03-26"
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM-dd"
        if let date = formatter.date(from: prefix) {
            formatter.locale = Locale(identifier: LocalizationManager.shared.currentLanguage)
            formatter.dateStyle = .medium
            formatter.timeStyle = .none
            return formatter.string(from: date)
        }
        return prefix
    }
}

// MARK: - Grant Proxy Sheet

struct GrantProxySheet: View {
    @ObservedObject var vm: FamilyAccessViewModel
    @Binding var isPresented: Bool

    @State private var username = ""
    @State private var relationship = ""
    @State private var notes = ""
    @State private var expiresAt = Date().addingTimeInterval(365 * 24 * 3600)
    @State private var hasExpiry = false

    // Permissions toggles
    @State private var viewRecords = true
    @State private var viewAppointments = true
    @State private var viewMedications = true
    @State private var viewLabResults = false
    @State private var viewBilling = false

    @State private var isSubmitting = false
    @State private var errorMsg: String?

    private let relationships = ["Spouse", "Parent", "Child", "Sibling", "Caregiver", "Other"]

    var body: some View {
        NavigationStack {
            Form {
                Section("screen_proxy_user".localized) {
                    TextField("username_label".localized, text: $username)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Picker("relationship".localized, selection: $relationship) {
                        Text("family_select_relationship".localized).tag("")
                        ForEach(relationships, id: \.self) { Text(EnumLabel.text(.relationship, $0)).tag($0) }
                    }
                }

                Section("permissions".localized) {
                    Toggle("screen_view_records".localized, isOn: $viewRecords)
                    Toggle("screen_view_appointments".localized, isOn: $viewAppointments)
                    Toggle("screen_view_medications".localized, isOn: $viewMedications)
                    Toggle("screen_view_lab_results".localized, isOn: $viewLabResults)
                    Toggle("screen_view_billing".localized, isOn: $viewBilling)
                }

                Section("screen_expiry".localized) {
                    Toggle("screen_set_expiry_date".localized, isOn: $hasExpiry)
                    if hasExpiry {
                        DatePicker("screen_expires_on".localized, selection: $expiresAt, displayedComponents: .date)
                    }
                }

                Section("notes".localized) {
                    TextField("screen_optional_notes".localized, text: $notes, axis: .vertical)
                        .lineLimit(3)
                }

                if let err = errorMsg {
                    Section {
                        Text(err).foregroundColor(.red).font(.caption)
                    }
                }
            }
            .navigationTitle("grant_access".localized)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("cancel".localized) { isPresented = false }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("family_grant".localized) {
                        Task { await grant() }
                    }
                    .disabled(username.isEmpty || relationship.isEmpty || isSubmitting)
                    .bold()
                }
            }
            .interactiveDismissDisabled(isSubmitting)
        }
    }

    private func grant() async {
        guard vm.rights?.grantFamilyAccess == true else { return }
        isSubmitting = true
        errorMsg = nil

        var perms: [String] = []
        if viewRecords { perms.append("VIEW_RECORDS") }
        if viewAppointments { perms.append("VIEW_APPOINTMENTS") }
        if viewMedications { perms.append("VIEW_MEDICATIONS") }
        if viewLabResults { perms.append("VIEW_LAB_RESULTS") }
        if viewBilling { perms.append("VIEW_BILLING") }

        let iso = ISO8601DateFormatter()
        let request = ProxyGrantRequest(
            proxyUsername: username,
            relationship: relationship.uppercased(),
            permissions: perms.joined(separator: ","),
            expiresAt: hasExpiry ? iso.string(from: expiresAt) : nil,
            notes: notes.isEmpty ? nil : notes
        )

        if let reason = await vm.grant(request) {
            errorMsg = reason
        } else {
            isPresented = false
        }
        isSubmitting = false
    }
}

// MARK: - View Model

@MainActor
final class FamilyAccessViewModel: ObservableObject, FamilyRecordHolder {
    private let client: APIClient
    private var cacheGeneration = UUID()
    private var latestLoad = UUID()
    @Published var errorMessage: String?
    init(client: APIClient = .shared) {
        self.client = client
        FamilyRecords.register(self)
    }

    func clearFamilyRecords(reason: String?) {
        cacheGeneration = UUID()
        latestLoad = UUID()
        rights = nil
        grantedByMe = []
        accessIHave = []
        errorMessage = reason
        isLoading = false
    }
    @Published var rights: FamilyAccessRights?
    var notice: String? {
        switch rights?.band {
        case "ADULT": return nil
        case "UNDER_13": return "family_under_13"
        case "AGE_13_14": return "family_13_14"
        case "AGE_15_17": return "family_15_17"
        default: return "family_rights_unknown"
        }
    }


    @Published var grantedByMe: [ProxyResponse] = []
    @Published var accessIHave: [ProxyResponse] = []
    @Published var isLoading = false

    func loadAll() async {
        let request = UUID()
        latestLoad = request
        isLoading = true
        errorMessage = nil
        rights = nil
        struct ProfileRights: Decodable { let portalRights: FamilyAccessRights? }
        do {
            let profile: ProfileRights = try await client.get(APIEndpoints.profile)
            let granted: [ProxyResponse] = try await client.get(APIEndpoints.proxies)
            let received: [ProxyResponse] = try await client.get(APIEndpoints.proxyAccess)
            guard latestLoad == request else { return }
            rights = profile.portalRights
            grantedByMe = granted
            accessIHave = received
        } catch {
            guard latestLoad == request else { return }
            errorMessage = FamilyRecords.failure(error)
        }
        isLoading = false
    }

    func grant(_ body: ProxyGrantRequest) async -> String? {
        guard rights?.grantFamilyAccess == true else { return "family_rights_unknown".localized }
        let request = cacheGeneration
        do {
            let _: ProxyResponse = try await client.post(APIEndpoints.proxies, body: body)
            guard cacheGeneration == request else { return nil }
            await loadAll()
            return nil
        } catch {
            guard cacheGeneration == request else { return nil }
            return FamilyRecords.failure(error)
        }
    }

    func revoke(proxyId: String) async {
        guard let row = grantedByMe.first(where: { $0.id == proxyId }), row.revocableByMe == true else { return }
        let request = cacheGeneration
        errorMessage = nil
        do {
            try await client.sendNoContent(.DELETE, path: APIEndpoints.revokeProxy(id: proxyId))
            guard cacheGeneration == request else { return }
            FamilyRecords.clear()
            await loadAll()
        } catch {
            guard cacheGeneration == request else { return }
            errorMessage = FamilyRecords.failure(error)
        }
    }
}
