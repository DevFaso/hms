import { WritableSignal, signal } from '@angular/core';
import { AuthService } from '../auth/auth.service';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of, throwError, EMPTY } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { provideRouter } from '@angular/router';

import { RoiComponent } from './roi';
import { RoiPage, RoiRequest, RoiService } from '../services/roi.service';
import { PatientService } from '../services/patient.service';
import { HospitalService } from '../services/hospital.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function request(overrides: Partial<RoiRequest> = {}): RoiRequest {
  return {
    id: 'r1',
    patientId: 'p1',
    patientName: 'Awa Traore',
    requesterType: 'THIRD_PARTY',
    requesterName: 'Cabinet Ouédraogo',
    purpose: 'Insurance claim',
    scopeDescription: 'Full record',
    status: 'PENDING',
    requestedOn: '2026-09-01',
    ...overrides,
  };
}

function page(rows: RoiRequest[]): RoiPage {
  return { content: rows, totalElements: rows.length, totalPages: 1, number: 0, size: 200 };
}

/**
 * Release of information (Tier 2 item 39b). Pins: the deny reason is
 * required before the button enables; an outage renders "unavailable",
 * never an empty queue; a global-view super-admin gets the pick-a-hospital
 * state with zero requests fired; and the switchMap race — a late response
 * from a previous scope or status must never overwrite the current view,
 * because a super-admin unpinning a hospital would otherwise see the old
 * hospital's PHI repopulate a cleared table.
 */
