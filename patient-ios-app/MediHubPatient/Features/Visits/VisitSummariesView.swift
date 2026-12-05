import SwiftUI

// MARK: - Visit Summaries (After-Visit Summaries) — Read-only

struct VisitSummariesView: View {
    var embeddedInNav: Bool = true
    @StateObject private var vm = VisitSummariesViewModel()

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
            if vm.isLoading, vm.summaries.isEmpty {
                ProgressView("loading".localized)
            } else if vm.summaries.isEmpty {
                ContentUnavailableView(
                    "no_summaries".localized,
                    systemImage: "doc.text.fill",
                    description: Text("no_summaries_desc".localized)
                )
            } else {
                ScrollView {
                    LazyVStack(spacing: 16) {
                        ForEach(vm.summaries) { summary in
                            VisitSummaryCard(summary: summary)
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                }
                .background(Color(.systemGroupedBackground))
            }
        }
        .navigationTitle("visit_summaries_title".localized)
        .refreshable { await vm.load() }
    }
}

// MARK: - Summary Card

struct VisitSummaryCard: View {
    let summary: AfterVisitSummaryDTO
    @State private var showingDocument = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {

            // ── Header ──
            headerSection
                .padding(16)
            if summary.pendingSignature == true { Text("patient_summary_pending".localized).padding(.horizontal) }

            if let id = summary.encounterId, !id.isEmpty {
                Button("visit_document".localized) { showingDocument = true }
                    .padding(.horizontal)
                    .sheet(isPresented: $showingDocument) { VisitDocumentView(id: id).id(id) }
            }

            Divider()

            // ── Body ──
            VStack(alignment: .leading, spacing: 16) {

                // Encounter type badge
                if let encounterType = summary.encounterType, !encounterType.isEmpty {
                    Text(EnumLabel.text(.encounterType, encounterType))
                        .font(.caption.weight(.semibold))
                        .textCase(.uppercase)
                        .tracking(0.5)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(Color("BrandPrimary").opacity(0.1))
                        .foregroundColor(Color("BrandPrimaryText"))
                        .clipShape(Capsule())
                }

                // Diagnosis
                if let diag = summary.dischargeDiagnosis, !diag.isEmpty {
                    iconSection(icon: "stethoscope", iconColor: .red, title: "diagnosis".localized, body: diag)
                }

                // Treatment Summary / Hospital Course
                if let course = summary.hospitalCourse, !course.isEmpty {
                    iconSection(icon: "heart.text.clipboard", iconColor: .purple, title: "screen_treatment_summary".localized, body: course)
                }

                // Disposition + Condition row
                if summary.disposition != nil || summary.dischargeCondition != nil {
                    HStack(spacing: 12) {
                        if let disposition = summary.disposition, !disposition.isEmpty {
                            infoPill(
                                icon: "arrow.right.circle.fill",
                                color: .indigo,
                                label: "screen_disposition".localized,
                                value: EnumLabel.text(.dischargeDisposition, disposition)
                            )
                        }
                        if let condition = summary.dischargeCondition, !condition.isEmpty {
                            infoPill(
                                icon: "waveform.path.ecg",
                                color: .teal,
                                label: "screen_condition".localized,
                                value: condition.capitalized
                            )
                        }
                    }
                }

                // Medications
                if let meds = summary.medicationReconciliation, !meds.isEmpty {
                    medicationsSection(meds)
                }

                // Follow-up instructions
                if let instructions = summary.followUpInstructions, !instructions.isEmpty {
                    iconSection(icon: "calendar.badge.clock", iconColor: .orange, title: "screen_follow_up_instructions".localized, body: instructions)
                }

                // Activity restrictions
                if let restrictions = summary.activityRestrictions, !restrictions.isEmpty {
                    iconSection(icon: "figure.walk", iconColor: .cyan, title: "screen_activity_restrictions".localized, body: restrictions)
                }

                // Diet instructions
                if let diet = summary.dietInstructions, !diet.isEmpty {
                    iconSection(icon: "fork.knife", iconColor: .green, title: "screen_diet_instructions".localized, body: diet)
                }

                // Wound care
                if let wound = summary.woundCareInstructions, !wound.isEmpty {
                    iconSection(icon: "bandage.fill", iconColor: .pink, title: "screen_wound_care".localized, body: wound)
                }

                // Warning signs
                if let warnings = summary.warningSigns, !warnings.isEmpty {
                    warningSection(warnings)
                }

                // Patient education
                if let education = summary.patientEducationProvided, !education.isEmpty {
                    iconSection(icon: "book.fill", iconColor: Color("BrandPrimary"), title: "screen_patient_education".localized, body: education)
                }

                // Additional notes
                if let notes = summary.additionalNotes, !notes.isEmpty {
                    iconSection(icon: "note.text", iconColor: .secondary, title: "additional_notes".localized, body: notes)
                }

                // Follow-up appointments
                if let appts = summary.followUpAppointments, !appts.isEmpty {
                    appointmentsSection(appts)
                }

            }
            .padding(16)

        }
        .background(Color(.systemBackground))
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .shadow(color: Color.black.opacity(0.06), radius: 8, x: 0, y: 2)
    }

    // MARK: - Header

    private var headerSection: some View {
        HStack(alignment: .top) {
            // Provider avatar circle
            ZStack {
                Circle()
                    .fill(Color("BrandPrimary").opacity(0.12))
                    .frame(width: 44, height: 44)
                Image(systemName: "person.fill")
                    .font(.system(size: 18, weight: .medium))
                    .foregroundColor(Color("BrandPrimaryText"))
            }

            VStack(alignment: .leading, spacing: 2) {
                Text(summary.dischargingProviderName ?? "provider".localized)
                    .font(.headline)
                if let hospital = summary.hospitalName {
                    Text(hospital)
                        .font(.subheadline)
                        .foregroundColor(.secondary)
                }
            }
            .padding(.leading, 4)

            Spacer()

            VStack(alignment: .trailing, spacing: 6) {
                if let date = summary.dischargeDate ?? summary.dischargeTime {
                    Text(formatDate(String(date.prefix(10))))
                        .font(.caption.weight(.medium))
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(Color("BrandPrimary").opacity(0.1))
                        .foregroundColor(Color("BrandPrimaryText"))
                        .clipShape(Capsule())
                }
                statusBadge
            }
        }
    }

    private var statusBadge: some View {
        let isFinalized = summary.isFinalized == true
        return Text(isFinalized ? "screen_finalized".localized : "rx_status_draft".localized)
            .font(.system(size: 10, weight: .bold))
            .textCase(.uppercase)
            .tracking(0.3)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(isFinalized ? Color.green.opacity(0.12) : Color.orange.opacity(0.12))
            .foregroundColor(isFinalized ? .green : .orange)
            .clipShape(Capsule())
    }

    // MARK: - Section Builders

    @ViewBuilder
    private func iconSection(icon: String, iconColor: Color, title: String, body: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: icon)
                .font(.system(size: 14, weight: .medium))
                .foregroundColor(iconColor)
                .frame(width: 20, alignment: .center)
                .padding(.top, 2)

            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.3)
                Text(body)
                    .font(.subheadline)
                    .foregroundColor(.primary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    @ViewBuilder
    private func infoPill(icon: String, color: Color, label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 4) {
                Image(systemName: icon)
                    .font(.system(size: 10))
                    .foregroundColor(color)
                Text(label)
                    .font(.system(size: 10, weight: .semibold))
                    .foregroundColor(.secondary)
                    .textCase(.uppercase)
            }
            Text(value)
                .font(.subheadline.weight(.medium))
                .foregroundColor(color)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(color.opacity(0.06))
        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
    }

    @ViewBuilder
    private func medicationsSection(_ meds: [MedicationReconciliationDTO]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Image(systemName: "pill.fill")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundColor(Color("BrandPrimaryText"))
                Text("medications".localized)
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.3)
                Spacer()
                Text("\(meds.count)")
                    .font(.caption2.weight(.bold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color("BrandPrimary").opacity(0.12))
                    .foregroundColor(Color("BrandPrimaryText"))
                    .clipShape(Capsule())
            }

            VStack(spacing: 0) {
                ForEach(Array(meds.enumerated()), id: \.offset) { idx, med in
                    HStack(spacing: 10) {
                        Circle()
                            .fill(Color("BrandPrimary").opacity(0.15))
                            .frame(width: 28, height: 28)
                            .overlay(
                                Image(systemName: "pill.fill")
                                    .font(.system(size: 11))
                                    .foregroundColor(Color("BrandPrimaryText"))
                            )

                        VStack(alignment: .leading, spacing: 1) {
                            Text(med.medicationName ?? "enum_unknown".localized)
                                .font(.subheadline.weight(.medium))
                            HStack(spacing: 6) {
                                if let dosage = med.dosage {
                                    Text(dosage)
                                        .font(.caption)
                                        .foregroundColor(.secondary)
                                }
                                if let freq = med.frequency {
                                    Text("•")
                                        .font(.caption)
                                        .foregroundColor(.secondary.opacity(0.5))
                                    Text(freq)
                                        .font(.caption)
                                        .foregroundColor(.secondary)
                                }
                            }
                        }

                        Spacer()
                    }
                    .padding(.vertical, 8)
                    .padding(.horizontal, 10)

                    if idx < meds.count - 1 {
                        Divider().padding(.leading, 48)
                    }
                }
            }
            .background(Color(.secondarySystemGroupedBackground))
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
    }

    @ViewBuilder
    private func warningSection(_ warnings: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 18))
                .foregroundColor(.white)
                .padding(6)
                .background(Color.orange)
                .clipShape(Circle())

            VStack(alignment: .leading, spacing: 3) {
                Text("edu_cat_warning_signs".localized)
                    .font(.caption.weight(.bold))
                    .foregroundColor(.orange)
                    .textCase(.uppercase)
                    .tracking(0.3)
                Text(warnings)
                    .font(.subheadline)
                    .foregroundColor(.primary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(Color.orange.opacity(0.08))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(Color.orange.opacity(0.2), lineWidth: 1)
                )
        )
    }

    @ViewBuilder
    private func appointmentsSection(_ appts: [FollowUpAppointmentDTO]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Image(systemName: "calendar.badge.clock")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundColor(.orange)
                Text("screen_follow_up_appointments".localized)
                    .font(.caption.weight(.semibold))
                    .foregroundColor(.secondary)
                    .textCase(.uppercase)
                    .tracking(0.3)
            }

            ForEach(Array(appts.enumerated()), id: \.offset) { idx, appt in
                HStack(spacing: 10) {
                    RoundedRectangle(cornerRadius: 4, style: .continuous)
                        .fill(Color.orange.opacity(0.6))
                        .frame(width: 3, height: 30)

                    VStack(alignment: .leading, spacing: 1) {
                        if let name = appt.providerName {
                            Text(name).font(.subheadline.weight(.medium))
                        }
                        if let date = appt.appointmentDate {
                            Text(formatDate(String(date.prefix(10))))
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                        if let notes = appt.notes {
                            Text(notes)
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                    }
                }
                .padding(.vertical, 4)
            }
        }
    }

    // MARK: - Helpers

    private func formatDate(_ iso: String) -> String {
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM-dd"
        guard let date = formatter.date(from: iso) else { return iso }
        formatter.dateFormat = "MMM d, yyyy"
        return formatter.string(from: date)
    }
}

