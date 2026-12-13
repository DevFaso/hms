import { formatLabNumber } from '../shared/lab-value.pipe';
import { formatDate } from '@angular/common';
import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import { LabReleaseWorklistComponent } from './lab-release-worklist';
import { LabResultResponse } from '../../services/lab.service';
import { RoleContextService } from '../../core/role-context.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { ToastService } from '../../core/toast.service';
import { AuthService } from '../../auth/auth.service';
import { expectEmptySubmitRefusal } from '../../testing/form-refusal-behaviour';
import { expectReadableSeparator } from '../../testing/readable-separators';
import { RoleContextStub, roleContextStub } from '../../testing/role-context.stub';

/**
 * The release worklist (B14).
 *
 * Wave 1 made release a human act and gave it an endpoint; the portal called
 * nothing, so a result waiting for release was invisible on the web. These
 * specs pin the queue, who may act on it, and the two states a clinical
 * action must never blur: a release that happened and one that did not.
 */
describe('LabReleaseWorklistComponent', () => {
  let fixture: ComponentFixture<LabReleaseWorklistComponent>;
  let component: LabReleaseWorklistComponent;
  let httpMock: HttpTestingController;
  let toast: jasmine.SpyObj<ToastService>;
  let scope: RoleContextStub;
  let canWrite: jasmine.Spy;
  let refreshCapabilities: jasmine.Spy;

  function result(overrides: Partial<LabResultResponse> = {}): LabResultResponse {
    return {
      id: 'result-1',
      labOrderId: 'order-1',
      labOrderCode: 'LAB-001',
      patientId: 'patient-1',
      patientFullName: 'John Doe',
      patientEmail: 'john@example.com',
      hospitalName: 'General Hospital',
      labTestName: 'Haemoglobin',
      resultValue: '9.1',
      resultUnit: 'g/dL',
      resultDate: '2026-09-20T08:00:00',
      notes: '',
      referenceRanges: [],
      severityFlag: 'LOW',
      acknowledged: false,
      acknowledgedAt: null,
      acknowledgedBy: null,
      released: false,
      releasedAt: null,
      releasedByFullName: null,
      signedAt: null,
      signedBy: null,
      signatureValue: null,
      signatureNotes: null,
      createdAt: '2026-09-20T08:00:00',
      updatedAt: '2026-09-20T08:00:00',
      ...overrides,
    } as LabResultResponse;
  }

  function setup(roles: string[], superAdmin = false, userId: string | null = null): void {
    scope = roleContextStub({ superAdmin, hospitalId: 'h-1', roles });
    canWrite = jasmine.createSpy('canWrite').and.returnValue(true);
    refreshCapabilities = jasmine.createSpy('refresh');
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);

    TestBed.configureTestingModule({
      imports: [LabReleaseWorklistComponent, TranslateModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: RoleContextService, useValue: scope },
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite, refresh: refreshCapabilities },
        },
        { provide: ToastService, useValue: toast },
        { provide: AuthService, useValue: { getUserId: () => userId } },
      ],
    });

    fixture = TestBed.createComponent(LabReleaseWorklistComponent);
    component = fixture.componentInstance;
    httpMock = TestBed.inject(HttpTestingController);
  }

  /** Answer the worklist fetch. Asserts the endpoint and its paging params. */
  function flushWorklist(rows: LabResultResponse[], totalElements = rows.length): void {
    const req = httpMock.expectOne(
      (r) => r.url === '/lab-results/pending-release' && r.method === 'GET',
    );
    expect(req.request.params.get('page')).toBe(String(component.pageIndex()));
    expect(req.request.params.get('size')).toBe(String(component.pageSize));
    req.flush({
      success: true,
      data: {
        content: rows,
        totalElements,
        totalPages: Math.max(1, Math.ceil(totalElements / component.pageSize)),
        number: component.pageIndex(),
      },
    });
    fixture.detectChanges();
  }

  function host(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  afterEach(() => httpMock.verify());

  it('lists what is waiting, and offers release to a role that may release', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result()]);

    expect(component.rows().length).toBe(1);
    expect(component.totalAwaiting()).toBe(1);

    const row = host().querySelector('[data-testid="release-row-result-1"]');
    expect(row?.textContent).toContain('John Doe');
    expect(row?.textContent).toContain('Haemoglobin');
    // QA D1002: the value in the reader's number format, a space, then the unit.
    expect(row?.textContent).toContain(formatLabNumber('9.1') + ' g/dL');
    expect(row?.textContent).toContain('g/dL');
    expect(host().querySelector('[data-testid="release-action-result-1"]')).not.toBeNull();
  });

  it('keeps the queue readable and hides release when the server refuses clinical writes', () => {
    setup(['ROLE_SUPER_ADMIN'], true);
    canWrite.and.returnValue(false);
    fixture.detectChanges();
    flushWorklist([result()]);
    expect(host().querySelector('[data-testid="release-read-only"]')).not.toBeNull();
    expect(host().querySelector('[data-testid="release-action-result-1"]')).toBeNull();
    component.askRelease(result());
    expect(component.releaseTarget()).toBeNull();
  });

  it('re-asks for the write capabilities when the page opens and on Refresh', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result()]);
    expect(refreshCapabilities).toHaveBeenCalledTimes(1);
    component.refresh();
    expect(refreshCapabilities).toHaveBeenCalledTimes(2);
    flushWorklist([result()]);
  });

  it('shows a qualitative test expected result in the release confirmation', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      LAB_TEST_CONFIG: { EXPECTED_RESULT_SHORT: 'Expected: {{value}}' },
    });
    translate.use('en');
    fixture.detectChanges();
    const target = { ...result(), expectedResult: 'Negative' };
    flushWorklist([target]);
    component.askRelease(target);
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="release-expected-result"]')?.textContent).toContain(
      'Negative',
    );
  });

  it('closes the release dialog and refuses submission when access changes', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    const allowed = signal(true);
    canWrite.and.callFake(() => allowed());
    fixture.detectChanges();
    flushWorklist([result()]);
    component.askRelease(result());
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="release-confirm-modal"]')).not.toBeNull();
    allowed.set(false);
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="release-confirm-modal"]')).toBeNull();
    component.confirmRelease();
    httpMock.expectNone('/lab-results/result-1/release');
  });

  /**
   * QA D1016: the worklist row read "TDR paludisme … Négatif Normal" and the
   * dialog "Valider TDR paludisme = Négatif ?" for a correction of a result
   * already validated as Positif. The row is marked and the dialog says the
   * value replaces a validated one; a first result is neither.
   */
  it('QA D1016: a correction is marked on its row and the confirmation says it replaces a validated value', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    const correction = result({ id: 'result-2', supersedesResultId: 'result-0' } as never);
    flushWorklist([result(), correction]);

    const first = host().querySelector('[data-testid="release-row-result-1"]');
    const second = host().querySelector('[data-testid="release-row-result-2"]');
    expect(first?.querySelector('[data-testid="lab-correction-badge"]')).toBeNull();
    expect(second?.querySelector('[data-testid="lab-correction-badge"]')).not.toBeNull();

    component.askRelease(correction);
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="release-correction-note"]')?.textContent).toContain(
      'LAB_RELEASE.CONFIRM_CORRECTION',
    );
    component.cancelRelease();
    fixture.detectChanges();
    component.askRelease(result());
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="release-correction-note"]')).toBeNull();
  });

  it('shows the result date and when the row actually landed as two columns', () => {
    // An analyzer's OBX-14 can be hours before the ORU reaches us, and a
    // hand-entered result can be backdated: calling the result date an
    // arrival time misstates how long the row has been waiting.
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([
      result({ resultDate: '2026-09-20T08:00:00', createdAt: '2026-09-20T14:30:00' }),
    ]);

    const cells = Array.from(
      host().querySelectorAll('[data-testid="release-row-result-1"] td'),
    ).map((c) => c.textContent ?? '');
    // QA D731: both are zone-less UTC server times, shown in the reader's zone.
    const shown = (iso: string) =>
      `${formatDate(`${iso}Z`, 'mediumDate', 'en-US', '+0000')}, ${formatDate(`${iso}Z`, 'shortTime', 'en-US', '+0000')}`;
    expect(cells.some((t) => t.includes(shown('2026-09-20T08:00:00')))).toBeTrue();
    expect(cells.some((t) => t.includes(shown('2026-09-20T14:30:00')))).toBeTrue();
  });

  it("tells an analyzer's preliminary from its final, and both from a typed result", () => {
    // Every row here is unreleased, so `released` cannot tell them apart; the
    // HL7 message id and OBX-11 can.
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([
      result({ id: 'prelim', sourceMessageControlId: 'MSG-1', observationResultStatus: 'P' }),
      result({ id: 'final', sourceMessageControlId: 'MSG-2', observationResultStatus: 'F' }),
      result({ id: 'odd', sourceMessageControlId: 'MSG-3', observationResultStatus: 'x' }),
      result({ id: 'typed' }),
    ]);

    expect(host().querySelector('[data-testid="release-source-instrument-prelim"]')).not.toBeNull();
    expect(host().querySelector('[data-testid="release-source-manual-typed"]')).not.toBeNull();
    expect(host().querySelector('[data-testid="release-source-instrument-typed"]')).toBeNull();
    expect(host().querySelector('[data-testid="release-row-prelim"]')?.textContent).toContain(
      'MSG-1',
    );
    expect(host().querySelector('[data-testid="release-status-prelim"]')?.textContent?.trim()).toBe(
      'LAB_RELEASE.STATUS_PRELIMINARY',
    );
    expect(host().querySelector('[data-testid="release-status-final"]')?.textContent?.trim()).toBe(
      'LAB_RELEASE.STATUS_FINAL',
    );
    // A code the screen does not name is shown as a code, not guessed at.
    expect(component.resultStatusKey(result({ observationResultStatus: 'x' }))).toBe(
      'LAB_RELEASE.STATUS_OTHER',
    );
    // A typed row has no analyzer status to show.
    expect(host().querySelector('[data-testid="release-status-typed"]')).toBeNull();
  });

  it('withholds the release control from a role the release endpoint refuses', () => {
    // A technician and a quality manager are on the worklist's @PreAuthorize
    // but not on LabResultAuthority.RELEASE_ROLES: they read the queue and
    // cannot sign anything off. A control that 403s is worse than none.
    setup(['ROLE_LAB_TECHNICIAN']);
    fixture.detectChanges();
    flushWorklist([result()]);

    expect(component.canReleaseResult(result())).toBeFalse();
    expect(host().querySelector('[data-testid="release-action-result-1"]')).toBeNull();
    expect(host().querySelector('[data-testid="release-none-result-1"]')).not.toBeNull();
    // And not the other refusal: this result is not released elsewhere, the
    // reader simply may not release it.
    expect(host().querySelector('[data-testid="release-elsewhere-result-1"]')).toBeNull();
  });

  it('names the other laboratory rather than the role when the row is theirs (B1)', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result({ performingHospitalId: 'lab-b' })]);

    expect(component.releaseBelongsElsewhere(component.rows()[0])).toBeTrue();
    expect(host().querySelector('[data-testid="release-action-result-1"]')).toBeNull();
    expect(host().querySelector('[data-testid="release-elsewhere-result-1"]')).not.toBeNull();
  });

  it('re-reads the release authority after a hospital-scope change', () => {
    // The role snapshot defect: a authority captured at construction answers
    // for the hospital the user has left. The stub reads `state` live, as the
    // real RoleContextService does.
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result()]);

    expect(component.canReleaseResult(result())).toBeTrue();

    scope.set({ roles: ['ROLE_LAB_TECHNICIAN'] });

    expect(component.canReleaseResult(result())).toBeFalse();
  });

  it('renders an empty state when nothing is waiting', () => {
    setup(['ROLE_LAB_MANAGER']);
    fixture.detectChanges();
    flushWorklist([]);

    expect(host().querySelector('[data-testid="release-empty"]')).not.toBeNull();
    expect(component.error()).toBeNull();
  });

  it('renders an error state rather than an empty queue when the read fails', () => {
    setup(['ROLE_LAB_MANAGER']);
    fixture.detectChanges();
    const req = httpMock.expectOne(
      (r) => r.url === '/lab-results/pending-release' && r.method === 'GET',
    );
    req.flush('boom', { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();

    expect(component.error()).not.toBeNull();
    expect(host().querySelector('[data-testid="release-error"]')).not.toBeNull();
    // The distinction that matters: an outage must not read as "nothing to do".
    expect(host().querySelector('[data-testid="release-empty"]')).toBeNull();
  });

  it('confirms before releasing, and only then calls the endpoint', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result()]);

    component.askRelease(result());
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="release-confirm-modal"]')).not.toBeNull();
    // Opening the dialog is not the act: nothing has been sent yet.
    httpMock.expectNone((r) => r.method === 'POST');

    component.confirmRelease();
    const release = httpMock.expectOne(
      (r) => r.url === '/lab-results/result-1/release' && r.method === 'POST',
    );
    release.flush({ ...result(), released: true });
    flushWorklist([]);

    expect(component.rows().length).toBe(0);
    expect(toast.success).toHaveBeenCalled();
    expect(host().querySelector('[data-testid="release-just-released"]')).not.toBeNull();
  });

  it('D58: says so when the reader entered the result, and sends it as a self-release', () => {
    setup(['ROLE_LAB_SCIENTIST'], false, 'user-1');
    fixture.detectChanges();
    const mine = result({ enteredByUserId: 'user-1' });
    flushWorklist([mine]);

    component.askRelease(mine);
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="self-release-note"]')).not.toBeNull();
    expect(host().querySelector('[data-testid="release-confirm-submit"]')?.textContent).toContain(
      'LAB_RELEASE.SELF_RELEASE_CONFIRM',
    );

    component.confirmRelease();
    const release = httpMock.expectOne(
      (r) => r.url === '/lab-results/result-1/release' && r.method === 'POST',
    );
    expect(release.request.params.get('selfRelease')).toBe('true');
    release.flush({ ...mine, released: true, selfReleased: true });
    flushWorklist([]);
    expect(toast.success).toHaveBeenCalled();
  });

  it("D58: a colleague's result is released without the self-release flag", () => {
    setup(['ROLE_LAB_SCIENTIST'], false, 'user-1');
    fixture.detectChanges();
    const theirs = result({ enteredByUserId: 'user-2' });
    flushWorklist([theirs]);

    component.askRelease(theirs);
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="self-release-note"]')).toBeNull();

    component.confirmRelease();
    const release = httpMock.expectOne(
      (r) => r.url === '/lab-results/result-1/release' && r.method === 'POST',
    );
    expect(release.request.params.has('selfRelease')).toBeFalse();
    release.flush({ ...theirs, released: true });
    flushWorklist([]);
  });

  it('D58: when the API answers 409 the dialog stays and asks for an explicit self-release', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result()]);

    component.askRelease(result());
    component.confirmRelease();
    httpMock
      .expectOne((r) => r.url === '/lab-results/result-1/release' && r.method === 'POST')
      .flush({ message: 'self-release' }, { status: 409, statusText: 'Conflict' });
    fixture.detectChanges();

    expect(component.releaseTarget()).not.toBeNull();
    expect(host().querySelector('[data-testid="self-release-note"]')).not.toBeNull();
    expect(toast.error).not.toHaveBeenCalled();

    component.confirmRelease();
    const retry = httpMock.expectOne(
      (r) => r.url === '/lab-results/result-1/release' && r.method === 'POST',
    );
    expect(retry.request.params.get('selfRelease')).toBe('true');
    retry.flush({ ...result(), released: true, selfReleased: true });
    flushWorklist([]);
  });

  it('keeps a row whose release failed, and says why', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result()]);

    component.askRelease(result());
    component.confirmRelease();
    const release = httpMock.expectOne(
      (r) => r.url === '/lab-results/result-1/release' && r.method === 'POST',
    );
    release.flush(
      { message: 'This result is released by the performing laboratory.' },
      { status: 400, statusText: 'Bad Request' },
    );
    fixture.detectChanges();

    // No re-read, no optimistic removal: the result is not released, so the
    // row it is on must still be there to try again.
    expect(component.rows().length).toBe(1);
    expect(component.releasingId()).toBeNull();
    // The localized key, not the backend's English sentence — the refusals
    // this endpoint produces are hard-coded English and one is a raw message
    // key, neither of which belongs in a French modal.
    expect(component.releaseError()).toBe('LAB_RELEASE.RELEASE_ERROR');
    expect(host().querySelector('[data-testid="release-confirm-error"]')).not.toBeNull();
    expect(toast.error).toHaveBeenCalled();
    expect(component.justReleased()).toBeNull();
  });

  it('drops the last release banner when the reader asks for a fresh look', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result()]);

    component.askRelease(result());
    component.confirmRelease();
    httpMock
      .expectOne((r) => r.url === '/lab-results/result-1/release' && r.method === 'POST')
      .flush({ ...result(), released: true });
    flushWorklist([]);
    expect(component.justReleased()).not.toBeNull();

    // A refresh is a new look at the queue; a green "X released" left sitting
    // above it claims something just happened.
    component.refresh();
    flushWorklist([]);

    expect(component.justReleased()).toBeNull();
    expect(host().querySelector('[data-testid="release-just-released"]')).toBeNull();
  });

  it('does not let a read started before the release resurrect the released row', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result()]);

    // A refresh is in flight — its snapshot still holds the row — when the
    // release succeeds and triggers its own read. Believing whichever answer
    // arrives last put the released row back, with a live Release button.
    component.load();
    const stale = httpMock.expectOne(
      (r) => r.url === '/lab-results/pending-release' && r.method === 'GET',
    );

    component.askRelease(result());
    component.confirmRelease();
    httpMock
      .expectOne((r) => r.url === '/lab-results/result-1/release' && r.method === 'POST')
      .flush({ ...result(), released: true });
    flushWorklist([]);

    expect(stale.cancelled).toBeTrue();
    expect(component.rows().length).toBe(0);
  });

  it('serves a super-admin, whom the backend expands into the laboratory', () => {
    // RoleExpansion.SUPER_ADMIN_INHERITS grants ROLE_LAB_SCIENTIST, so the
    // worklist @PreAuthorize passes although it never names SUPER_ADMIN —
    // and SUPER_ADMIN is in RELEASE_ROLES, the one role that may always
    // release. Locking it out of its own queue was the first draft's bug.
    setup(['ROLE_SUPER_ADMIN'], true);
    fixture.detectChanges();
    flushWorklist([result({ performingHospitalId: 'lab-b' })]);

    expect(component.canReleaseResult(component.rows()[0])).toBeTrue();
  });

  it('labels a row no range in its unit could grade "not graded: units differ", not "not flagged"', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result({ severityFlag: 'UNSPECIFIED', unitMismatch: true })]);
    fixture.detectChanges();

    expect(component.severityKey(component.rows()[0])).toBe('UNIT_MISMATCH');
    const row = host().querySelector('[data-testid="release-row-result-1"]');
    expect(row?.textContent).toContain('LAB_RELEASE.FLAG_UNIT_MISMATCH');
    expect(row?.querySelector('.flag-unit_mismatch')).not.toBeNull();
  });

  it('QA D1394: labels a row whose limit settles no grade, not "not flagged"', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result({ severityFlag: 'UNSPECIFIED', gradeUnknown: true })]);
    fixture.detectChanges();

    expect(component.severityKey(component.rows()[0])).toBe('GRADE_UNKNOWN');
    const row = host().querySelector('[data-testid="release-row-result-1"]');
    expect(row?.textContent).toContain('LAB_RELEASE.FLAG_GRADE_UNKNOWN');
  });

  it('keeps the graded flag for a row in its range unit', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result({ severityFlag: 'HIGH', unitMismatch: false })]);

    expect(component.severityKey(component.rows()[0])).toBe('HIGH');
  });

  it('labels a CRITICAL result "critical", not "not flagged" (QA D212)', () => {
    setup(['ROLE_LAB_SCIENTIST']);
    fixture.detectChanges();
    flushWorklist([result({ severityFlag: 'CRITICAL', unitMismatch: false })]);
    fixture.detectChanges();

    expect(component.severityKey(component.rows()[0])).toBe('CRITICAL');
    const row = host().querySelector('[data-testid="release-row-result-1"]');
    expect(row?.textContent).toContain('LAB_RELEASE.FLAG_CRITICAL');
    expect(row?.querySelector('.flag-critical')).not.toBeNull();
  });

  it('QA D969: labels a positive qualitative answer (ABNORMAL) "abnormal", as /lab-results does', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    flushWorklist([result({ severityFlag: 'ABNORMAL', unitMismatch: false })]);
    fixture.detectChanges();

    expect(component.severityKey(component.rows()[0])).toBe('ABNORMAL');
    const row = host().querySelector('[data-testid="release-row-result-1"]');
    expect(row?.textContent).toContain('LAB_RELEASE.FLAG_ABNORMAL');
    expect(row?.textContent).not.toContain('LAB_RELEASE.FLAG_UNSPECIFIED');
    expect(row?.querySelector('.flag-abnormal')).not.toBeNull();
  });

  it('QA D963: badges a STAT result on the queue', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    flushWorklist([result({ orderPriority: 'STAT' })]);
    fixture.detectChanges();

    expect(host().querySelector('[data-testid="release-priority-result-1"]')).not.toBeNull();
    const code = host().querySelector('.order-code')!;
    const badges = code.parentElement!.querySelectorAll('.priority-badge');
    expectReadableSeparator(badges.item(badges.length - 1), code);
    expect(code.textContent).toContain('LAB-001');
  });

  it('flags a critical result on the queue', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    flushWorklist([result({ criticalNotifiedAt: '2026-09-20T08:05:00' })]);

    expect(component.isCritical(component.rows()[0])).toBeTrue();
    expect(host().querySelector('[data-testid="release-critical-tag"]')).not.toBeNull();
  });
  // ── r63 D2305 / D2304: what a release documents ──

  it('r63 D2305: marks an unreleased CRITICAL row critical and lists it first', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    flushWorklist([
      result({ id: 'normal-1', severityFlag: 'NORMAL' }),
      result({ id: 'critical-1', severityFlag: 'CRITICAL' }),
    ]);

    expect(component.rows().map((r) => r.id)).toEqual(['critical-1', 'normal-1']);
    expect(component.isCritical(component.rows()[0])).toBeTrue();
  });

  it('r63 D2305: a critical release needs who was told, when and the read-back, and sends them', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    const critical = result({ severityFlag: 'CRITICAL', resultValue: '6.9', resultUnit: 'mmol/L' });
    flushWorklist([critical]);

    component.askRelease(critical);
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="release-critical-block"]')).not.toBeNull();
    expect(component.criticalCommunicationMissing(critical)).toBeTrue();
    component.confirmRelease();
    httpMock.expectNone((r) => r.method === 'POST');

    component.criticalTo.set('Dr Ouedraogo');
    component.criticalReadBack.set('K 6,9');
    fixture.detectChanges();
    expect(component.criticalCommunicationMissing(critical)).toBeFalse();
    component.confirmRelease();
    const release = httpMock.expectOne(
      (r) => r.url === '/lab-results/result-1/release' && r.method === 'POST',
    );
    expect(release.request.body).toEqual(
      jasmine.objectContaining({
        criticalCommunicatedTo: 'Dr Ouedraogo',
        criticalReadBack: 'K 6,9',
      }),
    );
    expect(release.request.body.criticalCommunicatedAt).toBeTruthy();
    release.flush({ ...critical, released: true });
    flushWorklist([]);
  });

  it('QA D1124: a critical release with the call left blank is refused field by field, never sent', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    const critical = result({ severityFlag: 'CRITICAL' });
    flushWorklist([critical]);
    component.askRelease(critical);
    component.criticalAt = '';
    fixture.detectChanges();

    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="release-confirm-submit"]',
    });
    expect(marked).toEqual(
      jasmine.arrayContaining(['release-critical-to', 'release-critical-read-back']),
    );
    httpMock.expectNone((r) => r.method === 'POST');
  });

  it('r63 D2304: a release held by a rejected QC run asks for the reason and resends with it', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    flushWorklist([result()]);

    component.askRelease(result());
    component.confirmRelease();
    httpMock
      .expectOne((r) => r.url === '/lab-results/result-1/release' && r.method === 'POST')
      .flush(
        { message: 'QC rejected', field: 'qcOverrideReason' },
        { status: 400, statusText: 'Bad Request' },
      );
    fixture.detectChanges();

    expect(component.releaseTarget()).not.toBeNull();
    expect(host().querySelector('[data-testid="release-qc-override"]')).not.toBeNull();
    expect(component.qcOverrideMissing()).toBeTrue();

    component.qcOverrideReason.set('Rerun on the backup analyser, in control');
    component.confirmRelease();
    const retry = httpMock.expectOne(
      (r) => r.url === '/lab-results/result-1/release' && r.method === 'POST',
    );
    expect(retry.request.body.qcOverrideReason).toBe('Rerun on the backup analyser, in control');
    retry.flush({ ...result(), released: true });
    flushWorklist([]);
  });

  it('r63: the critical block fits a phone screen without a sideways scroll', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    const critical = result({ severityFlag: 'CRITICAL' });
    flushWorklist([critical]);
    component.askRelease(critical);
    fixture.detectChanges();
    const block = host().querySelector<HTMLElement>('[data-testid="release-critical-block"]')!;
    block.style.width = '340px';
    expect(block.scrollWidth).toBeLessThanOrEqual(block.clientWidth + 1);
  });

  const heldByQc = {
    runId: 'run-1',
    qcLevel: 'HIGH_CONTROL',
    recordedAt: '2026-11-19T07:30:00',
    recordedBy: 'Tech Ouedraogo',
    sdFlag: '3SD',
  };

  it('r65 D2613: a QC hold is on the row and in the dialog, with the reason field, before any release is tried', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    const held = result({ qcHold: heldByQc });
    flushWorklist([held]);

    expect(host().querySelector('[data-testid="release-qc-hold-result-1"]')).not.toBeNull();

    component.askRelease(held);
    fixture.detectChanges();
    // Up front: the banner naming the run and the reason field, no 400 needed.
    const banner = host().querySelector('[data-testid="release-qc-hold-banner"]');
    expect(banner).not.toBeNull();
    expect(host().querySelector('[data-testid="release-qc-override-reason"]')).not.toBeNull();
    // It fits a phone screen without a sideways scroll.
    const block = host().querySelector<HTMLElement>('[data-testid="release-qc-override"]')!;
    block.style.width = '340px';
    expect(block.scrollWidth).toBeLessThanOrEqual(block.clientWidth + 1);
    expect(component.qcOverrideMissing()).toBeTrue();
    component.confirmRelease();
    httpMock.expectNone((r) => r.method === 'POST');

    component.qcOverrideReason.set('Rerun on the backup analyser, in control');
    component.confirmRelease();
    const release = httpMock.expectOne(
      (r) => r.url === '/lab-results/result-1/release' && r.method === 'POST',
    );
    expect(release.request.body.qcOverrideReason).toBe('Rerun on the backup analyser, in control');
    release.flush({ ...held, released: true });
    flushWorklist([]);
  });

  it('r65 D2613: a row nothing holds opens without the QC block', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    flushWorklist([result()]);
    component.askRelease(result());
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="release-qc-override"]')).toBeNull();
    expect(component.qcOverrideMissing()).toBeFalse();
  });

  it('r65 D2614: the critical block names the file number, age, sex and prescriber', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    fixture.detectChanges();
    const years = new Date().getFullYear() - 1990;
    const critical = result({
      severityFlag: 'CRITICAL',
      patientFullName: 'Awa TestDiallo',
      patientMrn: 'CMT1486',
      patientDateOfBirth: '1990-01-01',
      patientGender: 'FEMALE',
      orderedByName: 'Test Médecin 5',
    });
    flushWorklist([critical]);
    expect(
      host().querySelector('[data-testid="release-identity-result-1"]')?.textContent,
    ).toContain('CMT1486');

    component.askRelease(critical);
    fixture.detectChanges();
    const identity = host().querySelector('[data-testid="release-critical-identity"]')!;
    expect(identity.textContent).toContain('Awa TestDiallo');
    expect(identity.textContent).toContain('CMT1486');
    expect(component.patientAge(critical)).toEqual({ key: 'LAB_RELEASE.AGE_YEARS', n: years });
    expect(host().querySelector('[data-testid="release-critical-orderer"]')).not.toBeNull();
  });

  it('r65 D2614: an infant is aged in months, and an unknown birth date gives no age', () => {
    setup(['ROLE_LAB_DIRECTOR']);
    const dob = new Date();
    dob.setMonth(dob.getMonth() - 5);
    const iso = `${dob.getFullYear()}-${String(dob.getMonth() + 1).padStart(2, '0')}-${String(dob.getDate()).padStart(2, '0')}`;
    expect(component.patientAge(result({ patientDateOfBirth: iso }))).toEqual({
      key: 'LAB_RELEASE.AGE_MONTHS',
      n: 5,
    });
    expect(component.patientAge(result({ patientDateOfBirth: null }))).toBeNull();
  });
});