describe('RoiComponent', () => {
  let fixture: ComponentFixture<RoiComponent>;
  let component: RoiComponent;
  let roiService: jasmine.SpyObj<RoiService>;
  let toast: jasmine.SpyObj<ToastService>;
  // A signal, not a closure variable: the component reads the scope inside
  // a computed(), which only re-evaluates on a signal dependency change —
  // the mid-flight unpin test needs that invalidation to actually happen.
  let scopedHospitalId: WritableSignal<string | null>;
  let decisionRoles: boolean;
  /** QA D4270: when set, the roles this user holds (the mock then answers per role list). */
  let heldRoles: string[] | null;

  beforeEach(async () => {
    scopedHospitalId = signal<string | null>('h1');
    decisionRoles = true;
    heldRoles = null;
    roiService = jasmine.createSpyObj<RoiService>('RoiService', [
      'worklist',
      'create',
      'fulfil',
      'deny',
      'cancel',
      'patientRequests',
      'downloadCopy',
    ]);
    roiService.worklist.and.returnValue(of(page([request()])));
    roiService.create.and.returnValue(of(request()));
    roiService.fulfil.and.returnValue(of(request({ status: 'FULFILLED' })));
    roiService.deny.and.returnValue(of(request({ status: 'DENIED' })));

    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    const hospitalSpy = jasmine.createSpyObj('HospitalService', [
      'list',
      'getMyHospitalAsResponse',
    ]);
    hospitalSpy.list.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [RoiComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: RoiService, useValue: roiService },
        {
          provide: PatientService,
          useValue: { search: () => of([]), lookup: () => of([]), list: () => of([]) },
        },
        { provide: HospitalService, useValue: hospitalSpy },
        {
          provide: RoleContextService,
          useValue: {
            effectiveHospitalIdForRequest: () => scopedHospitalId(),
            hasHospitalScope: () => scopedHospitalId() != null,
            activeHospitalId: 'h1',
            isSuperAdmin: () => false,
            globalView: () => scopedHospitalId() === null,
            selectedHospitalId: () => scopedHospitalId(),
            permittedHospitalIds: ['h1'],
            hasAnyActiveRole: (roles: readonly string[]) =>
              heldRoles ? roles.some((role) => heldRoles?.includes(role)) : decisionRoles,
          },
        },
        { provide: AuthService, useValue: { getUserId: () => 'u-admin' } },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(RoiComponent);
    component = fixture.componentInstance;
  });

  it('keeps the request queue read-only without a hospital capability', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="open-intake"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="fulfil-btn"]')).toBeNull();
    component.openIntake();
    component.openDecision(request(), 'deny');
    expect(component.showIntake()).toBeFalse();
    expect(component.deciding()).toBeNull();
    expect(
      component.canExportRow(request({ status: 'FULFILLED', scopeDescription: 'FULL_RECORD' })),
    ).toBeFalse();
  });

  it('QA D4270: the clinicians produce any approved copy of the hospital; reception does not', () => {
    const approved = request({ status: 'FULFILLED', scopeDescription: 'FULL_RECORD' });
    for (const role of ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE']) {
      heldRoles = [role];
      expect(component.canExportRow(approved)).withContext(role).toBeTrue();
    }
    // The copy is the whole chart: the desk reads no clinical content (owner rule 2026-11-06).
    for (const role of ['ROLE_ACCOUNTANT', 'ROLE_RECEPTIONIST']) {
      heldRoles = [role];
      expect(component.canExportRow(approved)).withContext(role).toBeFalse();
    }
    heldRoles = ['ROLE_DOCTOR'];
    expect(
      component.canExportRow(request({ status: 'DENIED', scopeDescription: 'FULL_RECORD' })),
    ).toBeFalse();
    expect(
      component.canExportRow(request({ status: 'PENDING', scopeDescription: 'FULL_RECORD' })),
    ).toBeFalse();
    expect(
      component.canExportRow(request({ status: 'FULFILLED', scopeDescription: 'Labs only' })),
    ).toBeFalse();
  });

  it('QA D4270: a hospital administrator produces only the copies they approved', () => {
    heldRoles = ['ROLE_HOSPITAL_ADMIN'];
    const mine = request({
      status: 'FULFILLED',
      scopeDescription: 'FULL_RECORD',
      decisionActorUserId: 'u-admin',
    });
    const anothers = { ...mine, decisionActorUserId: 'u-other' };
    expect(component.canExportRow(mine)).toBeTrue();
    expect(component.canExportRow(anothers)).toBeFalse();
    component.exportCopy(anothers);
    expect(roiService.downloadCopy).not.toHaveBeenCalled();
    roiService.downloadCopy.and.returnValue(of(new Blob(['%PDF'])));
    spyOn(URL, 'createObjectURL').and.returnValue('blob:copy');
    component.exportCopy(mine);
    expect(roiService.downloadCopy).toHaveBeenCalledOnceWith(mine.id);
  });

  it('review of #1729: a copy whose read was cancelled (completed with no file) can be asked again', () => {
    heldRoles = ['ROLE_DOCTOR'];
    const row = request({ status: 'FULFILLED', scopeDescription: 'FULL_RECORD' });
    roiService.downloadCopy.and.returnValue(EMPTY);
    component.exportCopy(row);
    expect(component.exportingId()).toBeNull();
    component.exportCopy(row);
    expect(roiService.downloadCopy).toHaveBeenCalledTimes(2);
  });

  it('QA D4270: a copy whose collection period is over is said expired and not offered', () => {
    heldRoles = ['ROLE_DOCTOR'];
    const expired = request({
      status: 'FULFILLED',
      scopeDescription: 'FULL_RECORD',
      copyDownloadable: false,
    });
    roiService.worklist.and.returnValue(of(page([expired])));
    fixture.detectChanges();
    expect(component.canExportRow(expired)).toBeFalse();
    expect(component.copyExpired(expired)).toBeTrue();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="roi-copy-expired"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="roi-export-copy"]')).toBeNull();
  });

  it('does not offer or send a PDF export after the hospital scope is removed', () => {
    fixture.detectChanges();
    expect(component.canExport()).toBeTrue();
    scopedHospitalId.set(null);
    expect(component.canExport()).toBeFalse();
    component.exportCopy(request({ status: 'FULFILLED', scopeDescription: 'FULL_RECORD' }));
    expect(roiService.downloadCopy).not.toHaveBeenCalled();
  });

  it('loads every status for All, pending first then newest, while retaining the server total', () => {
    fixture.detectChanges();
    roiService.worklist.calls.reset();
    roiService.worklist.and.callFake((status) =>
      of(
        page([
          request({
            id: status!,
            status: status!,
            requestedOn: status === 'DENIED' ? '2026-10-01' : '2026-09-01',
          }),
        ]),
      ),
    );
    component.setStatus('ALL');
    expect(roiService.worklist.calls.count()).toBe(4);
    expect(component.rows().length).toBe(4);
    // Review L2: PENDING leads although DENIED is newer; then newest first.
    expect(component.rows().map((r) => r.status)).toEqual([
      'PENDING',
      'DENIED',
      'CANCELLED',
      'FULFILLED',
    ]);
    expect(component.total()).toBe(4);
  });

  // Review #1196/#1198 L2: oldest-first then the 200 cut dropped pending requests
  // behind 200 older decided ones.
  it('never cuts a pending request from All behind older decided ones', () => {
    fixture.detectChanges();
    const decided = Array.from({ length: 200 }, (_, i) =>
      request({ id: `done-${i}`, status: 'FULFILLED', requestedOn: '2026-01-01' }),
    );
    const pending = [
      request({ id: 'pend-old', status: 'PENDING', requestedOn: '2026-06-01' }),
      request({ id: 'pend-new', status: 'PENDING', requestedOn: '2026-07-01' }),
    ];
    roiService.worklist.and.callFake((status) =>
      of(
        status === 'PENDING'
          ? page(pending)
          : status === 'FULFILLED'
            ? { ...page(decided), totalElements: 200 }
            : page([]),
      ),
    );
    component.setStatus('ALL');
    fixture.detectChanges();
    expect(component.rows().length).toBe(200);
    expect(
      component
        .rows()
        .slice(0, 2)
        .map((r) => r.id),
    ).toEqual(['pend-new', 'pend-old']);
    expect(fixture.nativeElement.textContent).toContain('ROI.ALL_ORDER_HELP');
  });

  it('keeps the merged All queue readable when a request date is missing', () => {
    fixture.detectChanges();
    roiService.worklist.and.returnValue(
      of(page([request({ requestedOn: null as unknown as string })])),
    );
    component.setStatus('ALL');
    expect(component.loadFailed()).toBeFalse();
    expect(component.rows().length).toBe(4);
  });

  it('omits unknown hospital confirmation in the decision dialog', () => {
    fixture.detectChanges();
    component.openDecision(request(), 'fulfil');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.hospital-context')).toBeNull();
  });

  it('does not present a partial All queue as complete when one status fails', () => {
    fixture.detectChanges();
    roiService.worklist.and.callFake((status) =>
      status === 'DENIED' ? throwError(() => new Error('offline')) : of(page([request()])),
    );
    component.setStatus('ALL');
    expect(component.loadFailed()).toBeTrue();
    expect(component.rows()).toEqual([]);
  });

  it('loads the PENDING queue on init', () => {
    fixture.detectChanges();
    expect(roiService.worklist).toHaveBeenCalledWith('PENDING', 0, 200);
    expect(component.rows().length).toBe(1);
  });

  it('filters loaded requests without changing server totals or requester counts', () => {
    roiService.worklist.and.returnValue(
      of({
        ...page([
          request(),
          request({ id: 'r2', patientName: 'Cdx Patient', requesterType: 'PATIENT' }),
        ]),
        totalElements: 240,
      }),
    );
    fixture.detectChanges();
    roiService.worklist.calls.reset();
    component.searchTerm.set('cdx');
    component.requesterFilter.set('PATIENT');
    expect(component.visibleRows().map((row) => row.id)).toEqual(['r2']);
    expect(component.total()).toBe(240);
    expect(component.patientRequestsLoaded()).toBe(1);
    expect(component.thirdPartyRequestsLoaded()).toBe(1);
    expect(component.truncated()).toBeTrue();
    expect(roiService.worklist).not.toHaveBeenCalled();
    component.setStatus('DENIED');
    expect(component.searchTerm()).toBe('');
    expect(component.requesterFilter()).toBe('');
  });

  it('go-live D3: marks late and due-soon requests, filters them and brings them first', () => {
    roiService.worklist.and.returnValue(
      of(
        page([
          request({ id: 'ok', dueOn: '2027-01-30', dueStatus: 'ON_TRACK' }),
          request({ id: 'soon', dueOn: '2026-12-20', dueStatus: 'DUE_SOON' }),
          request({ id: 'late', dueOn: '2026-12-01', dueStatus: 'OVERDUE' }),
        ]),
      ),
    );
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('[data-testid="roi-badge-overdue"]').length).toBe(1);
    expect(el.querySelectorAll('[data-testid="roi-badge-soon"]').length).toBe(1);
    expect(el.querySelector('[data-testid="roi-badge-overdue"]')?.textContent).toContain(
      'ROI.DUE_OVERDUE',
    );
    expect(component.visibleRows().map((r) => r.id)).toEqual(['ok', 'soon', 'late']);
    component.dueFirst.set(true);
    expect(component.visibleRows().map((r) => r.id)).toEqual(['late', 'soon', 'ok']);
    component.dueFilter.set('OVERDUE');
    expect(component.visibleRows().map((r) => r.id)).toEqual(['late']);
    component.clearFilters();
    expect(component.dueFilter()).toBe('');
    expect(component.dueFirst()).toBeFalse();
  });

  it('go-live D3: a closed request shows no badge', () => {
    roiService.worklist.and.returnValue(
      of(page([request({ status: 'FULFILLED', dueOn: '2026-12-01', dueStatus: null })])),
    );
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.due-badge')).toBeNull();
  });

  it('offers filter recovery rather than claiming the queue is empty', () => {
    fixture.detectChanges();
    component.searchTerm.set('cdx-missing');
    fixture.detectChanges();
    const empty = fixture.nativeElement.querySelector('.queue-empty');
    expect(empty.textContent).toContain('ROI.NO_MATCHES');
    empty.querySelector('button').click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelectorAll('tbody tr').length).toBe(1);
    roiService.worklist.and.returnValue(of(page([])));
    component.load();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.queue-empty').textContent).toContain('ROI.EMPTY');
  });

  it('carries no scope chip or hint of its own: the route gate owns them', () => {
    // The route is flagged requiresHospitalScope: the shell shows the one
    // chip and builds this page only with a hospital pinned.
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('app-hospital-scope-chip')).toBeNull();
    expect(el.querySelector('app-hospital-scope-hint')).toBeNull();
  });

  it('an outage renders unavailable — never an empty queue', () => {
    roiService.worklist.and.returnValue(throwError(() => new HttpErrorResponse({ status: 500 })));
    fixture.detectChanges();
    expect(component.loadFailed()).toBeTrue();
    expect(component.rows().length).toBe(0);
  });

  it('a response landing after a scope change rebuilt the page never repopulates it — no PHI', () => {
    // The route gate destroys and rebuilds the page on a scope change; the
    // old instance's in-flight worklist must die with it.
    const slow = new Subject<RoiPage>();
    roiService.worklist.and.returnValue(slow.asObservable());
    fixture.detectChanges(); // init fires the PENDING load; response still in flight

    fixture.destroy();
    slow.next(page([request()])); // the previous hospital's rows arrive late
    slow.complete();

    expect(component.rows().length).toBe(0);
  });

  it('a slow response for the previous status never overwrites the newer one', () => {
    const slowPending = new Subject<RoiPage>();
    roiService.worklist.and.returnValue(slowPending.asObservable());
    fixture.detectChanges(); // PENDING load in flight

    roiService.worklist.and.returnValue(of(page([request({ id: 'r2', status: 'DENIED' })])));
    component.setStatus('DENIED'); // resolves immediately
    slowPending.next(page([request(), request({ id: 'r9' })])); // stale PENDING arrives late
    slowPending.complete();

    expect(component.rows().map((r) => r.id)).toEqual(['r2']);
  });

  it('the deny decision is invalid until a reason is typed', () => {
    fixture.detectChanges();
    component.openDecision(request(), 'deny');
    expect(component.decisionValid()).toBeFalse();
    component.decisionNote.set('No authorisation presented');
    expect(component.decisionValid()).toBeTrue();
  });

  it('fulfil refuses a missing reason and reloads only after a reasoned decision', () => {
    fixture.detectChanges();
    component.openDecision(request(), 'fulfil');
    expect(component.decisionValid()).toBeFalse();
    component.submitDecision();
    expect(roiService.fulfil).not.toHaveBeenCalled();
    component.decisionNote.set('Identity and scope checked');
    expect(component.decisionValid()).toBeTrue();
    roiService.worklist.calls.reset();

    component.submitDecision();

    expect(roiService.fulfil).toHaveBeenCalledWith('r1', 'Identity and scope checked');
    expect(roiService.worklist).toHaveBeenCalled();
    expect(toast.success).toHaveBeenCalled();
  });

  it('does not present a static selected-hospital placeholder as intake confirmation', () => {
    fixture.detectChanges();
    component.openIntake();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="intake-modal"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.hospital-context')).toBeNull();
  });

  it('intake submits patient + purpose + scope', () => {
    fixture.detectChanges();
    component.openIntake();
    component.onPatientSelected({ id: 'p9' } as never);
    component.formPurpose.set('Transfer of care');
    component.formScope.set('Full record');

    component.submitIntake();

    expect(roiService.create).toHaveBeenCalledWith(
      'p9',
      jasmine.objectContaining({
        requesterType: 'THIRD_PARTY',
        purpose: 'Transfer of care',
        scopeDescription: 'Full record',
      }),
    );
  });

  it('D4024: in a 700 px column the table scrolls in its box; nothing is squeezed or cut', () => {
    const host = fixture.nativeElement as HTMLElement;
    host.style.display = 'block';
    host.style.width = '700px';
    document.body.appendChild(host);
    roiService.worklist.and.returnValue(
      of(page([request({ purpose: 'Demande de l’assurance pour un remboursement de soins' })])),
    );
    fixture.detectChanges();

    const scroll = host.querySelector('.table-scroll') as HTMLElement;
    const table = scroll.querySelector('table') as HTMLElement;
    // The table keeps its width and scrolls, instead of shrinking to the card.
    expect(table.getBoundingClientRect().width).toBeGreaterThanOrEqual(780);
    expect(scroll.scrollWidth).toBeGreaterThan(scroll.clientWidth);
    // The actions cell is a table cell (a flex td broke the row), its buttons in a wrapping group.
    const cell = table.querySelector('td.actions-cell') as HTMLElement;
    expect(getComputedStyle(cell).display).toBe('table-cell');
    const group = cell.querySelector('.row-actions') as HTMLElement;
    expect(getComputedStyle(group).flexWrap).toBe('wrap');
    for (const button of Array.from(group.querySelectorAll('button'))) {
      expect(button.getBoundingClientRect().right)
        .withContext(button.textContent?.trim() ?? '')
        .toBeLessThanOrEqual(cell.getBoundingClientRect().right + 1);
    }
    // Headers keep whole words (no « De-mand-le »).
    for (const th of Array.from(table.querySelectorAll('th'))) {
      expect(getComputedStyle(th).whiteSpace).toBe('nowrap');
    }
    // The purpose wraps in its column.
    expect(getComputedStyle(table.querySelector('td.scope-cell')!).whiteSpace).not.toBe('nowrap');
    host.remove();
  });
});
