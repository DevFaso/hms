import SwiftUI

struct NotificationsView: View {
    var embeddedInNav: Bool = true
    var onOpen: (String?) -> Void = { _ in }
    @StateObject private var vm = NotificationsViewModel()

    var body: some View {
        if embeddedInNav {
            NavigationStack { content }
                .task { await vm.load() }
        } else {
            content
                .task { await vm.load() }
        }
    }

    private var content: some View {
        Group {
            if vm.isLoading, vm.notifications.isEmpty { ProgressView("loading".localized) }
            else if let error = vm.errorMessage, vm.notifications.isEmpty {
                ContentUnavailableView {
                    Label("notifications_load_failed".localized, systemImage: "wifi.exclamationmark")
                } description: {
                    Text(error)
                } actions: {
                    Button("retry".localized) { Task { await vm.load() } }
                }
            } else if vm.notifications.isEmpty {
                ContentUnavailableView("no_notifications".localized, systemImage: "bell.slash.fill",
                                       description: Text("no_notifications_desc".localized))
            } else {
                List(vm.notifications) { notif in
                    Button {
                        Task { await vm.markRead(notif) }
                        onOpen(notif.type)
                    } label: {
                        NotificationRow(notification: notif)
                    }
                    .buttonStyle(.plain)
                }
                .listStyle(.insetGrouped)
            }
        }
        .safeAreaInset(edge: .top) {
            Toggle("notifications_unread_only".localized, isOn: $vm.unreadOnly)
                .padding(.horizontal)
                .background(.background)
        }
        .onChange(of: vm.unreadOnly) { _, _ in Task { await vm.load() } }
        .navigationTitle("notifications".localized)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button("mark_all_read".localized) { Task { await vm.markAllRead() } }
                    .disabled(vm.unreadCount == 0)
            }
        }
        .refreshable { await vm.load() }
        .alert("notification_action_failed".localized, isPresented: Binding(
            get: { vm.actionError != nil },
            set: { if !$0 { vm.actionError = nil } }
        )) {
            Button("ok".localized, role: .cancel) {}
        } message: {
            Text(vm.actionError ?? "")
        }
    }
}

struct NotificationRow: View {
    let notification: NotificationDTO
    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Circle()
                .fill(notification.isRead ? Color.clear : Color.accentColor)
                .frame(width: 8, height: 8)
                .padding(.top, 6)
            VStack(alignment: .leading, spacing: 4) {
                Text(notification.typeLabel)
                    .font(.subheadline).bold()
                    .foregroundColor(notification.isRead ? .secondary : .primary)
                // The whole message: a reminder cut at two lines loses its
                // date or its place.
                Text(notification.message ?? "")
                    .font(.caption).foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Text(notification.createdAt.map(PatientDate.dayTime) ?? "").font(.caption2).foregroundColor(.secondary)
            }
        }
        .padding(.vertical, 4)
    }
}

@MainActor
final class NotificationsViewModel: ObservableObject {
    private let client: APIClient

    init(client: APIClient = .shared) {
        self.client = client
    }

    @Published var notifications: [NotificationDTO] = []
    @Published var isLoading = false
    @Published var errorMessage: String?
    /// A failed mark-read is a one-shot alert; `errorMessage` is the list's own state.
    @Published var actionError: String?

    @Published private(set) var unreadCount: Int?

    @Published var unreadOnly = false
    private var latestLoad = UUID()

    func load() async {
        let request = UUID()
        latestLoad = request
        isLoading = true
        errorMessage = nil
        let filter = unreadOnly
        do {
            var rows: [NotificationDTO] = []
            var index = 0
            while true {
                var query = [URLQueryItem(name: "page", value: String(index)),
                             URLQueryItem(name: "size", value: "50")]
                if filter { query.append(URLQueryItem(name: "read", value: "false")) }
                let page: PageDTO<NotificationDTO> = try await client.get(
                    APIEndpoints.notifications, queryItems: query
                )
                guard request == latestLoad else { return }
                rows.append(contentsOf: page.content)
                index += 1
                let hasMore = page.totalPages.map { index < $0 } ?? (page.last == false)
                if !hasMore { break }
            }
            let counts: [String: Int]? = try? await client.get(APIEndpoints.notificationUnreadCount)
            guard request == latestLoad else { return }
            unreadCount = counts?["unreadCount"]
            notifications = rows
        } catch {
            guard request == latestLoad else { return }
            notifications = []
            unreadCount = nil
            errorMessage = error.localizedDescription
        }
        isLoading = false
    }