// MARK: - ViewModel

@MainActor
final class VisitSummariesViewModel: ObservableObject {
    @Published var summaries: [AfterVisitSummaryDTO] = []
    @Published var isLoading = false
    @Published var errorMessage: String?

    func load() async {
        isLoading = true
        errorMessage = nil
        summaries = await (try? APIClient.shared.get(
            APIEndpoints.afterVisitSummaries,
            queryItems: [
                URLQueryItem(name: "page", value: "0"),
                URLQueryItem(name: "size", value: "50")
            ]
        )) ?? []
        isLoading = false
    }
}

struct VisitBloodGroup: Decodable {
    let declared: String?
    let confirmed: String?
    let confirmedAt: String?
    let confirmedHospitalName: String?
    let discrepancy: Bool?
}

struct PatientVisitDocument: Decodable {
    let socialHistory: VisitSocialHistory?
    let orderedTests: [VisitOrder]?
    let currentMedications: [VisitMedication]?

    var medicationGroups: [[VisitMedication]] {
        var groups = [[VisitMedication]]()
        var indexByDrug = [String: Int]()
        for line in currentMedications ?? [] {
            if let key = nonblank(line.drugKey) {
                if let index = indexByDrug[key] {
                    groups[index].append(line)
                    continue
                }
                indexByDrug[key] = groups.count
            }
            groups.append([line])
        }
        return groups
    }
    let vitalSigns: VisitVitals?
    let patientBloodType: String?
    let patientBloodGroup: VisitBloodGroup?

