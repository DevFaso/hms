import PhotosUI
import SwiftUI

struct ProfileView: View {
    @StateObject private var vm = ProfileViewModel()
    @EnvironmentObject var authManager: AuthManager
    @EnvironmentObject var localization: LocalizationManager
    @State private var showLogoutConfirm = false
    @State private var isEditing = false
    @State private var showPhotoPicker = false
    @State private var selectedPhoto: PhotosPickerItem?
    @State private var showError = false
    @State private var showLanguagePicker = false

    private var isPasswordSession: Bool {
        KeychainHelper.shared.oidcAccessToken == nil && KeychainHelper.shared.accessToken != nil
    }

    var body: some View {
        NavigationStack {
            Group {
                if vm.isLoading, vm.profile == nil {
                    VStack(spacing: 12) {
                        ProgressView().controlSize(.large)
                        Text("loading".localized)
                            .font(.subheadline).foregroundStyle(.secondary)
                    }
                } else if let profile = vm.profile {
                    List {
                        // Avatar + Name header
                        Section {
                            HStack(spacing: 16) {
                                ZStack(alignment: .bottomTrailing) {
                                    if let img = vm.profileImage {
                                        Image(uiImage: img)
                                            .resizable()
                                            .scaledToFill()
                                            .frame(width: 76, height: 76)
                                            .clipShape(Circle())
                                            .overlay(Circle().stroke(Color("BrandPrimary").opacity(0.2), lineWidth: 2))
                                    } else if let url = profile.profileImageUrl, !url.isEmpty {
                                        AsyncImage(url: URL(string: url.hasPrefix("http") ? url : AppEnvironment.assetOrigin + url)) { phase in
                                            if let img = phase.image {
                                                img.resizable().scaledToFill()
                                            } else {
                                                Image(systemName: "person.crop.circle.fill")
                                                    .font(.system(size: 64))
                                                    .foregroundStyle(Color("BrandPrimary").opacity(0.6))
                                            }
                                        }
                                        .frame(width: 76, height: 76)
                                        .clipShape(Circle())
                                        .overlay(Circle().stroke(Color("BrandPrimary").opacity(0.2), lineWidth: 2))
                                    } else {
                                        Image(systemName: "person.crop.circle.fill")
                                            .font(.system(size: 64))
                                            .foregroundStyle(Color("BrandPrimary").opacity(0.6))
                                    }

                                    Button { showPhotoPicker = true } label: {
                                        Image(systemName: "camera.fill")
                                            .font(.system(size: 10, weight: .semibold))
                                            .foregroundStyle(.white)
                                            .padding(7)
                                            .background(Color("BrandPrimary"))
                                            .clipShape(Circle())
                                            .shadow(color: .black.opacity(0.2), radius: 2, y: 1)
                                    }
                                    .disabled(vm.photoBusy)
                                    .offset(x: 4, y: 4)
                                }

                                VStack(alignment: .leading, spacing: 5) {
                                    Text(profile.fullName)
                                        .font(.title3.weight(.bold))
                                    if let email = profile.email {
                                        Text(email)
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                    if let phone = profile.displayPhone {
                                        Text(phone)
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                }
                            }
                            .padding(.vertical, 10)
                            if let url = profile.profileImageUrl, !url.isEmpty {
                                Button("avatar_remove".localized, role: .destructive) {
                                    Task { await vm.removePhoto() }
                                }.disabled(vm.photoBusy)
                            }
                        }

                        if isEditing {
                            editableContent
                        } else {
                            readOnlyContent(profile)
                        }

                        // Language
                        Section {
                            Button {
                                showLanguagePicker = true
                            } label: {
                                HStack {
                                    Label("language".localized, systemImage: "globe")
                                        .foregroundStyle(.primary)
                                    Spacer()
                                    Text(LocalizationManager.supportedLanguages.first { $0.code == localization.currentLanguage }?.name ?? localization.currentLanguage)
                                        .foregroundStyle(.secondary)
                                    Image(systemName: "chevron.right")
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundStyle(.tertiary)
                                }
                            }
                        }

                        // Actions
                        Section {
                            NavigationLink { RecordRightsView() } label: {
                                Label("rr_title".localized, systemImage: "doc.text")
                            }
                            NavigationLink { HealthRecordsView() } label: {
                                Label("health_records".localized, systemImage: "heart.text.square")
                            }
                            // My Medical History (#709) was built with no way
                            // to reach it: the only screen that shows the
                            // recorded medical, surgical, family and social
                            // history, and the device-only notes on each.
                            NavigationLink { MedicalHistoryView() } label: {
                                Label("history_title".localized, systemImage: "clock.arrow.circlepath")
                            }
                            NavigationLink { DocumentsView() } label: {
                                Label("documents".localized, systemImage: "doc.fill")
                            }
                            NavigationLink { ScreeningsView() } label: {
                                Label("screenings".localized, systemImage: "brain.head.profile")
                            }
                            NavigationLink { EducationView() } label: {
                                Label("education".localized, systemImage: "book")
                            }
                            NavigationLink { AccountPhoneView() } label: {
                                Label("account_phone_title".localized, systemImage: "phone")
                            }
                            NavigationLink { AccountActivityView() } label: {
                                Label("account_activity".localized, systemImage: "clock.arrow.circlepath")
                            }
                            PrivacyPolicyLink()
                            NavigationLink { AccountIdentityView() } label: {
                                Label("account_identity_title".localized, systemImage: "person.text.rectangle")
                            }
                            NavigationLink { SharingPrivacyView() } label: {
                                Label("sharing_privacy".localized, systemImage: "lock.shield")
                            }
                            NavigationLink { FamilyAccessView() } label: {
                                Label("family_access".localized, systemImage: "person.2.circle")
                            }
                        }

                        // Security — a password session only: an SSO
                        // patient's password is Keycloak's, not ours.
                        Section {
                            NavigationLink { RecoveryContactsView() } label: {
                                Label("recovery_contacts_title".localized, systemImage: "person.crop.circle.badge.checkmark")
                            }
                        }
                        if isPasswordSession {
                            Section("security".localized) {
                                NavigationLink { LoginPreferencesView() } label: {
                                    Label("login_choices_title".localized, systemImage: "person.badge.key")
                                }
                                NavigationLink { AccountEmailChangeView() } label: {
                                    Label("account_email_title".localized, systemImage: "envelope")
                                }
                                NavigationLink { AuthenticatorView() } label: {
                                    Label("authenticator_title".localized, systemImage: "lock.shield")
                                }
                                NavigationLink { ChangePasswordView() } label: {
                                    Label("change_password".localized, systemImage: "key")
                                }
                            }
                        }

                        // Logout
                        Section {
                            Button(role: .destructive) {
                                showLogoutConfirm = true
                            } label: {
                                Label("logout".localized, systemImage: "rectangle.portrait.and.arrow.right")
                            }
                        }
                    }
                    .listStyle(.insetGrouped)
                } else {
                    ContentUnavailableView("profile_unavailable".localized,
                                           systemImage: "person.crop.circle.badge.exclamationmark",
                                           description: Text("profile_load_error".localized))
                }
            }
            .navigationTitle("tab_profile".localized)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    if vm.profile != nil {
                        Button(isEditing ? "save".localized : "edit".localized) {
                            if isEditing {
                                Task { await vm.saveProfile(); isEditing = false }
                            } else {
                                vm.prepareEdit(); isEditing = true
                            }
                        }
                        .fontWeight(isEditing ? .bold : .regular)
                    }
                }
                if isEditing {
                    ToolbarItem(placement: .navigationBarLeading) {
                        Button("cancel".localized) { isEditing = false }
                    }
                }
            }
            .refreshable { await vm.load() }
            .confirmationDialog("logout".localized, isPresented: $showLogoutConfirm) {
                Button("logout".localized, role: .destructive) { authManager.logout() }
                Button("cancel".localized, role: .cancel) {}
            } message: { Text("logout_confirm".localized) }
            .photosPicker(isPresented: $showPhotoPicker, selection: $selectedPhoto, matching: .images)
            .onChange(of: selectedPhoto) { _, newItem in
                if let newItem {
                    Task {
                        if let data = try? await newItem.loadTransferable(type: Data.self) {
                            await vm.uploadPhoto(data: data)
                        }
                    }
                }
            }
            .onChange(of: vm.errorMessage) { _, newVal in showError = (newVal != nil) }
            .alert("error".localized, isPresented: $showError) {
                Button("ok".localized) { vm.errorMessage = nil }
            } message: {
                Text(vm.errorMessage ?? "")
            }
            .sheet(isPresented: $showLanguagePicker) {
                LanguagePickerSheet()
            }
        }
        .task { await vm.load() }
    }

