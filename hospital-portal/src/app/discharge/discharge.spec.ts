import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { NEVER, throwError } from 'rxjs';
import { DischargeComponent } from './discharge';
import { EncounterResponse } from '../services/encounter.service';
import { DischargeSummary } from '../services/discharge.service';
import { currentLocale } from '../shared/i18n/app-locale';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('DischargeComponent — encounter picker label', () => {
  let component: DischargeComponent;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DischargeComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    }).compileComponents();
    component = TestBed.createComponent(DischargeComponent).componentInstance;
  });

  // #948 review: the label sliced the UTC string, so a 21:00 New York visit
  // on 24 October was listed as 2026-10-25. The stored time is built from
  // local Date constructors, so this holds in any workstation zone.
  // QA D1004 (round 18): the discharge-request dialog left focus on its opener.
  it('D1004: moves focus into the discharge-request dialog and gives it back on close', () => {
    const fixture = TestBed.createComponent(DischargeComponent);
    const opener = document.createElement('button');
    document.body.appendChild(opener);
    opener.focus();
    fixture.componentInstance.showRequestModal.set(true);
    fixture.detectChanges();
    const dialog = (fixture.nativeElement as HTMLElement).querySelector(
      '[role="dialog"]',
    ) as HTMLElement;
    expect(dialog).not.toBeNull();
    expect(dialog.contains(document.activeElement)).withContext('focus in the dialog').toBeTrue();
    fixture.componentInstance.closeRequest();
    fixture.detectChanges();
    expect(document.activeElement).withContext('focus back on the opener').toBe(opener);
    opener.remove();
  });

  it('QA D1160: "Annuler la demande" with no reason sends nothing and names the field', () => {
    const fixture = TestBed.createComponent(DischargeComponent);
    const cmp = fixture.componentInstance;
    fixture.detectChanges();
    Object.assign(cmp as unknown as Record<string, unknown>, {
      staffId: 'staff-a',
      hospitalId: 'h-1',
    });
    const http = TestBed.inject(HttpTestingController);
    cmp.openCancel({ id: 'a-1', patientName: 'Awa Kaboré' } as never);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('[data-testid="discharge-cancel-confirm"]')!.click();
    fixture.detectChanges();
    http.expectNone((r) => r.url.includes('/cancel'));
    expect(host.querySelector('#cancel-reason')?.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('label[for="cancel-reason"]')?.textContent).toContain('*');

    const reason = host.querySelector<HTMLTextAreaElement>('#cancel-reason')!;
    reason.value = 'Etat clinique changé';
    reason.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(cmp.cancelReason).toBe('Etat clinique changé');
    host.querySelector<HTMLButtonElement>('[data-testid="discharge-cancel-confirm"]')!.click();
    const req = http.expectOne((r) => r.url.includes('/discharge-approvals/a-1/cancel'));
    expect(req.request.params.get('reason')).toBe('Etat clinique changé');
  });

  it('labels an encounter with the hospital day of its stored time', () => {
    // r96 (PR1/T3): the stored UTC time, shown on the hospital's clock (UTC+0 by default).
    const stored = '2026-10-24T21:00:00';
    const label = component.encounterLabel({
      id: 'e1',
      encounterDate: stored,
      encounterType: 'OUTPATIENT',
      status: 'COMPLETED',
    } as EncounterResponse);
    // Changed in round 28 (QA D1309): the day in the reader's locale, then the
    // time; the type and status moved to the template as enum labels (they
    // were raw codes: "2026-10-24 — OUTPATIENT (COMPLETED)").
    expect(label).toBe(`${new Date(2026, 9, 24).toLocaleDateString(currentLocale())} · 21:00`);
  });

  it('labels an encounter with no date without a stray date', () => {
    const label = component.encounterLabel({
      id: 'e2',
      encounterType: 'INPATIENT',
      status: 'ARRIVED',
    } as EncounterResponse);
    // Changed in round 28 (QA D1309): no date, no stray separator at all.
    expect(label).toBe('');
  });

  // QA D903: reopening a summary rebuilds the picker chip from the row, so the
  // row's MRN must travel with it or the chip falls back to an empty line.
  it('keeps the summary MRN on the preselected patient when editing (QA D903)', () => {
    spyOn(component as never, 'requireStaffContext').and.returnValue(true as never);
    spyOn(component as never, 'loadEncountersFor');
    component.openEditSummary({
      id: 's1',
      patientId: 'pz',
      patientName: 'Fatimata Zongo',
      patientMrn: 'CHW5448',
      encounterId: 'e1',
      hospitalId: 'h1',
      hospitalName: 'H',
      dischargingProviderId: 'u1',
      dischargingProviderName: 'Dr',
      dischargeDate: '2026-10-26',
    } as DischargeSummary);
    expect(component.selectedPatient()?.mrn).toBe('CHW5448');
    expect(component.selectedPatient()?.firstName).toBe('Fatimata');
  });

  describe('QA R117 RT-K: a discharge day is never before the day the stay began', () => {
    const draft = {
      id: 's1',
      patientId: 'pz',
      patientName: 'Fatimata Zongo',
      encounterId: 'e1',
      hospitalId: 'h1',
      hospitalName: 'H',
      dischargingProviderId: 'u1',
      dischargingProviderName: 'Dr',
      dischargeDate: '2026-12-22',
      disposition: 'HOME',
      dischargeDiagnosis: 'Paludisme simple',
    } as DischargeSummary;
    const stay = { id: 'e1', encounterDate: '2026-12-20T14:30:00' } as EncounterResponse;

    function editing(target: DischargeComponent): {
      update: jasmine.Spy;
      toastError: jasmine.Spy;
    } {
      spyOn(target as never, 'requireStaffContext').and.returnValue(true as never);
      spyOn(target as never, 'loadEncountersFor');
      const inner = target as unknown as {
        dischargeService: { updateSummary: (...args: unknown[]) => unknown };
        toast: { error: (...args: unknown[]) => unknown };
        hospitalId: string | null;
      };
      inner.hospitalId = 'h1';
      const update = spyOn(inner.dischargeService, 'updateSummary').and.returnValue(NEVER);
      const toastError = spyOn(inner.toast, 'error');
      target.openEditSummary(draft);
      target.patientEncounters.set([stay]);
      return { update, toastError };
    }

    it('the earliest day is the day the chosen stay began; none until the visit is known', () => {
      expect(component.summaryStayStart()).toBeNull();
      editing(component);
      expect(component.summaryStayStart()).toBe('2026-12-20');
      component.patientEncounters.set([]);
      expect(component.summaryStayStart()).toBeNull();
    });

    it('a day before the admission is refused before anything is sent', () => {
      const { update, toastError } = editing(component);
      component.summaryForm.dischargeDate = '2026-12-19';
      component.submitSummary();
      expect(update).not.toHaveBeenCalled();
      expect(toastError).toHaveBeenCalledWith('DISCHARGE.DATE_BEFORE_STAY');
    });

    it('the admission day itself, and a later one, are sent', () => {
      const { update } = editing(component);
      component.summaryForm.dischargeDate = '2026-12-20';
      component.submitSummary();
      expect(update).toHaveBeenCalledTimes(1);
    });

    it('the date field is bounded by that day and says so under it', () => {
      const fixture = TestBed.createComponent(DischargeComponent);
      editing(fixture.componentInstance);
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      expect(host.querySelector('#summary-date')?.getAttribute('min')).toBe('2026-12-20');
      expect(host.querySelector('[data-testid="summary-stay-start"]')?.textContent).toContain(
        'DISCHARGE.STAY_STARTED_ON',
      );
    });

    it('a day the server refuses is marked on the date field with the server reason', () => {
      const fixture = TestBed.createComponent(DischargeComponent);
      const target = fixture.componentInstance;
      const { update } = editing(target);
      // The visit list has not loaded: the form knows no bound, and the server decides.
      target.patientEncounters.set([]);
      update.and.returnValue(
        throwError(() => ({
          status: 400,
          error: {
            message: 'Un séjour ne peut pas se terminer avant d’avoir commencé.',
            fieldErrors: {
              dischargeDate: 'Un séjour ne peut pas se terminer avant d’avoir commencé.',
            },
          },
        })),
      );
      fixture.detectChanges();
      target.summaryForm.dischargeDate = '2026-12-01';
      target.submitSummary();
      const field = (fixture.nativeElement as HTMLElement).querySelector('#summary-date');
      expect(field?.getAttribute('aria-invalid')).toBe('true');
    });
  });

  // QA D930: only the discharging provider may edit, finalize or delete a draft.
  it('offers the draft actions only on the signed-in doctor own summary (QA D930)', () => {
    const writable = component as unknown as {
      canEditSummaries: boolean;
      isSuperAdmin: boolean;
      staffId: string | null;
    };
    writable.canEditSummaries = true;
    writable.isSuperAdmin = false;
    writable.staffId = 'staff-a';
    const own = { id: 's1', dischargingProviderId: 'staff-a' } as DischargeSummary;
    const other = { id: 's2', dischargingProviderId: 'staff-b' } as DischargeSummary;
    expect(component.canWriteSummary(own)).toBeTrue();
    expect(component.canWriteSummary(other)).toBeFalse();
    // When the server says who may (review of #971), its answer wins: a
    // nurse-held draft the treating doctor may finish, a colleague's it may not.
    expect(
      component.canWriteSummary({ ...other, editableByCaller: true } as DischargeSummary),
    ).toBeTrue();
    expect(
      component.canWriteSummary({ ...own, editableByCaller: false } as DischargeSummary),
    ).toBeFalse();
    // Finalize stays the discharging provider's (the server's rule): the
    // treating doctor may edit a nurse-held draft, and finalizes it once her
    // edit has made her its provider.
    expect(
      component.canFinalizeSummary({ ...other, editableByCaller: true } as DischargeSummary),
    ).toBeFalse();
    expect(
      component.canFinalizeSummary({ ...own, editableByCaller: true } as DischargeSummary),
    ).toBeTrue();
  });

  it('offers Finalize on an own summary written under a record since moved (review of #1788)', () => {
    const writable = component as unknown as {
      canEditSummaries: boolean;
      staffId: string | null;
      auth: { getUserProfile: () => unknown };
    };
    writable.canEditSummaries = true;
    writable.staffId = 'staff-here';
    spyOn(writable.auth, 'getUserProfile').and.returnValue({
      staffId: 'staff-here',
      staffRecords: [
        { hospitalId: 'h1', staffId: 'staff-here' },
        { hospitalId: 'h2', staffId: 'staff-moved' },
      ],
    });
    const draft = { id: 's1', editableByCaller: true } as DischargeSummary;
    expect(
      component.canFinalizeSummary({ ...draft, dischargingProviderId: 'staff-moved' }),
    ).toBeTrue();
    expect(
      component.canFinalizeSummary({ ...draft, dischargingProviderId: 'staff-other' }),
    ).toBeFalse();
    // The server knows a record the session does not list; its answer wins either way.
    expect(
      component.canFinalizeSummary({
        ...draft,
        dischargingProviderId: 'staff-unlisted',
        writtenByCaller: true,
      }),
    ).toBeTrue();
    expect(
      component.canFinalizeSummary({
        ...draft,
        dischargingProviderId: 'staff-moved',
        writtenByCaller: false,
      }),
    ).toBeFalse();
  });

  it("a nurse's draft is taken over only under a staff record here (review of #1807)", () => {
    Object.assign(component as unknown as Record<string, unknown>, {
      staffId: null,
      assignmentId: null,
      hospitalId: 'h1',
      canEditSummaries: true,
    });
    component.openEditSummary({
      id: 's1',
      patientId: 'p1',
      encounterId: 'e1',
      hospitalId: 'h1',
      dischargingProviderId: 'nurse',
      assignmentId: 'asg-nurse',
      dischargeDate: '2026-12-01',
      editableByCaller: true,
      writtenByCaller: false,
    } as DischargeSummary);
    expect(component.showSummaryModal()).toBeFalse();
  });

  it('finalizes, edits and deletes an own summary with no staff record in the session (review of #1807)', () => {
    const fixture = TestBed.createComponent(DischargeComponent);
    const cmp = fixture.componentInstance;
    fixture.detectChanges();
    Object.assign(cmp as unknown as Record<string, unknown>, {
      staffId: null,
      assignmentId: null,
      hospitalId: 'h1',
      canEditSummaries: true,
    });
    const http = TestBed.inject(HttpTestingController);
    const own = {
      id: 's1',
      patientId: 'p1',
      encounterId: 'e1',
      hospitalId: 'h1',
      patientName: 'Awa Kaboré',
      dischargingProviderId: 'staff-moved',
      assignmentId: 'asg-1',
      dischargeDate: '2026-12-01',
      dischargeDiagnosis: 'Paludisme',
      editableByCaller: true,
      writtenByCaller: true,
    } as DischargeSummary;
    expect(cmp.canFinalizeSummary(own)).toBeTrue();

    cmp.openFinalize(own);
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="finalize-patient"]')
        ?.textContent,
    ).toContain(own.patientName);
    expect(cmp.showFinalizeModal()).toBeTrue();
    cmp.finalizeSignature = 'Dr Moi';
    cmp.submitFinalize();
    const finalize = http.expectOne((r) => r.url.endsWith('/discharge-summaries/s1/finalize'));
    expect(finalize.request.params.has('providerId')).toBeFalse();
    finalize.flush({ ...own, isFinalized: true });
    expect(cmp.showFinalizeModal()).toBeFalse();

    cmp.openEditSummary(own);
    expect(cmp.showSummaryModal()).toBeTrue();
    cmp.submitSummary();
    const update = http.expectOne(
      (r) => r.method === 'PUT' && r.url.endsWith('/discharge-summaries/s1'),
    );
    expect(update.request.body.dischargingProviderId).toBe('staff-moved');
    expect(update.request.body.assignmentId).toBe('asg-1');
    update.flush(own);

    cmp.openDelete(own);
    cmp.submitDelete();
    http
      .expectOne((r) => r.method === 'DELETE' && r.url.endsWith('/discharge-summaries/s1'))
      .flush(null);
    expect(cmp.showDeleteModal()).toBeFalse();
  });

  // QA D1065: a discharge was requested (200 PENDING) for a walk-in never admitted.
  describe('QA D1065: the request is for a patient with an open stay', () => {
    function pick(id: string): void {
      component.onRequestPatientPicked({ id, firstName: 'Odile', lastName: 'Yaméogo' } as never);
    }

    it('a never-admitted patient (204, no admission) cannot be sent', () => {
      const http = TestBed.inject(HttpTestingController);
      pick('p-walkin');
      expect(component.requestStay()).toBe('checking');
      expect(component.canSubmitRequest()).toBeFalse();
      http
        .expectOne((r) => r.url.endsWith('/admissions/patient/p-walkin/current'))
        .flush(null, {
          status: 204,
          statusText: 'No Content',
        });
      expect(component.requestStay()).toBe('not-admitted');
      expect(component.canSubmitRequest()).toBeFalse();
      spyOn(component as never, 'requireStaffContext').and.returnValue(true as never);
      component.submitRequest();
      expect(component.requestSubmitting()).toBeFalse();
      http.verify();
    });

    it('an admitted patient can be sent', () => {
      const http = TestBed.inject(HttpTestingController);
      pick('p-ward');
      http
        .expectOne((r) => r.url.endsWith('/admissions/patient/p-ward/current'))
        .flush({ id: 'adm-1', patientId: 'p-ward', status: 'ACTIVE' });
      expect(component.requestStay()).toBe('admitted');
      expect(component.canSubmitRequest()).toBeTrue();
    });

    it('a failed check leaves the decision to the server, and a late answer for another pick is dropped', () => {
      const http = TestBed.inject(HttpTestingController);
      pick('p-1');
      const first = http.expectOne((r) => r.url.endsWith('/admissions/patient/p-1/current'));
      pick('p-2');
      first.flush({ id: 'adm-1', patientId: 'p-1', status: 'ACTIVE' });
      expect(component.requestStay()).toBe('checking');
      http
        .expectOne((r) => r.url.endsWith('/admissions/patient/p-2/current'))
        .flush('boom', { status: 500, statusText: 'Server Error' });
      expect(component.requestStay()).toBe('unknown');
      expect(component.canSubmitRequest()).toBeTrue();
    });
  });

  it('QA R117-I-04: an approval asks to confirm the open urgent alerts, and sends the confirmation', async () => {
    const fixture = TestBed.createComponent(DischargeComponent);
    const cmp = fixture.componentInstance;
    fixture.detectChanges();
    spyOn(cmp as never, 'requireStaffContext').and.returnValue(true as never);
    const http = TestBed.inject(HttpTestingController);
    cmp.openDecision({ id: 'ap-1', patientName: 'Awa Kaboré' } as never, 'approve');
    fixture.detectChanges();
    http
      .expectOne((r) => r.url.endsWith('/discharge-approvals/ap-1/open-alerts'))
      .flush([{ key: 'al-1', label: null, message: 'TA 165/112', raisedAt: null }]);
    cmp.decisionDiagnosis = 'O14.9';
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const approve = host.querySelector<HTMLButtonElement>('.modal-actions .btn-primary')!;
    approve.click();
    http.expectNone((r) => r.url.endsWith('/approve'));

    host.querySelector<HTMLInputElement>('#discharge-confirm-alerts')!.click();
    fixture.detectChanges();
    approve.click();
    const sent = http.expectOne((r) => r.url.endsWith('/discharge-approvals/ap-1/approve'));
    expect(sent.request.body.confirmedOpenAlerts).toEqual(['al-1']);

    // Another alert was raised meanwhile: refused, listed, and asked again before the approval can be sent.
    sent.flush({ message: 'x' }, { status: 400, statusText: 'Bad Request' });
    fixture.detectChanges();
    http
      .expectOne((r) => r.url.endsWith('/discharge-approvals/ap-1/open-alerts'))
      .flush([
        { key: 'al-1', label: null, message: 'TA 165/112', raisedAt: null },
        { key: 'al-2', label: null, message: 'NEWS2 9', raisedAt: null },
      ]);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(host.querySelectorAll('[data-testid="discharge-open-alert"]').length).toBe(2);
    approve.click();
    http.expectNone((r) => r.url.endsWith('/approve'));
    host.querySelector<HTMLInputElement>('#discharge-confirm-alerts')!.click();
    fixture.detectChanges();
    approve.click();
    const again = http.expectOne((r) => r.url.endsWith('/discharge-approvals/ap-1/approve'));
    // Re-test of R117 (F4): the alert raised since the list was read is listed first.
    expect(again.request.body.confirmedOpenAlerts).toEqual(['al-2', 'al-1']);
  });
});