    private func nonblank(_ value: String?) -> String? {
        guard let value, !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return value
    }

    var confirmedGroup: String? { nonblank(patientBloodGroup?.confirmed) }
    var declaredGroup: String? { nonblank(patientBloodGroup?.declared) ?? nonblank(patientBloodType) }
    var conflictingGroup: String? {
        guard let declaredGroup,
              patientBloodGroup?.discrepancy == true else { return nil }
        return declaredGroup
    }

    let patientName: String?
    let patientDateOfBirth: String?
    let patientMrn: String?
    let visitDate: String?
    let providerName: String?
    let departmentName: String?
    let hospitalName: String?
    let signedAt: String?
    let signedByName: String?
    let followUpAppointmentDate: String?
    let followUpAppointmentTime: String?
    let followUpClinicianName: String?
    let followUpDepartmentName: String?
    let hospitalPhone: String?
    let departmentPhone: String?
    let allergies: [VisitAllergy]?
    let medicalHistory: [VisitMedical]?
    let surgicalHistory: [VisitSurgical]?
    let familyHistory: [VisitFamily]?
    let noteAddenda: [VisitAddendum]?
    static func load(id: String, client: APIClient = .shared) async throws -> Self {
        let value: Self = try await client.get("/encounters/\(id)/avs")
        guard value.encounterId == id else { throw URLError(.badServerResponse) }
        return value
    }