    /// Marks one notification read. The endpoints have been declared in
    /// APIEndpoints since the scaffold; nothing called them, so an iOS
    /// notification could never be marked read.
    func markRead(_ notification: NotificationDTO) async {
        guard let id = notification.id, !notification.isRead else { return }
        do {
            let _: NotificationDTO? = try await client.put(APIEndpoints.markNotificationRead(id: id))
            await load()
        } catch {
            actionError = error.localizedDescription
        }
    }

    func markAllRead() async {
        do {
            let _: [String: Int]? = try await client.put(APIEndpoints.markAllNotificationsRead)
            await load()
        } catch {
            actionError = error.localizedDescription
        }
    }
}

// MARK: - Health Records (Tabbed — matches Angular my-records.ts)

struct HealthRecordsView: View {
    var embeddedInNav: Bool = true
    @StateObject private var vm = HealthRecordsViewModel()
    @State private var selectedTab = 0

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
            patientIdentityHeader

            // Tab picker
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    TabChip(title: "overview".localized, isSelected: selectedTab == 0) { selectedTab = 0 }
                    TabChip(title: "vitals".localized, isSelected: selectedTab == 1) { selectedTab = 1 }
                    TabChip(title: "lab_results".localized, isSelected: selectedTab == 2) { selectedTab = 2 }
                    TabChip(title: "medications".localized, isSelected: selectedTab == 3) { selectedTab = 3 }
                    TabChip(title: "immunizations".localized, isSelected: selectedTab == 4) { selectedTab = 4 }
                    TabChip(title: "treatment_plans".localized, isSelected: selectedTab == 5) { selectedTab = 5 }
                    TabChip(title: "referrals".localized, isSelected: selectedTab == 6) { selectedTab = 6 }
                    TabChip(title: "encounters".localized, isSelected: selectedTab == 7) { selectedTab = 7 }
                }
                .padding(.horizontal)
            }
            .padding(.vertical, 8)

            if vm.isLoading {
                ProgressView("loading".localized).padding()
            } else if (selectedTab == 5 && vm.plansFailed) || (selectedTab == 6 && vm.referralsFailed) {
                VStack {
                    Text("record_history_load_error".localized)
                    Button("retry".localized) { Task { await vm.loadAll() } }
                }.padding()
            } else {
                switch selectedTab {
                case 0: overviewTab
                case 1: vitalsTab
                case 2: labsTab
                case 3: medicationsTab
                case 4: immunizationsTab
                case 5: treatmentPlansTab
                case 6: referralsTab
                case 7: encountersTab
                default: overviewTab
                }
            }
        }
        .navigationTitle("health_records".localized)
        .refreshable { await vm.loadAll() }
    }

    private var patientIdentityHeader: some View {
        VStack(alignment: .leading, spacing: 8) {
            let profile = vm.summary?.profile
            Text(profile?.fullName.isEmpty == false ? profile?.fullName ?? "my_chart".localized : "my_chart".localized)
                .font(.title3.bold())
                .foregroundColor(Color("BrandPrimaryText"))
            if let mrn = profile?.mrn, !mrn.isEmpty {
                Text(String(format: "mrn_format".localized, mrn)).font(.subheadline)
            }
            let details = [profile?.dateOfBirth.map { String(format: "dob_format".localized, PatientDate.calendarDay($0)) },
                           EnumLabel.label(.gender, profile?.gender, rawFallback: true)]
                .compactMap { $0 }
                .filter { !$0.isEmpty }
            if !details.isEmpty {
                Text(details.joined(separator: "  |  "))
                    .font(.subheadline)
                    .foregroundColor(.secondary)
            }
            if let profile { RecordIdentity(profile: profile) }
            let primarySource = profile?.hospitalName
                ?? profile?.primaryHospitalName
                ?? profile?.hospitalId.map { String(format: "hospital_id_format".localized, $0) }
                ?? profile?.primaryHospitalId.map { String(format: "hospital_id_format".localized, $0) }
            if let hospital = primarySource, !hospital.isEmpty {
                SourceLine(parts: [String(format: "primary_hospital_format".localized, hospital)])
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(Color.accentColor.opacity(0.12))
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal)
        .padding(.top, 12)
    }

    // MARK: Overview

    private var overviewTab: some View {
        List {
            if let profile = vm.summary?.profile {
                Section("personal_information".localized) {
                    if let dob = profile.dateOfBirth { HStack { Text("date_of_birth".localized).foregroundColor(.secondary); Spacer(); Text(PatientDate.calendarDay(dob)) } }
                    if let gender = profile.gender { HStack { Text("gender".localized).foregroundColor(.secondary); Spacer(); Text(EnumLabel.text(.gender, gender, rawFallback: true)) } }
                }
            }
            Section("allergies".localized) {
                let allergies = vm.summary?.allergies ?? []
                if allergies.isEmpty {
                    Text("no_known_allergies".localized).foregroundColor(.secondary)
                } else {
                    ForEach(allergies, id: \.self) {
                        Label($0, systemImage: "exclamationmark.triangle.fill").foregroundColor(.red)
                    }
                }
            }
            Section("active_conditions".localized) {
                let conditions = vm.summary?.conditions ?? []
                if conditions.isEmpty {
                    Text("record_no_conditions".localized).foregroundColor(.secondary)
                } else {
                    ForEach(conditions, id: \.self) { Text($0) }
                }
            }
        }
        .listStyle(.insetGrouped)
    }

    // MARK: Vitals

    private var vitalsTab: some View {
        Group {
            let vitals = vm.summary?.allVitals ?? []
            if vitals.isEmpty {
                ContentUnavailableView("no_vitals".localized, systemImage: "waveform.path.ecg",
                                       description: Text("no_vitals_desc".localized))
            } else {
                List(vitals) { vital in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(vital.recordedDateDisplay).font(.headline)
                        Text(vital.allReadings.map { "\($0.label): \($0.value)" }.joined(separator: "  |  "))
                            .font(.subheadline)
                            .foregroundColor(.secondary)
                        SourceLine(parts: [vital.hospitalName ?? vital.hospitalId.map { String(format: "hospital_id_format".localized, $0) }, vital.recordedByName.map { String(format: "screen_recorded_by".localized, $0) }, vital.sourceDisplay])
                    }
                    .padding(.vertical, 4)
                }
                .listStyle(.insetGrouped)
            }
        }
    }

    // MARK: Encounters

    private var encountersTab: some View {
        Group {
            if vm.encounters.isEmpty {
                ContentUnavailableView("no_encounters".localized, systemImage: "building.2.fill",
                                       description: Text("screen_no_encounters_found".localized))
            } else {
                List(vm.encounters) { enc in
                    VStack(alignment: .leading, spacing: 4) {
                        EncounterRowView(encounter: enc)
                        SourceLine(parts: [enc.hospitalName, enc.providerName, enc.department])
                    }
                }
                .listStyle(.insetGrouped)
            }
        }
    }

    // MARK: Labs

    private var labsTab: some View {
        Group {
            if let error = vm.labsError {
                Text(error)
            } else if vm.labs.isEmpty {
                ContentUnavailableView("no_lab_results".localized, systemImage: "testtube.2",
                                       description: Text("screen_no_lab_results_on_file".localized))
            } else {
                List(vm.labs) { lab in
                    VStack(alignment: .leading, spacing: 4) {
                        LabResultSummaryRow(result: lab)
                        SourceLine(parts: [lab.hospitalName, lab.orderedBy.map { String(format: "ordered_by_with_value".localized, $0) }])
                    }
                }
                .listStyle(.insetGrouped)
            }
        }
    }

    // MARK: Medications

    private var medicationsTab: some View {
        Group {
            if let error = vm.medicationsError {
                Text(error)
            } else if vm.medications.isEmpty {
                ContentUnavailableView("screen_no_medications".localized, systemImage: "pill.fill",
                                       description: Text("screen_no_medications_on_record".localized))
            } else {
                List(vm.medications) { med in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(med.displayName).font(.headline)
                            if let dosage = med.dosage { Text(dosage).font(.subheadline).foregroundColor(.secondary) }
                            SourceLine(parts: [med.prescribedBy.map { String(format: "prescribed_by_with_value".localized, $0) }, med.frequency])
                        }
                        Spacer()
                        StatusBadge(text: med.statusEnum.localizedLabel,
                                    color: med.statusEnum.tone.badgeColor)
                    }
                }
                .listStyle(.insetGrouped)
            }
        }
    }

    // MARK: Immunizations

    private var immunizationsTab: some View {
        Group {
            if vm.immunizations.isEmpty {
                ContentUnavailableView("no_immunizations".localized, systemImage: "syringe.fill",
                                       description: Text("screen_no_immunization_records".localized))
            } else {
                List(vm.immunizations) { imm in
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Text(imm.vaccineName ?? "screen_vaccine".localized).font(.headline)
                            Spacer()
                            StatusBadge(text: EnumLabel.text(.immunizationStatus, imm.status), color: "green")
                        }
                        if let provider = imm.provider {
                            Text(String(format: "screen_by".localized, provider)).font(.caption).foregroundColor(.secondary)
                        }
                        if let date = imm.dateAdministered {
                            Text(PatientDate.day(date)).font(.caption2).foregroundColor(.secondary)
                        }
                    }
                    .padding(.vertical, 4)
                }
                .listStyle(.insetGrouped)
            }
        }
    }

    // MARK: Treatment Plans

    private var treatmentPlansTab: some View {
        Group {
            if vm.treatmentPlans.isEmpty {
                ContentUnavailableView("no_treatment_plans".localized, systemImage: "list.clipboard",
                                       description: Text("no_treatment_plans".localized))
            } else {
                List(vm.treatmentPlans) { plan in
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(alignment: .top) {
                            Text(plan.title ?? "record_treatment_plan".localized).font(.headline)
                            Spacer()
                            // REVISIONS_REQUIRED printed as "Revisions_required",
                            // in English inside the French build.
                            StatusBadge(text: EnumLabel.text(.treatmentPlanStatus, plan.status), color: "blue")
                        }
                        if let goals = plan.goals, !goals.isEmpty {
                            Text(goals).font(.subheadline).foregroundColor(.secondary)
                        }
                        SourceLine(parts: [plan.doctorName.map { String(format: "created_by_format".localized, $0) }, plan.hospitalName])
                        if let timeline = plan.timelineSummary { LabeledContent("record_treatment_plan_timeline".localized, value: timeline) }
                        if let followUp = plan.followUpSummary { LabeledContent("record_treatment_plan_follow_up".localized, value: followUp) }
                        let dates = [plan.startDate, plan.endDate].compactMap { $0.map(PatientDate.day) }
                        if !dates.isEmpty {
                            Text(dates.joined(separator: " - ")).font(.caption2).foregroundColor(.secondary)
                        }
                    }
                    .padding(.vertical, 4)
                }
                .listStyle(.insetGrouped)
            }
        }
    }

    // MARK: Referrals

    private var referralsTab: some View {
        Group {
            if vm.referrals.isEmpty {
                ContentUnavailableView("no_referrals".localized, systemImage: "arrowshape.turn.up.right.fill",
                                       description: Text("no_referrals".localized))
            } else {
                List(vm.referrals) { referral in
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(alignment: .top) {
                            Text(EnumLabel.label(.referralSpecialty, referral.toSpecialty, rawFallback: true) ?? "referrals".localized).font(.headline)
                            Spacer()
                            StatusBadge(text: EnumLabel.text(.referralStatus, referral.status), color: "blue")
                        }
                        if let doctor = referral.toDoctorName, !doctor.isEmpty {
                            Text(doctor).font(.subheadline).foregroundColor(.secondary)
                        }
                        if let reason = referral.reason, !reason.isEmpty {
                            Text(reason).font(.caption).foregroundColor(.secondary)
                        }
                        SourceLine(parts: [referral.toHospitalName,
                                           referral.fromDoctorName.map { String(format: "referral_from_format".localized, $0) },
                                           EnumLabel.label(.referralUrgency, referral.urgency)])
                        if let type = EnumLabel.label(.referralType, referral.referralType) { Text(type) }
                        if let time = referral.scheduledAppointmentAt {
                            LabeledContent("record_referral_appointment".localized, value: PatientDate.dayTime(time))
                        }
                        if let location = referral.appointmentLocation {
                            LabeledContent("record_referral_appointment_location".localized, value: location)
                        }
                        if let date = referral.referralDate {
                            Text(PatientDate.day(date)).font(.caption2).foregroundColor(.secondary)
                        }
                    }
                    .padding(.vertical, 4)
                }
                .listStyle(.insetGrouped)
            }
        }
    }
}

