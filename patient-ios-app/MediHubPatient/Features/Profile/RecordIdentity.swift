import SwiftUI

struct RecordIdentity: View {
    let profile: PatientProfileDTO
    var showHospitalNumbers = true

    var body: some View {
        ForEach(showHospitalNumbers ? profile.numberedRecords : [], id: \.hospitalId) { record in
            LabeledContent(record.hospitalName ?? "record_unknown_hospital".localized, value: record.mrn ?? "")
        }
        if let confirmed = profile.confirmedGroup {
            LabeledContent("blood_type".localized, value: confirmed)
            Text(["record_blood_confirmed".localized, profile.bloodGroup?.confirmedHospitalName,
                  profile.bloodGroup?.confirmedAt.map(PatientDate.day)].compactMap { $0 }.joined(separator: " · "))
            if let conflicting = profile.conflictingGroup {
                Text(String(format: "record_blood_conflict".localized, conflicting)).foregroundStyle(.red)
            }
        } else if let declared = profile.declaredGroup {
            LabeledContent("blood_type".localized, value: [declared, "record_blood_declared".localized].joined(separator: " · "))
        }
    }
}