    let encounterId: String
    let pendingSignature: Bool?
    let dischargeDiagnoses: [String]?
    let chiefComplaint: String?
    let clinicalAssessment: String?
    let clinicalPlan: String?
    let prescriptionSummary: String?
    let referralSummary: String?
    let followUpInstructions: String?
    let patientEducationMaterials: String?
}

private struct VisitDocumentView: View {
    let id: String
    @State private var document: PatientVisitDocument?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let doc = document {
                        if doc.pendingSignature == true { Text("patient_summary_pending".localized) }
                        section("visit_document_patient", doc.patientName)
                        section("visit_document_birth", doc.patientDateOfBirth)
                        section("visit_document_mrn", doc.patientMrn)
                        if let confirmed = doc.confirmedGroup {
                            section("visit_document_blood", confirmed)
                            Text(["visit_document_confirmed".localized, doc.patientBloodGroup?.confirmedHospitalName,
                                  doc.patientBloodGroup?.confirmedAt].compactMap { $0 }.joined(separator: " · "))
                            if let conflicting = doc.conflictingGroup {
                                Text(String(format: "visit_document_discrepancy".localized, conflicting))
                                    .foregroundStyle(.red)
                            }
                        } else if let declared = doc.declaredGroup {
                            section("visit_document_blood", [declared, "visit_document_declared".localized].joined(separator: " · "))
                        }
                        section("visit_document_date", doc.visitDate)
                        if let social = doc.socialHistory {
                            section("visit_document_tobacco", social.tobaccoUse.map { ($0 ? "visit_document_yes" : "visit_document_no").localized })
                            section("visit_document_alcohol", social.alcoholUse.map { ($0 ? "visit_document_yes" : "visit_document_no").localized })
                            section("visit_document_occupation", social.occupation)
                        }
                        if let vitals = doc.vitalSigns { VisitVitalSigns(vitals: vitals) }
                        VisitOrders(orders: (doc.orderedTests ?? []).filter { $0.kind == "LAB" || $0.kind == "IMAGING" })
                        section("visit_document_hospital", doc.hospitalName)
                        section("visit_document_department", doc.departmentName)
                        section("visit_document_provider", doc.providerName)
                        section("visit_document_signature", [doc.signedByName, doc.signedAt].compactMap { $0 }.joined(separator: " · "))
                        section("visit_document_follow_up", [doc.followUpAppointmentDate, doc.followUpAppointmentTime, doc.followUpDepartmentName, doc.followUpClinicianName].compactMap { $0 }.joined(separator: " · "))
                        section("visit_document_contact", [doc.departmentPhone, doc.hospitalPhone].compactMap { $0 }.joined(separator: " · "))
                        section("visit_document_allergy", doc.allergies?.map { row in
                            [row.allergen, row.reaction, row.severity].compactMap { $0 }.joined(separator: " · ")
                        }.joined(separator: "\n"))
                        section("visit_document_medical", doc.medicalHistory?.map { row in
                            [row.condition, row.status].compactMap { $0 }.joined(separator: " · ")
                        }.joined(separator: "\n"))
                        section("visit_document_surgical", doc.surgicalHistory?.map { row in
                            [row.procedure, row.date].compactMap { $0 }.joined(separator: " · ")
                        }.joined(separator: "\n"))
                        section("visit_document_family", doc.familyHistory?.map { row in
                            [row.relationship, row.condition].compactMap { $0 }.joined(separator: " · ")
                        }.joined(separator: "\n"))
                        section("visit_document_addenda", doc.noteAddenda?.filter { $0.signedAt != nil }.map { row in
                            [row.content, row.authorName, row.authorCredentials, row.signedAt].compactMap { $0 }.joined(separator: " · ")
                        }.joined(separator: "\n"))
                        section("visit_document_diagnoses", doc.dischargeDiagnoses?.joined(separator: "\n"))
                        section("visit_document_chief_complaint", doc.chiefComplaint)
                        section("visit_document_clinical_assessment", doc.clinicalAssessment)
                        section("visit_document_clinical_plan", doc.clinicalPlan)
                        section("visit_document_prescription_summary", doc.prescriptionSummary)
                        if !doc.medicationGroups.isEmpty { VisitMedicationGroups(groups: doc.medicationGroups) }
                        section("visit_document_referral_summary", doc.referralSummary)
                        section("visit_document_follow_up_instructions", doc.followUpInstructions)
                        section("visit_document_patient_education_materials", doc.patientEducationMaterials)
                    } else if failed {
                        Text("visit_document_error".localized)
                        Button("retry".localized) { attempt += 1 }
                    } else {
                        ProgressView()
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding()
            }
            .navigationTitle("visit_document".localized)
            .task(id: attempt) {
                failed = false
                do {
                    let value = try await PatientVisitDocument.load(id: id)
                    guard !Task.isCancelled else { return }
                    document = value
                } catch {
                    if !Task.isCancelled { failed = true }
                }
            }
        }
    }

    @ViewBuilder private func section(_ key: String, _ value: String?) -> some View {
        if let value, !value.isEmpty {
            VStack(alignment: .leading) {
                Text(key.localized).font(.headline)
                Text(value)
            }
        }
    }
}