private struct SourceLine: View {
    let parts: [String?]

    var body: some View {
        // The closure needs an explicit signature: it is multi-statement and
        // its only other `return` is a bare `nil`, so the compiler has nothing
        // to infer ElementOfResult from and the build fails outright.
        let text = parts.compactMap { (part: String?) -> String? in
            guard let value = part?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty, value != "—" else {
                return nil
            }
            return value
        }
        .reduce(into: [String]()) { values, value in
            if !values.contains(value) { values.append(value) }
        }
        .joined(separator: "  |  ")

        if !text.isEmpty {
            Text(String(format: "source_format".localized, text))
                .font(.caption)
                .fontWeight(.medium)
                .foregroundColor(Color("BrandPrimaryText"))
        }
    }
}

struct TabChip: View {
    let title: String
    let isSelected: Bool
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.subheadline).bold()
                .padding(.horizontal, 14).padding(.vertical, 8)
                .background(isSelected ? Color("BrandPrimary") : Color(.secondarySystemBackground))
                .foregroundColor(isSelected ? .white : .primary)
                .cornerRadius(20)
        }
    }
}

@MainActor
final class HealthRecordsViewModel: ObservableObject {
    private let client: APIClient
    init(client: APIClient = .shared) { self.client = client }

    @Published var summary: HealthSummaryDTO?
    @Published var encounters: [EncounterDTO] = []
    @Published var labsError: String?
    @Published var medicationsError: String?
    @Published var labs: [LabResultDTO] = []
    @Published var medications: [MedicationDTO] = []
    @Published var immunizations: [ImmunizationDTO] = []
    @Published var treatmentPlans: [TreatmentPlanDTO] = []
    @Published var referrals: [ReferralDTO] = []
    @Published var isLoading = false