    // MARK: - Read-only sections

    @ViewBuilder
    private func readOnlyContent(_ profile: PatientProfileDTO) -> some View {
        Section("personal_information".localized) {
            ProfileRow(label: "date_of_birth".localized, value: profile.dateOfBirth.map(PatientDate.calendarDay))
            ProfileRow(label: "patient_ethnicity".localized, value: profile.ethnicity)
            ProfileRow(label: "gender".localized, value: EnumLabel.label(.gender, profile.gender, rawFallback: true))
            RecordIdentity(profile: profile)
            ProfileRow(label: "language".localized, value: profile.preferredLanguage)
            ProfileRow(label: "username".localized, value: profile.username)
        }

        Section("address".localized) {
            if let addr = profile.displayAddress {
                Text(addr).font(.subheadline)
            } else {
                Text("no_address".localized).foregroundStyle(.secondary)
            }
        }

        Section("allergies".localized) {
            if profile.allergiesList.isEmpty {
                Text("no_allergies".localized).foregroundStyle(.secondary)
            } else {
                ForEach(profile.allergiesList, id: \.self) { allergy in
                    Label(allergy, systemImage: "exclamationmark.triangle.fill")
                        .foregroundStyle(.red)
                }
            }
        }

        Section("emergency_contact".localized) {
            ProfileRow(label: "name".localized, value: profile.emergencyContactName)
            ProfileRow(label: "phone".localized, value: profile.emergencyContactPhone)
            if let rel = profile.emergencyContactRelationship {
                ProfileRow(label: "relationship".localized,
                           value: EnumLabel.label(.relationship, rel, rawFallback: true))
            }
        }
    }