struct VisitAllergy: Decodable {
    let allergen: String?
    let reaction: String?
    let severity: String?
}

struct VisitMedical: Decodable {
    let condition: String?
    let status: String?
}

struct VisitSurgical: Decodable {
    let procedure: String?
    let date: String?
}

struct VisitFamily: Decodable {
    let relationship: String?
    let condition: String?
}

struct VisitAddendum: Decodable {
    let content: String?
    let authorName: String?
    let authorCredentials: String?
    let signedAt: String?
}

struct VisitVitals: Decodable {
    let recordedAt: String?
    let systolicBpMmHg: Int?
    let diastolicBpMmHg: Int?
    let heartRateBpm: Int?
    let respiratoryRateBpm: Int?
    let temperatureCelsius: Double?
    let spo2Percent: Int?
    let bloodGlucoseMgDl: Int?
    let weightKg: Double?
    let heightCm: Double?
    let bmi: Double?
    let painScore: Int?
    let flagged: Bool?
    let valueFlags: [String: String]?
}

private struct VisitVitalSigns: View {
    let vitals: VisitVitals

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("visit_document_vitals".localized).font(.headline)
            if vitals.flagged == true { Text("visit_document_vitals_flagged".localized) }
            if let recorded = vitals.recordedAt { Text("visit_document_recorded_at".localized + " " + recorded) }
            if vitals.systolicBpMmHg != nil || vitals.diastolicBpMmHg != nil {
                let pressure = [vitals.systolicBpMmHg, vitals.diastolicBpMmHg].map { $0?.formatted() ?? "—" }.joined(separator: "/")
                measurement("visit_document_blood_pressure", pressure + " mmHg",
                            vitals.valueFlags?["systolicBpMmHg"] ?? vitals.valueFlags?["diastolicBpMmHg"])
            }
            if let value = vitals.heartRateBpm { measurement("visit_document_heart_rate", value.formatted() + " /min", vitals.valueFlags?["heartRateBpm"]) }
            if let value = vitals.respiratoryRateBpm { measurement("visit_document_respiratory_rate", value.formatted() + " /min", vitals.valueFlags?["respiratoryRateBpm"]) }
            if let value = vitals.temperatureCelsius { measurement("visit_document_temperature", value.formatted() + " °C", vitals.valueFlags?["temperatureCelsius"]) }
            if let value = vitals.spo2Percent { measurement("visit_document_spo2", value.formatted() + " %", vitals.valueFlags?["spo2Percent"]) }
            if let value = vitals.bloodGlucoseMgDl { measurement("visit_document_glucose", value.formatted() + " mg/dL", vitals.valueFlags?["bloodGlucoseMgDl"]) }
            if let value = vitals.weightKg { measurement("visit_document_weight", value.formatted() + " kg", vitals.valueFlags?["weightKg"]) }
            if let value = vitals.heightCm { measurement("visit_document_height", value.formatted() + " cm", vitals.valueFlags?["heightCm"]) }
            if let value = vitals.bmi { measurement("visit_document_bmi", value.formatted() + " kg/m²", vitals.valueFlags?["bmi"]) }
            if let value = vitals.painScore { measurement("visit_document_pain", value.formatted() + " /10", vitals.valueFlags?["painScore"]) }
        }
    }

    private func measurement(_ label: String, _ value: String, _ flag: String?) -> some View {
        let flags = ["LOW": "visit_document_flag_low", "HIGH": "visit_document_flag_high", "ABNORMAL": "visit_document_flag_abnormal"]
        return Text([label.localized, value, flag.flatMap { flags[$0]?.localized }].compactMap { $0 }.joined(separator: " · "))
    }
}

