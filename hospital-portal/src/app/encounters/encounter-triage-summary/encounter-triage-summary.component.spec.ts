import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';

import { EncounterTriageSummaryComponent } from './encounter-triage-summary.component';
import { RoleContextService } from '../../core/role-context.service';
import { EncounterResponse } from '../../services/encounter.service';
import { VitalSignResponse, VitalSignService } from '../../services/vital-sign.service';
import { roleContextStub } from '../../testing/role-context.stub';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('EncounterTriageSummaryComponent (QA r97 R97-05)', () => {
  let vitals: jasmine.SpyObj<VitalSignService>;

  const triaged = {
    id: 'e1',
    patientId: 'p1',
    hospitalId: 'h1',
    status: 'TRIAGE',
    encounterDate: '2026-12-12T08:00:00',
    arrivalTimestamp: '2026-12-12T08:05:00',
    triageTimestamp: '2026-12-12T08:20:00',
    checkoutTimestamp: null,
    esiScore: 2,
    chiefComplaint: 'Douleur thoracique',
  } as EncounterResponse;

  const reading = (id: string, recordedAt: string, heartRateBpm: number) =>
    ({
      id,
      patientId: 'p1',
      recordedAt,
      recordedByName: 'Inf. Triage',
      heartRateBpm,
      systolicBpMmHg: 150,
      diastolicBpMmHg: 95,
      temperatureCelsius: 38.2,
    }) as VitalSignResponse;

  function render(encounter: EncounterResponse, roles: string[]) {
    TestBed.configureTestingModule({
      imports: [EncounterTriageSummaryComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: VitalSignService, useValue: vitals },
        {
          provide: RoleContextService,
          useValue: roleContextStub({ superAdmin: false, hospitalId: 'h1', roles }),
        },
      ],
    });
    const fixture = TestBed.createComponent(EncounterTriageSummaryComponent);
    fixture.componentRef.setInput('encounter', encounter);
    fixture.detectChanges();
    return fixture;
  }

  const el = (fixture: { nativeElement: HTMLElement }, testId: string) =>
    fixture.nativeElement.querySelector<HTMLElement>(`[data-testid="${testId}"]`);

  beforeEach(() => {
    vitals = jasmine.createSpyObj('VitalSignService', ['list']);
    vitals.list.and.returnValue(of([]));
  });

  it('shows the triage level, the chief complaint and when the patient was triaged', () => {
    const fixture = render(triaged, ['ROLE_DOCTOR']);
    expect(el(fixture, 'encounter-triage-esi')?.textContent).toContain('TRIAGE.ESI_OPTION_2');
    expect(el(fixture, 'encounter-triage-complaint')?.textContent).toContain('Douleur thoracique');
    expect(el(fixture, 'encounter-triage-time')?.textContent?.trim()).not.toBe('—');
    expect(el(fixture, 'encounter-triage-none')).toBeNull();
  });

  it('says so when the visit has not been triaged', () => {
    const fixture = render(
      { ...triaged, esiScore: null, triageTimestamp: null, status: 'ARRIVED' },
      ['ROLE_DOCTOR'],
    );
    expect(el(fixture, 'encounter-triage-none')).not.toBeNull();
    expect(el(fixture, 'encounter-triage-esi')).toBeNull();
  });

  it('reads the vital signs taken during the visit, newest first, with who recorded them', () => {
    vitals.list.and.returnValue(
      of([reading('v1', '2026-12-12T08:18:00', 118), reading('v2', '2026-12-12T09:40:00', 96)]),
    );
    const fixture = render(triaged, ['ROLE_DOCTOR']);
    expect(vitals.list).toHaveBeenCalledWith('p1', {
      from: '2026-12-12T08:00:00',
      to: undefined,
      size: 50,
    });
    const rows = fixture.nativeElement.querySelectorAll('[data-testid="encounter-vitals"] li');
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('96');
    expect(rows[1].textContent).toContain('118');
    expect(rows[1].textContent).toContain('150/95 mmHg');
    expect(rows[1].textContent).toContain('R97.ENCOUNTER.RECORDED_BY');
  });

  it('bounds a closed visit by its checkout and says how many readings are not shown', () => {
    vitals.list.and.returnValue(
      of(Array.from({ length: 7 }, (_, i) => reading(`v${i}`, `2026-12-12T1${i}:00:00`, 80 + i))),
    );
    const fixture = render(
      { ...triaged, status: 'COMPLETED', checkoutTimestamp: '2026-12-12T18:00:00' },
      ['ROLE_NURSE'],
    );
    expect(vitals.list.calls.mostRecent().args[1]?.to).toBe('2026-12-12T18:00:00');
    expect(
      fixture.nativeElement.querySelectorAll('[data-testid="encounter-vitals"] li').length,
    ).toBe(EncounterTriageSummaryComponent.SHOWN);
    expect(el(fixture, 'encounter-vitals-more')).not.toBeNull();
  });

  it('bounds a visit closed with no checkout by its last write, and reads nothing without either', () => {
    render(
      {
        ...triaged,
        status: 'LEFT_WITHOUT_BEING_SEEN',
        checkoutTimestamp: null,
        updatedAt: '2026-12-12T09:30:00',
      } as EncounterResponse,
      ['ROLE_DOCTOR'],
    );
    expect(vitals.list.calls.mostRecent().args[1]?.to).toBe('2026-12-12T09:30:00');
    vitals.list.calls.reset();
    TestBed.resetTestingModule();
    const fixture = render(
      {
        ...triaged,
        status: 'CANCELLED',
        checkoutTimestamp: null,
        updatedAt: '',
      } as EncounterResponse,
      ['ROLE_DOCTOR'],
    );
    expect(vitals.list).not.toHaveBeenCalled();
    expect(el(fixture, 'encounter-vitals-none')).not.toBeNull();
  });

  it('says the vital signs could not be read instead of showing none', () => {
    vitals.list.and.returnValue(throwError(() => new Error('down')));
    const fixture = render(triaged, ['ROLE_DOCTOR']);
    expect(fixture.nativeElement.querySelector('[role="alert"]')).not.toBeNull();
    expect(el(fixture, 'encounter-vitals-none')).toBeNull();
  });

  it('never sends a role the vitals read refuses into it', () => {
    const fixture = render(triaged, ['ROLE_HOSPITAL_ADMIN']);
    expect(vitals.list).not.toHaveBeenCalled();
    expect(el(fixture, 'encounter-vitals')).toBeNull();
    expect(el(fixture, 'encounter-order-links')).toBeNull();
  });

  it('opens each order form on this visit and this patient', () => {
    const fixture = render(triaged, ['ROLE_DOCTOR']);
    for (const [testId, path] of [
      ['encounter-order-prescription', '/prescriptions'],
      ['encounter-order-lab', '/lab'],
      ['encounter-order-imaging', '/imaging'],
    ]) {
      const href = el(fixture, testId)?.getAttribute('href') ?? '';
      expect(href.startsWith(path + '?'))
        .withContext(testId)
        .toBeTrue();
      const query = new URLSearchParams(href.split('?')[1]);
      expect(query.get('new')).toBe('1');
      expect(query.get('patientId')).toBe('p1');
      expect(query.get('encounterId')).toBe('e1');
      expect(query.get('hospitalId')).toBe('h1');
    }
  });

  it('offers only the orders the role may place', () => {
    // A midwife prescribes and orders imaging; the lab order is the doctor's and the nurse's.
    const fixture = render(triaged, ['ROLE_MIDWIFE']);
    expect(el(fixture, 'encounter-order-prescription')).not.toBeNull();
    expect(el(fixture, 'encounter-order-imaging')).not.toBeNull();
    expect(el(fixture, 'encounter-order-lab')).toBeNull();
  });

  it('offers no order on a closed visit', () => {
    const fixture = render({ ...triaged, status: 'COMPLETED' }, ['ROLE_DOCTOR']);
    expect(el(fixture, 'encounter-order-links')).toBeNull();
  });
});