    // MARK: - Editable sections

    @ViewBuilder
    private var editableContent: some View {
        Section("contact_info".localized) {
            EditableRow(label: "phone".localized, text: $vm.editPhone)
            EditableRow(label: "patient_ethnicity".localized, text: $vm.editEthnicity)
            EditableRow(label: "secondary_phone".localized, text: $vm.editPhoneSecondary)
            EditableRow(label: "email".localized, text: $vm.editEmail)
        }

        Section("address".localized) {
            EditableRow(label: "address_line_1".localized, text: $vm.editAddress1)
            EditableRow(label: "address_line_2".localized, text: $vm.editAddress2)
            EditableRow(label: "city".localized, text: $vm.editCity)
            EditableRow(label: "state".localized, text: $vm.editState)
            EditableRow(label: "zip_code".localized, text: $vm.editZip)
            EditableRow(label: "country".localized, text: $vm.editCountry)
        }

        Section("emergency_contact".localized) {
            EditableRow(label: "name".localized, text: $vm.editEmergencyName)
            EditableRow(label: "phone".localized, text: $vm.editEmergencyPhone)
            EditableRow(label: "relationship".localized, text: $vm.editEmergencyRelationship)
        }

        Section("pharmacy".localized) {
            EditableRow(label: "preferred_pharmacy".localized, text: $vm.editPharmacy)
        }

        if vm.isSaving {
            Section {
                HStack {
                    Spacer()
                    ProgressView()
                    Text("saving".localized).font(.subheadline).foregroundStyle(.secondary)
                    Spacer()
                }
            }
        }
    }
}

// MARK: - Language Picker

struct LanguagePickerSheet: View {
    @EnvironmentObject var localization: LocalizationManager
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                ForEach(LocalizationManager.supportedLanguages, id: \.code) { lang in
                    Button {
                        localization.setLanguage(lang.code)
                        dismiss()
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(lang.name)
                                    .font(.body)
                                    .foregroundStyle(.primary)
                                Text(lang.code.uppercased())
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            if localization.currentLanguage == lang.code {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(Color("BrandPrimary"))
                                    .font(.title3)
                            }
                        }
                        .padding(.vertical, 4)
                    }
                }
            }
            .listStyle(.insetGrouped)
            .sheetBar("select_language".localized) {
                Button("done".localized) { dismiss() }
            }
        }
    }
}

struct EditableRow: View {
    let label: String
    @Binding var text: String
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.caption).foregroundColor(.secondary)
            TextField(label, text: $text)
        }
    }
}

struct ProfileRow: View {
    let label: String
    let value: String?
    var body: some View {
        if let v = value, !v.isEmpty {
            HStack {
                Text(label).foregroundColor(.secondary)
                Spacer()
                Text(v).multilineTextAlignment(.trailing)
            }
        }
    }
}

@MainActor
final class ProfileViewModel: ObservableObject {
    @Published var profile: PatientProfileDTO?
    @Published var profileImage: UIImage?
    @Published var isLoading = false
    @Published var isSaving = false
    @Published var errorMessage: String?

    @Published private(set) var photoBusy = false
    private var photoRevision = 0
    private let client: APIClient

    init(client: APIClient = .shared) { self.client = client }