struct VisitMedication: Decodable {
    let name: String?
    let dosage: String?
    let frequency: String?
    let startDate: String?
    let prescriberName: String?
    let drugKey: String?
}

private struct VisitMedicationGroups: View {
    let groups: [[VisitMedication]]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("visit_document_current_medications".localized).font(.headline)
            ForEach(groups.indices, id: \.self) { index in
                let lines = groups[index]
                ForEach(lines.indices, id: \.self) { lineIndex in
                    let line = lines[lineIndex]
                    Text([line.name, line.dosage, line.frequency].compactMap { $0 }.joined(separator: " · "))
                    if let date = line.startDate { Text(String(format: "visit_document_since".localized, date)) }
                    if let name = line.prescriberName { Text(String(format: "visit_document_prescribed_by".localized, name)) }
                }
            }
        }
    }
}

struct VisitOrder: Decodable {
    let kind: String?
    let name: String?
    let status: String?
    let impression: String?
    let results: [VisitLabValue]?
}

struct VisitLabValue: Decodable {
    let value: String?
    let unit: String?
    let referenceRange: String?
    let abnormalFlag: String?
    let corrected: Bool?
}

private struct VisitOrders: View {
    let orders: [VisitOrder]
    private static let statuses = [
        "IMAGING/CANCELLED": "visit_document_imaging_cancelled",
        "IMAGING/COMPLETED": "visit_document_imaging_completed",
        "IMAGING/DRAFT": "visit_document_imaging_draft",
        "IMAGING/IN_PROGRESS": "visit_document_imaging_in_progress",
        "IMAGING/ORDERED": "visit_document_imaging_ordered",
        "IMAGING/PENDING_AUTHORIZATION": "visit_document_imaging_pending_authorization",
        "IMAGING/RESULTS_AVAILABLE": "visit_document_imaging_results_available",
        "IMAGING/SCHEDULED": "visit_document_imaging_scheduled",
        "LAB/AWAITING_RELEASE": "visit_document_lab_awaiting_release",
        "LAB/CANCELLED": "visit_document_lab_cancelled",
        "LAB/COLLECTED": "visit_document_lab_collected",
        "LAB/COMPLETED": "visit_document_lab_completed",
        "LAB/ENTERED_IN_ERROR": "visit_document_lab_entered_in_error",
        "LAB/IN_PROGRESS": "visit_document_lab_in_progress",
        "LAB/ORDERED": "visit_document_lab_ordered",
        "LAB/PENDING": "visit_document_lab_pending",
        "LAB/RECEIVED": "visit_document_lab_received",
        "LAB/RESULTED": "visit_document_lab_resulted",
        "LAB/VERIFIED": "visit_document_lab_verified",
    ]
    private static let flags = ["ABNORMAL_LOW": "visit_document_flag_low", "ABNORMAL_HIGH": "visit_document_flag_high",
                                "ABNORMAL": "visit_document_flag_abnormal", "CRITICAL": "visit_document_flag_critical"]

    var body: some View {
        if !orders.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text("visit_document_tests".localized).font(.headline)
                ForEach(orders.indices, id: \.self) { index in
                    let order = orders[index]
                    Text(order.name ?? "visit_document_not_provided".localized).bold()
                    if let kind = order.kind, let status = order.status, let key = Self.statuses[kind + "/" + status] {
                        Text(key.localized)
                    }
                    if order.kind == "IMAGING" {
                        if let impression = order.impression { Text(impression) }
                    } else if let results = order.results {
                        ForEach(results.indices, id: \.self) { index in
                            let result = results[index]
                            Text([result.value, result.unit].compactMap { $0 }.joined(separator: " "))
                            if let range = result.referenceRange { Text("visit_document_reference".localized + " " + range) }
                            if let code = result.abnormalFlag, let key = Self.flags[code] { Text(key.localized) }
                            if result.corrected == true { Text("visit_document_corrected".localized) }
                        }
                    }
                }
                Text("visit_document_tests_release_note".localized)
            }
        }
    }
}

struct VisitSocialHistory: Decodable {
    let tobaccoUse: Bool?
    let alcoholUse: Bool?
    let occupation: String?
}
