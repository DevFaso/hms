import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');
test('desk history stays a metadata projection with selected-hospital and registration gates', () => {
  const service = read(
    '../../../hospital-core/src/main/java/com/example/hms/service/FrontDeskVisitHistoryService.java',
  );
  assert.ok(
    service.indexOf('scopes.requirePinned()') <
      service.indexOf('registrations.existsByPatientIdAndHospitalId'),
  );
  assert.ok(
    service.indexOf('registrations.existsByPatientIdAndHospitalId') <
      service.indexOf('encounters.findFrontDeskVisitHistory'),
  );
  const dto = read(
    '../../../hospital-core/src/main/java/com/example/hms/payload/dto/FrontDeskVisitDTO.java',
  );
  assert.doesNotMatch(dto, /(?<!Clinical)notes|diagnos|chiefComplaint|treatment|Patient\s/i);
  const repo = read(
    '../../../hospital-core/src/main/java/com/example/hms/repository/EncounterRepository.java',
  );
  const query = repo.slice(repo.indexOf('/** D6219:'), repo.indexOf('findFrontDeskVisitHistory'));
  assert.match(query, /e.patient.id = :patientId AND e.hospital.id = :hospitalId/);
  assert.match(query, /NOT_PRESCRIPTION_ANCHOR/);
  assert.doesNotMatch(query, /JOIN FETCH|e\.notes[ ,)]|e\.chiefComplaint/);
});
test('front-desk history is a separate read component behind the existing front-desk gate', () => {
  const html = read('../../src/app/patients/patient-detail.html');
  assert.match(html, /@if \(isFrontDeskOnly\(\)\) \{\s*<app-front-desk-visit-history/);
  const panel = read(
    '../../src/app/patients/front-desk-visit-history/front-desk-visit-history.component.ts',
  );
  assert.match(panel, /backgroundRequestOptions/);
  assert.doesNotMatch(panel, /EncounterService|\.(?:post|put|patch|delete)\(/);
});