    // Edit fields
    @Published var editPhone = ""
    @Published var editEthnicity = ""
    @Published var editPhoneSecondary = ""
    @Published var editEmail = ""
    @Published var editAddress1 = ""
    @Published var editAddress2 = ""
    @Published var editCity = ""
    @Published var editState = ""
    @Published var editZip = ""
    @Published var editCountry = ""
    @Published var editEmergencyName = ""
    @Published var editEmergencyPhone = ""
    @Published var editEmergencyRelationship = ""
    @Published var editPharmacy = ""

    func load() async {
        isLoading = true
        let revision = photoRevision
        var loaded: PatientProfileDTO? = try? await client.get(APIEndpoints.profile)
        if revision != photoRevision { loaded?.profileImageUrl = profile?.profileImageUrl }
        profile = loaded
        ProfileImageManager.shared.update(url: profile?.profileImageUrl)
        isLoading = false
    }

    func prepareEdit() {
        guard let p = profile else { return }
        editPhone = p.displayPhone ?? ""
        editEthnicity = p.ethnicity ?? ""
        editPhoneSecondary = p.phoneNumberSecondary ?? ""
        editEmail = p.email ?? ""
        editAddress1 = p.addressLine1 ?? ""
        editAddress2 = p.addressLine2 ?? ""
        editCity = p.city ?? ""
        editState = p.state ?? ""
        editZip = p.zipCode ?? ""
        editCountry = p.country ?? ""
        editEmergencyName = p.emergencyContactName ?? ""
        editEmergencyPhone = p.emergencyContactPhone ?? ""
        editEmergencyRelationship = p.emergencyContactRelationship ?? ""
        editPharmacy = p.preferredPharmacy ?? ""
    }

    func saveProfile() async {
        isSaving = true
        let dto = PatientProfileUpdateDTO(
            phoneNumberPrimary: editPhone == (profile?.displayPhone ?? "") ? nil : editPhone,
            phoneNumberSecondary: editPhoneSecondary == (profile?.phoneNumberSecondary ?? "") ? nil : editPhoneSecondary,
            email: editEmail == (profile?.email ?? "") ? nil : editEmail,
            addressLine1: editAddress1 == (profile?.addressLine1 ?? "") ? nil : editAddress1,
            addressLine2: editAddress2 == (profile?.addressLine2 ?? "") ? nil : editAddress2,
            city: editCity == (profile?.city ?? "") ? nil : editCity,
            state: editState == (profile?.state ?? "") ? nil : editState,
            zipCode: editZip == (profile?.zipCode ?? "") ? nil : editZip,
            country: editCountry == (profile?.country ?? "") ? nil : editCountry,
            emergencyContactName: editEmergencyName == (profile?.emergencyContactName ?? "") ? nil : editEmergencyName,
            emergencyContactPhone: editEmergencyPhone == (profile?.emergencyContactPhone ?? "") ? nil : editEmergencyPhone,
            emergencyContactRelationship: editEmergencyRelationship == (profile?.emergencyContactRelationship ?? "") ? nil : editEmergencyRelationship,
            ethnicity: editEthnicity == (profile?.ethnicity ?? "") ? nil : editEthnicity,
            preferredPharmacy: editPharmacy == (profile?.preferredPharmacy ?? "") ? nil : editPharmacy
        )
        do {
            let updated: PatientProfileDTO = try await APIClient.shared.put(APIEndpoints.updateProfile, body: dto)
            profile = updated
        } catch {
            errorMessage = error.localizedDescription
        }
        isSaving = false
    }

    func removePhoto() async {
        guard !photoBusy, let url = profile?.profileImageUrl, !url.isEmpty else { return }
        photoBusy = true
        errorMessage = nil
        defer { photoBusy = false }
        do {
            let _: ProfileImageResponse = try await client.delete(APIEndpoints.uploadProfileImage)
            photoRevision += 1
            profileImage = nil
            profile?.profileImageUrl = nil
            ProfileImageManager.shared.update(url: nil)
        } catch { errorMessage = error.localizedDescription }
    }

    func uploadPhoto(data: Data) async {
        guard !photoBusy else { return }
        photoBusy = true
        defer { photoBusy = false }
        // Convert to JPEG
        guard let image = UIImage(data: data),
              let jpegData = image.jpegData(compressionQuality: 0.8)
        else {
            errorMessage = "photo_process_failed".localized
            return
        }
        do {
            let response: ProfileImageResponse = try await APIClient.shared.uploadMultipart(
                APIEndpoints.uploadProfileImage,
                fileData: jpegData,
                fileName: "profile.jpg",
                mimeType: "image/jpeg"
            )
            photoRevision += 1
            profileImage = image
            if let url = response.imageUrl { profile?.profileImageUrl = url } else { await load() }
            ProfileImageManager.shared.update(url: profile?.profileImageUrl)
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