    @Published var plansFailed = false
    @Published var referralsFailed = false

    func loadAll() async {
        guard !isLoading else { return }
        labsError = nil
        medicationsError = nil
        plansFailed = false
        referralsFailed = false
        isLoading = true
        await withTaskGroup(of: Void.self) { group in
            group.addTask { @MainActor in
                self.summary = try? await self.client.get(APIEndpoints.healthSummary)
            }
            group.addTask { @MainActor in
                self.encounters = await (try? self.client.get(APIEndpoints.encounters)) ?? []
            }
            group.addTask { @MainActor in
                var rows = [LabResultDTO]()
                do {
                    while true {
                        let batch: [LabResultDTO] = try await self.client.get(APIEndpoints.labResults, queryItems: [
                            URLQueryItem(name: "limit", value: "50"), URLQueryItem(name: "offset", value: String(rows.count))
                        ])
                        rows.append(contentsOf: batch)
                        if batch.count < 50 { break }
                    }
                    self.labs = rows
                } catch { self.labs = []; self.labsError = error.localizedDescription }
            }
            group.addTask { @MainActor in
                do {
                    let result: ([MedicationDTO], Int?) = try await self.client.allRecordPages(APIEndpoints.medications + "/page")
                    self.medications = result.0
                } catch {
                    self.medications = []
                    self.medicationsError = error.localizedDescription
                }
            }
            group.addTask { @MainActor in
                self.immunizations = await (try? self.client.get(APIEndpoints.immunizations)) ?? []
            }
            group.addTask { @MainActor in
                do {
                    var rows = [TreatmentPlanDTO]()
                    var seen = Set<String>()
                    var index = 0
                    while true {
                        let page: PageDTO<TreatmentPlanDTO> = try await self.client.get(APIEndpoints.treatmentPlans,
                            queryItems: [URLQueryItem(name: "page", value: String(index)),
                                         URLQueryItem(name: "size", value: "50")])
                        rows += page.content.filter { row in row.id.map { seen.insert($0).inserted } ?? true }
                        index += 1
                        if page.content.isEmpty || (index >= (page.totalPages ?? 0) && page.last != false) { break }
                    }
                    self.treatmentPlans = rows
                } catch {
                    self.treatmentPlans = []
                    self.plansFailed = true
                }
            }
            group.addTask { @MainActor in
                do {
                    self.referrals = try await self.client.get(APIEndpoints.referrals)
                } catch {
                    self.referrals = []
                    self.referralsFailed = true
                }
            }
        }
        isLoading = false
    }
}
