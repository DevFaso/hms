import { resetStoredLangForTests } from '../shared/i18n/app-locale';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { HttpErrorResponse, provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError, Subject } from 'rxjs';
import { HospitalService, HospitalResponse } from '../services/hospital.service';

import { BedBoardComponent } from './bed-board';
import {
  BedBoard,
  BedBoardEntry,
  BedBoardService,
  BedOccupant,
  WardBoard,
} from '../services/bed-board.service';
import { IsolationPrecautionResponse, IsolationService } from '../services/isolation.service';
import { TransferOrderResponse, TransferService } from '../services/transfer.service';
import { BedResponse, BedService } from '../services/bed.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { answerReasonDialog, reasonDialog } from '../shared/reason-dialog/reason-dialog.testing';
import { mouseClick } from '../testing/mouse-click';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function occupant(overrides: Partial<BedOccupant> = {}): BedOccupant {
  return {
    admissionId: 'a1',
    patientId: 'p1',
    patientName: 'Awa Traoré',
    mrn: 'MRN-1',
    admittedAt: '2026-08-22T08:00:00',
    expectedDischargeAt: null,
    lengthOfStayDays: 3,
    attendingPhysicianName: 'Dr Diallo',
    primaryDiagnosis: 'Pneumonia',
    isolationPrecautions: [],
    requiresIsolationWard: false,
    isolationMismatch: false,
    ...overrides,
  };
}

function bed(overrides: Partial<BedBoardEntry> = {}): BedBoardEntry {
  return {
    bedId: 'b1',
    bedNumber: '1',
    bedType: null,
    status: 'AVAILABLE',
    notes: null,
    occupant: null,
    ...overrides,
  };
}

function ward(overrides: Partial<WardBoard> = {}): WardBoard {
  return {
    wardId: 'w1',
    wardName: 'Maternity A',
    wardCode: 'MATA',
    wardType: 'MATERNITY',
    floor: 1,
    totalBeds: 1,
    occupiedBeds: 0,
    availableBeds: 1,
    occupancyRate: 0,
    isolationCapable: false,
    rooms: [{ roomNumber: '101', beds: [bed()] }],
    ...overrides,
  };
}

function board(overrides: Partial<BedBoard> = {}): BedBoard {
  return {
    hospitalId: 'h1',
    generatedAt: '2026-08-25T09:00:00',
    census: {
      totalBeds: 1,
      occupiedBeds: 0,
      availableBeds: 1,
      reservedBeds: 0,
      outOfServiceBeds: 0,
      occupancyRate: 0,
      inpatientCount: 0,
      orphanedOccupiedBeds: 0,
      expectedDischargesToday: 0,
      patientsOnIsolation: 0,
    },
    wards: [ward()],
    ...overrides,
  };
}

function transferOrder(overrides: Partial<TransferOrderResponse> = {}): TransferOrderResponse {
  return {
    id: 't1',
    admissionId: 'a1',
    patientId: 'p1',
    patientName: 'Awa Traoré',
    mrn: 'MRN-1',
    fromBedId: 'b1',
    fromBedLabel: 'MATA/1',
    fromWardName: 'Maternity A',
    toBedId: 'b2',
    toBedLabel: 'MATA/2',
    toWardName: 'Maternity A',
    transferType: 'BED_TO_BED',
    status: 'REQUESTED',
    reason: 'Needs closer observation',
    notes: null,
    requestedByName: null,
    requestedAt: '2026-08-25T08:00:00',
    completedByName: null,
    completedAt: null,
    cancelledByName: null,
    cancelledAt: null,
    cancellationReason: null,
    isolationOverride: false,
    isolationOverrideReason: null,
    isolationPrecautions: [],
    destinationIsolationMismatch: false,
    ...overrides,
  };
}

describe('BedBoardComponent', () => {
  let component: BedBoardComponent;
  let boardSpy: jasmine.SpyObj<BedBoardService>;
  let isolationSpy: jasmine.SpyObj<IsolationService>;
  let transferSpy: jasmine.SpyObj<TransferService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let roleCtx: RoleContextStub;
  let authSpy: jasmine.SpyObj<AuthService>;
  let bedSpy: jasmine.SpyObj<BedService>;

  beforeEach(async () => {
    boardSpy = jasmine.createSpyObj('BedBoardService', ['getBoard']);
    boardSpy.getBoard.and.returnValue(of(board()));

    isolationSpy = jasmine.createSpyObj('IsolationService', [
      'startPrecaution',
      'discontinuePrecaution',
      'getActiveForPatient',
      'getHistoryForPatient',
    ]);
    isolationSpy.getActiveForPatient.and.returnValue(of([]));

    transferSpy = jasmine.createSpyObj('TransferService', [
      'requestTransfer',
      'completeTransfer',
      'cancelTransfer',
      'getPending',
      'getHistoryForAdmission',
    ]);
    transferSpy.getPending.and.returnValue(of([]));

    // Default: the eligibility lookup fails, so the picker is unfiltered
    // (the server's refusal is the backstop) and older specs keep their beds.
    bedSpy = jasmine.createSpyObj('BedService', ['getAvailableBeds', 'getWards']);
    bedSpy.getAvailableBeds.and.returnValue(throwError(() => new Error('offline')));

    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error']);
    authSpy = jasmine.createSpyObj('AuthService', ['getRoles']);
    authSpy.getRoles.and.returnValue(['ROLE_NURSE', 'ROLE_DOCTOR']);
    roleCtx = roleContextStub({
      superAdmin: false,
      hospitalId: 'h1',
      roles: ['ROLE_NURSE', 'ROLE_DOCTOR'],
    });

    await TestBed.configureTestingModule({
      imports: [BedBoardComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: BedBoardService, useValue: boardSpy },
        { provide: IsolationService, useValue: isolationSpy },
        { provide: TransferService, useValue: transferSpy },
        { provide: BedService, useValue: bedSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: RoleContextService, useValue: roleCtx },
        { provide: AuthService, useValue: authSpy },
      ],
    }).compileComponents();

    component = TestBed.createComponent(BedBoardComponent).componentInstance;
  });

  it('avoids duplicated location words while retaining codes, types and locale distinctions', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      BED_BOARD: { ROOM: 'Chambre {{room}}', NO_ROOM: 'Sans chambre' },
      PORTAL: { ENUM: { WARD_TYPE: { SURGICAL: 'Chirurgie', GENERAL: 'Médecine générale' } } },
    });
    translate.use('fr');
    expect(component.roomLabel('Salle A1')).toBe('Salle A1');
    expect(component.roomLabel(' chambre B ')).toBe('chambre B');
    expect(component.roomLabel('A1')).toBe('Chambre A1');
    expect(component.roomLabel(null)).toBe('Sans chambre');
    expect(component.roomLabel(' ')).toBe('Sans chambre');
    const ward = { ...board().wards[0], wardType: 'SURGICAL' as const, wardName: 'CHIRURGIE' };
    expect(component.showWardType(ward)).toBeFalse();
    expect(component.showWardType({ ...ward, wardName: 'Chirurgie pédiatrique' })).toBeTrue();
    translate.setTranslation('en', {
      BED_BOARD: { ROOM: 'Room {{room}}' },
      PORTAL: { ENUM: { WARD_TYPE: { SURGICAL: 'Surgery' } } },
    });
    translate.use('en');
    expect(component.roomLabel('Room B')).toBe('Room B');
    expect(component.roomLabel('B')).toBe('Room B');
    expect(component.showWardType(ward)).toBeTrue();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('loads only inventory in global view and aggregates weighted hospital capacity', () => {
    roleCtx.set({ superAdmin: true, hospitalId: null, roles: ['ROLE_SUPER_ADMIN'] });
    spyOn(TestBed.inject(HospitalService), 'list').and.returnValue(
      of([
        { id: 'h1', name: 'Cdx Hospital' },
        { id: 'h2', name: 'Cdx Clinic' },
      ] as HospitalResponse[]),
    );
    bedSpy.getWards.and.returnValue(
      of([
        { id: 'w1', hospitalId: 'h1', totalBeds: 10, availableBeds: 4, occupiedBeds: 6 },
        { id: 'w2', hospitalId: 'h1', totalBeds: 20, availableBeds: 15, occupiedBeds: 5 },
        { id: 'w3', hospitalId: 'h2', totalBeds: 5, availableBeds: 0, occupiedBeds: 5 },
      ] as import('../services/bed.service').WardResponse[]),
    );
    component.ngOnInit();
    expect(boardSpy.getBoard).not.toHaveBeenCalled();
    expect(transferSpy.getPending).not.toHaveBeenCalled();
    expect(component.networkTotals()).toEqual({ total: 35, available: 19, occupied: 16 });
    expect(component.networkRows().find((h) => h.hospitalId === 'h1')?.wards).toBe(2);
    expect(component.occupancy(16, 35)).toBe(45.7);
    component.searchTerm.set('Clinic');
    expect(component.visibleHospitals().length).toBe(1);
    expect(component.networkTotals().total).toBe(35);
    expect(component.occupancy(0, 0)).toBe(0);
  });

  it('QA R108-02: the network search finds any word of a hospital name, or its code, accents aside', () => {
    roleCtx.set({ superAdmin: true, hospitalId: null, roles: ['ROLE_SUPER_ADMIN'] });
    spyOn(TestBed.inject(HospitalService), 'list').and.returnValue(
      of([
        { id: 'h1', name: 'Centre Hospitalier Régional Démo', code: 'CHR-DEMO' },
        { id: 'h2', name: 'Clinique Étoile Démo', code: 'CED-02' },
      ] as HospitalResponse[]),
    );
    bedSpy.getWards.and.returnValue(of([]));
    component.ngOnInit();
    const found = () => component.visibleHospitals().map((h) => h.hospitalId);
    for (const [term, ids] of [
      ['regional', ['h1']],
      ['ÉTOILE', ['h2']],
      ['chr-demo', ['h1']],
      ['ced', ['h2']],
      ['demo', ['h1', 'h2']],
      ['hopital', []],
    ] as [string, string[]][]) {
      component.searchTerm.set(term);
      expect(found()).withContext(term).toEqual(ids);
    }
  });

  it('waits for hospital names before exposing inventory cards and preserves the names-failure fallback', () => {
    roleCtx.set({ superAdmin: true, hospitalId: null, roles: ['ROLE_SUPER_ADMIN'] });
    const names = new Subject<HospitalResponse[]>();
    const hospitals = spyOn(TestBed.inject(HospitalService), 'list').and.returnValue(names);
    bedSpy.getWards.and.returnValue(
      of([
        { id: 'w1', hospitalId: 'h1', totalBeds: 10, availableBeds: 4, occupiedBeds: 6 },
      ] as import('../services/bed.service').WardResponse[]),
    );
    component.ngOnInit();
    expect(component.loading()).toBeTrue();
    expect(component.networkRows()).toEqual([]);
    names.next([{ id: 'h1', name: 'Cdx Hospital' }] as HospitalResponse[]);
    names.complete();
    expect(component.loading()).toBeFalse();
    expect(component.networkRows()[0].name).toBe('Cdx Hospital');
    expect(bedSpy.getWards).toHaveBeenCalledWith(false);
    hospitals.and.returnValue(throwError(() => new Error('directory unavailable')));
    component.refresh();
    expect(component.loading()).toBeFalse();
    expect(component.hospitalNamesError()).toBeTrue();
    expect(component.networkTotals().total).toBe(10);
    expect(component.networkRows()[0].name).toBe('h1');
  });

  it('shows a retryable network error instead of a zero-capacity success', () => {
    roleCtx.set({ superAdmin: true, hospitalId: null, roles: ['ROLE_SUPER_ADMIN'] });
    spyOn(TestBed.inject(HospitalService), 'list').and.returnValue(of([]));
    bedSpy.getWards.and.returnValue(throwError(() => new Error('offline')));
    component.ngOnInit();
    expect(component.loadError()).toBeTrue();
    expect(component.loading()).toBeFalse();
    expect(boardSpy.getBoard).not.toHaveBeenCalled();
    bedSpy.getWards.and.returnValue(of([]));
    component.refresh();
    expect(component.loadError()).toBeFalse();
  });

  it('keeps scoped reloads current and clears stale census on error', () => {
    const first = new Subject<BedBoard>();
    const second = new Subject<BedBoard>();
    boardSpy.getBoard.and.returnValues(first, second);
    component.loadBoard();
    component.loadBoard();
    second.next(board({ hospitalId: 'new' }));
    first.next(board({ hospitalId: 'old' }));
    first.complete();
    expect(component.board()?.hospitalId).toBe('new');
    boardSpy.getBoard.and.returnValue(throwError(() => new Error('offline')));
    component.loadBoard();
    expect(component.board()).toBeNull();
    expect(component.loadError()).toBeTrue();
  });

  it('searches beds by patient, MRN, room and unit without changing the census', () => {
    component.board.set(
      board({
        wards: [
          ward({
            wardName: 'Cdx Ward',
            rooms: [
              {
                roomNumber: 'Cdx Room',
                beds: [
                  bed({
                    bedNumber: 'Cdx Bed',
                    occupant: occupant({ patientName: 'Cdx Patient', mrn: 'CDX123' }),
                  }),
                  bed({ bedId: 'empty', bedNumber: 'Other' }),
                ],
              },
            ],
          }),
        ],
      }),
    );
    for (const term of ['Cdx Patient', 'cdx123', 'Cdx Bed']) {
      component.searchTerm.set(term);
      expect(component.visibleWards()[0].rooms[0].beds.length).toBe(1);
    }
    component.searchTerm.set('Cdx Room');
    expect(component.visibleWards()[0].rooms[0].beds.length).toBe(2);
    expect(component.board()?.census.totalBeds).toBe(1);
  });

  // ---- QA D3308 (r70) ----

  /** Two units, two occupied beds (one woman in labour), one free maternity bed and one free surgical bed. */
  function labourBoard(): BedBoard {
    return board({
      wards: [
        ward({
          rooms: [
            {
              roomNumber: 'MT',
              beds: [
                bed({
                  bedId: 'mt-03',
                  bedNumber: 'MT-03',
                  status: 'OCCUPIED',
                  occupant: occupant({
                    admissionId: 'a-04',
                    patientId: 'p-04',
                    patientName: 'Patient Test 04',
                    mrn: 'TWP0004',
                    inLabor: true,
                  }),
                }),
                bed({ bedId: 'mt-05', bedNumber: 'MT-05' }),
              ],
            },
          ],
        }),
        ward({
          wardId: 'w2',
          wardName: 'Chirurgie',
          wardCode: 'CHI70A',
          wardType: 'SURGICAL',
          rooms: [
            {
              roomNumber: 'C',
              beds: [
                bed({
                  bedId: 'c-01',
                  bedNumber: 'C-01',
                  status: 'OCCUPIED',
                  occupant: occupant({
                    admissionId: 'a-06',
                    patientId: 'p-06',
                    patientName: 'Patient Test 06',
                    mrn: 'TWP0006',
                  }),
                }),
                bed({ bedId: 'c-02', bedNumber: 'C-02' }),
              ],
            },
          ],
        }),
      ],
    });
  }

  it('QA D3308: typing in the board search leaves only the matching bed cards and their transfer button', () => {
    boardSpy.getBoard.and.returnValue(of(labourBoard()));
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const names = () =>
      Array.from(el.querySelectorAll('.occupant-name')).map((n) => n.textContent?.trim());
    expect(names()).toEqual(['Patient Test 04', 'Patient Test 06']);
    expect(el.querySelectorAll('.bed-grid article').length).toBe(4);
    expect(el.querySelector('[data-testid="bed-board-search-summary"]')).toBeNull();

    // The real input, as a nurse types in it (not the signal).
    const input = el.querySelector<HTMLInputElement>('[data-testid="bed-board-search"]')!;
    input.value = 'Patient Test 06';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    expect(names()).toEqual(['Patient Test 06']);
    expect(el.querySelectorAll('.bed-grid article').length).toBe(1);
    // The only transfer button left on the board is the searched patient's.
    const transferButtons = Array.from(
      el.querySelectorAll<HTMLButtonElement>('.bed-actions button'),
    ).filter((b) => b.textContent?.includes('BED_BOARD.TRANSFER'));
    expect(transferButtons.length).toBe(1);
    transferButtons[0].click();
    expect(fixture.componentInstance.transferTarget()?.patientName).toBe('Patient Test 06');
    expect(el.querySelector('[data-testid="bed-board-search-summary"]')).not.toBeNull();
    expect(fixture.componentInstance.searchSummary()).toEqual({ shown: 1, total: 4 });
  });

  it('QA D3308: a woman in labour is marked, and her transfer out of maternity warns and needs the tick', () => {
    boardSpy.getBoard.and.returnValue(of(labourBoard()));
    transferSpy.requestTransfer.and.returnValue(of(transferOrder()));
    const fixture = TestBed.createComponent(BedBoardComponent);
    const cmp = fixture.componentInstance;
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelectorAll('[data-testid="occupant-in-labor"]').length).toBe(1);

    cmp.openTransfer(cmp.board()!.wards[0].rooms[0].beds[0].occupant!);
    cmp.transferForm.reason = 'Urgent caesarean';
    // Another maternity bed: her ordinary care, said but not asked.
    cmp.transferForm.toBedId = 'mt-05';
    fixture.detectChanges();
    expect(cmp.transferNeedsLaborAck).toBeFalse();
    expect(cmp.transferSubmittable).toBeTrue();
    expect(el.querySelector('[data-testid="transfer-labor-warning"]')).not.toBeNull();
    expect(el.querySelector('#labor-confirm')).toBeNull();

    // A surgical bed: the warning, and no order without the tick.
    cmp.transferForm.toBedId = 'c-02';
    fixture.detectChanges();
    expect(cmp.transferNeedsLaborAck).toBeTrue();
    expect(el.querySelector('#labor-confirm')).not.toBeNull();
    expect(cmp.transferSubmittable).toBeFalse();
    cmp.submitTransfer();
    expect(transferSpy.requestTransfer).not.toHaveBeenCalled();

    cmp.transferForm.laborAcknowledged = true;
    cmp.submitTransfer();
    expect(transferSpy.requestTransfer).toHaveBeenCalledWith(
      jasmine.objectContaining({ admissionId: 'a-04', toBedId: 'c-02', laborAcknowledged: true }),
    );
  });

  it('QA D3308: a patient who is not in labour is asked nothing, and no flag is sent', () => {
    boardSpy.getBoard.and.returnValue(of(labourBoard()));
    transferSpy.requestTransfer.and.returnValue(of(transferOrder()));
    const fixture = TestBed.createComponent(BedBoardComponent);
    const cmp = fixture.componentInstance;
    fixture.detectChanges();
    cmp.openTransfer(cmp.board()!.wards[1].rooms[0].beds[0].occupant!);
    cmp.transferForm.reason = 'Surgical opinion';
    cmp.transferForm.toBedId = 'c-02';
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="transfer-labor-warning"]',
      ),
    ).toBeNull();
    cmp.submitTransfer();
    expect(
      transferSpy.requestTransfer.calls.mostRecent().args[0].laborAcknowledged,
    ).toBeUndefined();
  });

  it('QA D3308: carrying out the transfer of a woman in labour out of maternity asks first', () => {
    transferSpy.completeTransfer.and.returnValue(of(transferOrder({ status: 'COMPLETED' })));
    const fixture = TestBed.createComponent(BedBoardComponent);
    const cmp = fixture.componentInstance;
    fixture.detectChanges();
    const order = transferOrder({ laborAcknowledgementRequired: true, toBedLabel: 'CHI70A/C-02' });

    cmp.completeTransfer(order);
    fixture.detectChanges();
    expect(transferSpy.completeTransfer).not.toHaveBeenCalled();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('app-confirm-dialog'),
    ).not.toBeNull();

    cmp.confirmLaborTransferCompletion(order);
    expect(transferSpy.completeTransfer).toHaveBeenCalledWith('t1', { laborAcknowledged: true });
    expect(cmp.completingLaborTransfer()).toBeNull();

    // Any other transfer is carried out at once, with no flag.
    cmp.completeTransfer(transferOrder({ id: 't2' }));
    expect(transferSpy.completeTransfer).toHaveBeenCalledWith('t2', {});
  });

  it('carries no scope chip or hint of its own: the route gate owns them', () => {
    // /bed-board is flagged requiresHospitalScope; the shell shows the one
    // chip and keeps the page unbuilt until a hospital is pinned.
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('app-hospital-scope-chip')).toBeNull();
    expect(el.querySelector('app-hospital-scope-hint')).toBeNull();
  });

  // QA D1004 (round 18): the Transférer and Précautions dialogs ignored Escape
  // (the handler sat on the sibling backdrop) and left focus on the opener.
  for (const which of ['transfer', 'precautions'] as const) {
    it(`D1004: the ${which} dialog takes focus and closes on Escape`, () => {
      const fixture = TestBed.createComponent(BedBoardComponent);
      const cmp = fixture.componentInstance;
      fixture.detectChanges();
      if (which === 'transfer') cmp.openTransfer(occupant());
      else cmp.openPrecautions(occupant());
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const dialog = el.querySelector('[role="dialog"]') as HTMLElement;
      expect(dialog).withContext('dialog rendered').not.toBeNull();
      expect(dialog.getAttribute('aria-modal')).toBe('true');
      expect(dialog.contains(document.activeElement))
        .withContext('focus moved into the dialog')
        .toBeTrue();
      dialog.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      fixture.detectChanges();
      const open = which === 'transfer' ? cmp.showTransferModal() : cmp.showPrecautionModal();
      expect(open).withContext('Escape closed the dialog').toBeFalse();
    });
  }

  it('loads the board on init', () => {
    component.ngOnInit();
    expect(boardSpy.getBoard).toHaveBeenCalled();
    expect(component.board()?.wards.length).toBe(1);
  });

  it('surfaces a load failure rather than rendering an empty ward', () => {
    // An empty board and an unreachable board look identical to an operator
    // who cannot tell whether to escalate.
    boardSpy.getBoard.and.returnValue(throwError(() => new Error('500')));
    component.ngOnInit();
    expect(toastSpy.error).toHaveBeenCalled();
    expect(component.board()).toBeNull();
  });

  it('collects every isolation mismatch across the whole board', () => {
    const mismatched = occupant({ isolationMismatch: true, requiresIsolationWard: true });
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              rooms: [
                { roomNumber: '101', beds: [bed({ status: 'OCCUPIED', occupant: mismatched })] },
              ],
            }),
          ],
        }),
      ),
    );
    component.ngOnInit();

    expect(component.mismatches().length).toBe(1);
    expect(component.mismatches()[0].patientName).toBe('Awa Traoré');
  });

  it('reports beds stuck occupied with nobody in them', () => {
    boardSpy.getBoard.and.returnValue(
      of(board({ census: { ...board().census, occupiedBeds: 1, orphanedOccupiedBeds: 1 } })),
    );
    component.ngOnInit();
    expect(component.hasOrphanedBeds).toBeTrue();
  });

  it('filters to free beds only', () => {
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              rooms: [
                {
                  roomNumber: '101',
                  beds: [bed({ bedId: 'free' }), bed({ bedId: 'taken', status: 'OCCUPIED' })],
                },
              ],
            }),
          ],
        }),
      ),
    );
    component.ngOnInit();

    component.showOnlyAvailable.set(true);
    const beds = component.visibleWards()[0].rooms[0].beds;
    expect(beds.length).toBe(1);
    expect(beds[0].bedId).toBe('free');
  });

  it('filters to isolation patients only, and drops wards left with no beds', () => {
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              rooms: [
                { roomNumber: '101', beds: [bed({ status: 'OCCUPIED', occupant: occupant() })] },
              ],
            }),
          ],
        }),
      ),
    );
    component.ngOnInit();

    component.showOnlyIsolation.set(true);
    // The one occupant carries no precautions, so nothing should remain —
    // and an empty ward heading with no beds under it is just noise.
    expect(component.visibleWards().length).toBe(0);
  });

  it('marks a mismatched bed distinctly from an ordinary isolation bed', () => {
    const mismatch = bed({
      status: 'OCCUPIED',
      occupant: occupant({ isolationPrecautions: ['AIRBORNE'], isolationMismatch: true }),
    });
    const contained = bed({
      status: 'OCCUPIED',
      occupant: occupant({ isolationPrecautions: ['CONTACT'] }),
    });

    expect(component.bedStatusClass(mismatch)).toContain('bed-mismatch');
    expect(component.bedStatusClass(contained)).toContain('bed-isolation');
    expect(component.bedStatusClass(bed())).toContain('bed-available');
  });

  // QA D1124 (round 20 merge): the precaution and transfer buttons were
  // disabled until their form was complete, so a click explained nothing.
  for (const which of ['transfer', 'precautions'] as const) {
    it(`D1124: the ${which} submit stays enabled, refuses a blank form and names the fields`, () => {
      const fixture = TestBed.createComponent(BedBoardComponent);
      const cmp = fixture.componentInstance;
      fixture.detectChanges();
      if (which === 'transfer') cmp.openTransfer(occupant());
      else cmp.openPrecautions(occupant());
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const submit = el.querySelector<HTMLButtonElement>('.modal-footer .btn-primary')!;
      expect(submit.disabled).withContext('never silently disabled').toBeFalse();
      submit.click();
      fixture.detectChanges();
      expect(isolationSpy.startPrecaution).not.toHaveBeenCalled();
      expect(transferSpy.requestTransfer).not.toHaveBeenCalled();
      const field = which === 'transfer' ? '#transfer-reason' : '#precaution-reason';
      expect(el.querySelector(field)?.getAttribute('aria-invalid')).toBe('true');
      expect(el.querySelector('[data-testid="submit-guard-reason"]')).not.toBeNull();
    });
  }

  it('r96: without the clinical capability the board is read; no precaution, no transfer', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    boardSpy.getBoard.and.returnValue(of(labourBoard()));
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelectorAll('.occupant-name').length).toBeGreaterThan(0);
    expect(el.querySelectorAll('.bed-actions button').length).toBe(0);

    const cmp = fixture.componentInstance;
    cmp.openPrecautions(occupant());
    cmp.openTransfer(occupant());
    expect(cmp.showPrecautionModal()).toBeFalse();
    expect(cmp.showTransferModal()).toBeFalse();
    cmp.precautionTarget.set(occupant());
    cmp.precautionForm.reason = 'Isolement contact';
    cmp.submitPrecaution();
    expect(isolationSpy.getActiveForPatient).not.toHaveBeenCalled();
    expect(isolationSpy.startPrecaution).not.toHaveBeenCalled();
    expect(transferSpy.requestTransfer).not.toHaveBeenCalled();
  });

  it('r96: with the clinical capability a nurse keeps both actions', () => {
    boardSpy.getBoard.and.returnValue(of(labourBoard()));
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelectorAll('.bed-actions button').length).toBeGreaterThan(1);
  });

  it('loads the patient precautions when the modal opens', () => {
    component.openPrecautions(occupant());
    expect(isolationSpy.getActiveForPatient).toHaveBeenCalledWith('p1');
    expect(component.showPrecautionModal()).toBeTrue();
  });

  it('will not submit a precaution without a reason', () => {
    component.openPrecautions(occupant());
    component.precautionForm.reason = '   ';
    component.submitPrecaution();
    expect(isolationSpy.startPrecaution).not.toHaveBeenCalled();
  });

  it('sends the precaution against the occupant admission and reloads the board', () => {
    isolationSpy.startPrecaution.and.returnValue(of({ id: 'i1' } as IsolationPrecautionResponse));
    component.ngOnInit();
    expect(boardSpy.getBoard).toHaveBeenCalledTimes(1);

    component.openPrecautions(occupant());
    component.precautionForm.precautionType = 'AIRBORNE';
    component.precautionForm.reason = 'Suspected TB';
    component.submitPrecaution();

    const [payload] = isolationSpy.startPrecaution.calls.mostRecent().args;
    expect(payload.patientId).toBe('p1');
    expect(payload.admissionId).toBe('a1');
    expect(payload.precautionType).toBe('AIRBORNE');
    expect(component.showPrecautionModal()).toBeFalse();
    // The board must reload: a new airborne precaution can turn the bed the
    // patient is already in into a mismatch.
    expect(boardSpy.getBoard).toHaveBeenCalledTimes(2);
  });

  // QA D1201 (round 22): the shared reason dialog, not window.prompt (a blank
  // answer to the prompt silently did nothing).
  it('lifting a precaution asks the reason in the shared dialog; blank sends nothing and says why', () => {
    const fixture = TestBed.createComponent(BedBoardComponent);
    const board = fixture.componentInstance;
    board.discontinue({ id: 'i1' } as IsolationPrecautionResponse);
    const dialog = reasonDialog(fixture);
    expect(dialog).withContext('the reason is asked in the page').not.toBeNull();
    answerReasonDialog(fixture, '   ');
    expect(isolationSpy.discontinuePrecaution).not.toHaveBeenCalled();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="submit-guard-reason"]'),
    ).not.toBeNull();
  });

  it('passes the lifting reason through', () => {
    isolationSpy.discontinuePrecaution.and.returnValue(
      of({ id: 'i1' } as IsolationPrecautionResponse),
    );
    const fixture = TestBed.createComponent(BedBoardComponent);
    const board = fixture.componentInstance;
    board.openPrecautions(occupant());
    board.discontinue({ id: 'i1' } as IsolationPrecautionResponse);
    answerReasonDialog(fixture, '  Culture negative ');

    const [, payload] = isolationSpy.discontinuePrecaution.calls.mostRecent().args;
    expect(payload.discontinuationReason).toBe('Culture negative');
    expect(reasonDialog(fixture)).toBeNull();
  });

  // QA D1209 / D1201 (round 23, REGRESSION of the D1201 fix): the reason
  // dialog opened from inside the still-open Précautions dialog was painted
  // UNDER it (the bed board's `.modal` is z-index 1001, the shared dialog's
  // backdrop 1000), so "Lever" could not be clicked. The D1201 spec called
  // `discontinue()` and `button.click()` and never saw it. These click with
  // the mouse (testing/mouse-click.ts: the element under the button's centre).
  it('D1209: "Lever" in the open Précautions dialog opens the reason ON TOP; a mouse lifts the precaution', () => {
    const precaution = {
      id: 'i1',
      precautionType: 'CONTACT',
      reason: 'MRSA',
    } as IsolationPrecautionResponse;
    isolationSpy.getActiveForPatient.and.returnValue(of([precaution]));
    isolationSpy.discontinuePrecaution.and.returnValue(of(precaution));
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    fixture.componentInstance.openPrecautions(occupant());
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    mouseClick(host.querySelector<HTMLElement>('.precaution-list .btn-link.danger')!);
    fixture.detectChanges();

    expect(fixture.componentInstance.showPrecautionModal())
      .withContext('the Précautions dialog stays open underneath')
      .toBeTrue();
    const dialog = reasonDialog(fixture)!;
    expect(dialog.contains(document.activeElement))
      .withContext('focus is in the reason')
      .toBeTrue();
    const field = dialog.querySelector<HTMLTextAreaElement>(
      '[data-testid="reason-dialog-reason"]',
    )!;
    mouseClick(field);
    field.value = 'Culture negative';
    field.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    mouseClick(dialog.querySelector<HTMLElement>('[data-testid="reason-dialog-confirm"]')!);
    fixture.detectChanges();

    expect(isolationSpy.discontinuePrecaution).toHaveBeenCalledWith('i1', {
      discontinuationReason: 'Culture negative',
    });
    expect(reasonDialog(fixture)).toBeNull();
  });

  it('D1209: the reason dialog over Précautions takes the keyboard; Escape closes only the reason', () => {
    isolationSpy.getActiveForPatient.and.returnValue(
      of([{ id: 'i1', precautionType: 'CONTACT' } as IsolationPrecautionResponse]),
    );
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    fixture.componentInstance.openPrecautions(occupant());
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const lift = host.querySelector<HTMLElement>('.precaution-list .btn-link.danger')!;
    lift.focus();
    mouseClick(lift);
    fixture.detectChanges();
    const dialog = reasonDialog(fixture)!;
    (document.activeElement as HTMLElement).dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }),
    );
    fixture.detectChanges();
    expect(reasonDialog(fixture)).withContext('the reason closed').toBeNull();
    expect(dialog.isConnected).toBeFalse();
    expect(fixture.componentInstance.showPrecautionModal())
      .withContext('the Précautions dialog underneath stays open')
      .toBeTrue();
  });

  // QA D1219 (round 23): both buttons of the transfer-cancel dialog read
  // "Annuler"; the confirm now names the action and the dismiss reads "Retour".
  it('D1219: the transfer-cancel dialog labels its two buttons differently and a mouse confirms it', () => {
    const order = { id: 't1', patientName: 'A' } as unknown as TransferOrderResponse;
    transferSpy.cancelTransfer.and.returnValue(of(order));
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    fixture.componentInstance.cancelTransfer(order);
    const dialog = reasonDialog(fixture)!;
    const cancel = dialog.querySelector<HTMLElement>('[data-testid="reason-dialog-cancel"]')!;
    const confirm = dialog.querySelector<HTMLElement>('[data-testid="reason-dialog-confirm"]')!;
    expect(cancel.textContent!.trim()).toBe('COMMON.BACK');
    expect(confirm.textContent!.trim()).toBe('BED_BOARD.TRANSFER_CANCEL_CONFIRM');
    const field = dialog.querySelector<HTMLTextAreaElement>(
      '[data-testid="reason-dialog-reason"]',
    )!;
    field.value = 'Bed no longer needed';
    field.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    mouseClick(confirm);
    fixture.detectChanges();
    expect(transferSpy.cancelTransfer).toHaveBeenCalled();
  });

  // ── Transfers (item 30) ────────────────────────────────────────────

  it('loads the transfer worklist on init', () => {
    component.ngOnInit();
    expect(transferSpy.getPending).toHaveBeenCalled();
  });

  it('a hospital admin sees the board but neither the worklist nor the clinical actions (D88)', () => {
    roleCtx.set({ roles: ['ROLE_HOSPITAL_ADMIN'] });
    const admin = TestBed.createComponent(BedBoardComponent).componentInstance;
    admin.ngOnInit();
    expect(boardSpy.getBoard).toHaveBeenCalled();
    expect(transferSpy.getPending).not.toHaveBeenCalled();
    expect(admin.canTransfer).toBeFalse();
    expect(admin.canManagePrecautions).toBeFalse();
  });

  it('a multi-role session acting as hospital admin never asks for the worklist (D229)', () => {
    // The session lists every held role, but the token from the role picker
    // carries only ROLE_HOSPITAL_ADMIN, which /transfers/pending refuses.
    roleCtx.set({ roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_NURSE'], activeRole: null });
    authSpy.getRoles.and.returnValue(['ROLE_HOSPITAL_ADMIN']);
    const admin = TestBed.createComponent(BedBoardComponent).componentInstance;
    admin.ngOnInit();
    expect(transferSpy.getPending).not.toHaveBeenCalled();
    expect(admin.canTransfer).toBeFalse();
  });

  it('a multi-role session pinned to hospital admin never asks for the worklist (D229)', () => {
    roleCtx.set({
      roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_NURSE'],
      activeRole: 'ROLE_HOSPITAL_ADMIN',
    });
    authSpy.getRoles.and.returnValue(['ROLE_HOSPITAL_ADMIN', 'ROLE_NURSE']);
    TestBed.createComponent(BedBoardComponent).componentInstance.ngOnInit();
    expect(transferSpy.getPending).not.toHaveBeenCalled();
  });

  it('a refused worklist read is not reported as a load failure (D188)', () => {
    transferSpy.getPending.and.returnValue(throwError(() => ({ status: 403 })));
    component.ngOnInit();
    expect(component.pendingTransfers()).toEqual([]);
    expect(toastSpy.error).not.toHaveBeenCalled();
  });

  it('stacks the transfer dialog above its backdrop so its buttons take clicks (D133)', () => {
    const fixture = TestBed.createComponent(BedBoardComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    fixture.componentInstance.showTransferModal.set(true);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const backdrop = el.querySelector('.modal-backdrop') as HTMLElement;
    const dialog = el.querySelector('.modal') as HTMLElement;
    expect(getComputedStyle(dialog).position).toBe('fixed');
    expect(Number(getComputedStyle(dialog).zIndex)).toBeGreaterThan(
      Number(getComputedStyle(backdrop).zIndex),
    );
    fixture.nativeElement.remove();
  });

  it('offers only free beds as destinations', () => {
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              rooms: [
                {
                  roomNumber: '101',
                  beds: [
                    bed({ bedId: 'free' }),
                    bed({ bedId: 'cot', bedType: 'Berceau' }),
                    bed({ bedId: 'taken', status: 'OCCUPIED' }),
                  ],
                },
              ],
            }),
          ],
        }),
      ),
    );
    component.ngOnInit();

    component.transferTarget.set({ ...occupant(), infant: false });
    expect(component.destinationOptions().map((o) => o.bedId)).toEqual(['free']);
    component.transferTarget.set({ ...occupant(), infant: null });
    expect(component.destinationOptions().map((o) => o.bedId)).toEqual(['free', 'cot']);
    component.transferTarget.set({ ...occupant(), infant: true });
    expect(component.destinationOptions().map((o) => o.bedId)).toEqual(['free', 'cot']);
  });

  it('offers only the beds /beds/available?patientId= allows for that patient (D651)', () => {
    // QA D651: NURSE_A clicked 'Transférer' for a man and was offered the
    // maternity beds MATA M1–M3, which the server then refused.
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              wardName: 'Maternité A',
              rooms: [{ roomNumber: '1', beds: [bed({ bedId: 'm1', bedNumber: 'M1' })] }],
            }),
            ward({
              wardId: 'w2',
              wardName: 'Médecine',
              wardType: 'GENERAL',
              rooms: [{ roomNumber: '2', beds: [bed({ bedId: 'g1', bedNumber: 'G1' })] }],
            }),
          ],
        }),
      ),
    );
    bedSpy.getAvailableBeds.and.returnValue(of([{ id: 'g1' } as BedResponse]));
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    fixture.componentInstance.openTransfer(occupant({ patientId: 'man-1' }));
    fixture.detectChanges();

    expect(bedSpy.getAvailableBeds).toHaveBeenCalledWith('man-1');
    const select = (fixture.nativeElement as HTMLElement).querySelector(
      '#transfer-destination',
    ) as HTMLSelectElement;
    const offered = Array.from(select.options)
      .map((o) => o.value)
      .filter((v) => v !== '');
    expect(offered).toEqual(['g1']);
  });

  it('R103-04: a baby is offered the server order, a maternity cot before an adult maternity bed', () => {
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              wardId: 'w3',
              wardName: 'Paediatrics',
              wardType: 'PEDIATRIC',
              rooms: [{ roomNumber: '3', beds: [bed({ bedId: 'p1', bedNumber: 'P1' })] }],
            }),
            ward({
              wardId: 'w1',
              wardName: 'Maternity A',
              wardType: 'MATERNITY',
              rooms: [
                {
                  roomNumber: '1',
                  beds: [
                    bed({ bedId: 'm-adult', bedNumber: 'A1' }),
                    bed({ bedId: 'm-cot', bedNumber: 'C1', bedType: 'Cot' }),
                  ],
                },
              ],
            }),
          ],
        }),
      ),
    );
    bedSpy.getAvailableBeds.and.returnValue(
      of([
        { id: 'm-cot', wardType: 'MATERNITY' },
        { id: 'm-adult', wardType: 'MATERNITY' },
        { id: 'p1', wardType: 'PEDIATRIC' },
      ] as BedResponse[]),
    );
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    fixture.componentInstance.openTransfer(occupant({ patientId: 'baby-1', infant: true }));
    fixture.detectChanges();

    const select = (fixture.nativeElement as HTMLElement).querySelector(
      '#transfer-destination',
    ) as HTMLSelectElement;
    const offered = Array.from(select.options)
      .map((o) => o.value)
      .filter((v) => v !== '');
    expect(offered).toEqual(['m-cot', 'm-adult', 'p1']);
  });

  it('excludes a bed another transfer is already on its way to', () => {
    // The backend refuses it, so offering it would be an error waiting.
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [ward({ rooms: [{ roomNumber: '101', beds: [bed({ bedId: 'spoken' })] }] })],
        }),
      ),
    );
    transferSpy.getPending.and.returnValue(of([transferOrder({ toBedId: 'spoken' })]));
    component.ngOnInit();

    expect(component.destinationOptions()).toEqual([]);
  });

  it('will not submit a transfer with no destination or no reason', () => {
    component.openTransfer(occupant());
    expect(component.transferSubmittable).toBeFalse();

    component.transferForm.toBedId = 'b2';
    expect(component.transferSubmittable).toBeFalse();

    component.transferForm.reason = 'Closer observation';
    expect(component.transferSubmittable).toBeTrue();
  });

  it('warns before submitting when the destination cannot contain an airborne case', () => {
    // The operator is told up front rather than meeting a server refusal.
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              isolationCapable: false,
              rooms: [{ roomNumber: '101', beds: [bed({ bedId: 'general' })] }],
            }),
          ],
        }),
      ),
    );
    component.ngOnInit();
    component.openTransfer(occupant({ requiresIsolationWard: true }));
    component.transferForm.toBedId = 'general';
    component.transferForm.reason = 'Needs theatre';

    expect(component.destinationNeedsOverride()).toBeTrue();
    // Blocked until the override is acknowledged AND explained.
    expect(component.transferSubmittable).toBeFalse();
    component.transferForm.isolationOverride = true;
    expect(component.transferSubmittable).toBeFalse();
    component.transferForm.isolationOverrideReason = 'No isolation bed free';
    expect(component.transferSubmittable).toBeTrue();
  });

  it('does not warn when the destination is an isolation ward', () => {
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              isolationCapable: true,
              rooms: [{ roomNumber: '201', beds: [bed({ bedId: 'iso' })] }],
            }),
          ],
        }),
      ),
    );
    component.ngOnInit();
    component.openTransfer(occupant({ requiresIsolationWard: true }));
    component.transferForm.toBedId = 'iso';

    expect(component.destinationNeedsOverride()).toBeFalse();
  });

  it('sends the override and its reason when one is needed', () => {
    boardSpy.getBoard.and.returnValue(
      of(
        board({
          wards: [
            ward({
              isolationCapable: false,
              rooms: [{ roomNumber: '101', beds: [bed({ bedId: 'general' })] }],
            }),
          ],
        }),
      ),
    );
    transferSpy.requestTransfer.and.returnValue(of(transferOrder()));
    component.ngOnInit();
    component.openTransfer(occupant({ requiresIsolationWard: true }));
    component.transferForm.toBedId = 'general';
    component.transferForm.reason = 'Needs theatre';
    component.transferForm.isolationOverride = true;
    component.transferForm.isolationOverrideReason = 'No isolation bed free';
    component.submitTransfer();

    const [sent] = transferSpy.requestTransfer.calls.mostRecent().args;
    expect(sent.isolationOverride).toBeTrue();
    expect(sent.isolationOverrideReason).toBe('No isolation bed free');
  });

  it('does not send an override when the destination is fine', () => {
    transferSpy.requestTransfer.and.returnValue(of(transferOrder()));
    component.ngOnInit();
    component.openTransfer(occupant());
    component.transferForm.toBedId = 'b2';
    component.transferForm.reason = 'Closer observation';
    component.submitTransfer();

    const [sent] = transferSpy.requestTransfer.calls.mostRecent().args;
    expect(sent.isolationOverride).toBeUndefined();
    expect(sent.isolationOverrideReason).toBeUndefined();
  });

  it('QA D631: a refused transfer shows the server reason, a crash keeps the generic text', () => {
    const reason = 'Un transfert est déjà en attente pour cette admission.';
    transferSpy.requestTransfer.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 400, error: { message: reason } })),
    );
    component.ngOnInit();
    component.openTransfer(occupant());
    component.transferForm.toBedId = 'b2';
    component.transferForm.reason = 'Closer observation';
    component.submitTransfer();
    expect(toastSpy.error).toHaveBeenCalledWith(reason);

    transferSpy.requestTransfer.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500, error: { message: 'NPE at x' } })),
    );
    component.openTransfer(occupant());
    component.transferForm.toBedId = 'b2';
    component.transferForm.reason = 'Closer observation';
    component.submitTransfer();
    expect(toastSpy.error).toHaveBeenCalledWith('BED_BOARD.TRANSFER_ERROR');
  });

  it('reloads both the board and the worklist after a transfer is ordered', () => {
    // A transfer changes the grid AND the set of held beds.
    transferSpy.requestTransfer.and.returnValue(of(transferOrder()));
    component.ngOnInit();
    component.openTransfer(occupant());
    component.transferForm.toBedId = 'b2';
    component.transferForm.reason = 'Closer observation';
    component.submitTransfer();

    expect(boardSpy.getBoard).toHaveBeenCalledTimes(2);
    expect(transferSpy.getPending).toHaveBeenCalledTimes(2);
  });

  it('carries out a waiting transfer', () => {
    transferSpy.completeTransfer.and.returnValue(of(transferOrder({ status: 'COMPLETED' })));
    component.completeTransfer(transferOrder());
    expect(transferSpy.completeTransfer).toHaveBeenCalledWith('t1', {});
  });

  it('cancelling a transfer asks the reason in the shared dialog; blank sends nothing', () => {
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.componentInstance.cancelTransfer(transferOrder());
    expect(reasonDialog(fixture)).not.toBeNull();
    answerReasonDialog(fixture, '');
    expect(transferSpy.cancelTransfer).not.toHaveBeenCalled();
  });

  it('passes the cancellation reason through', () => {
    transferSpy.cancelTransfer.and.returnValue(of(transferOrder({ status: 'CANCELLED' })));
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.componentInstance.cancelTransfer(transferOrder());
    answerReasonDialog(fixture, 'Patient improved');

    const [, sent] = transferSpy.cancelTransfer.calls.mostRecent().args;
    expect(sent.cancellationReason).toBe('Patient improved');
    expect(reasonDialog(fixture)).toBeNull();
  });

  it('titles the precautions dialog without a literal "null" when the name is unknown', () => {
    // The title is a translate param; ngx-translate prints a null param as
    // "null" and leaves "{{name}}" for an undefined one, so the template
    // passes an empty string for a patient with no name on file.
    TestBed.inject(TranslateService).setTranslation('en', {
      BED_BOARD: { PRECAUTIONS_FOR: 'Isolation precautions — {{name}}' },
    });
    TestBed.inject(TranslateService).use('en');
    const fixture = TestBed.createComponent(BedBoardComponent);
    fixture.detectChanges();
    fixture.componentInstance.openPrecautions(occupant({ patientName: null }));
    fixture.detectChanges();

    const title = (fixture.nativeElement as HTMLElement)
      .querySelector('[role="dialog"] h2')
      ?.textContent?.trim();
    expect(title).toBe('Isolation precautions —');
  });

  // QA D1135 / D1106 (NOT_FIXED r19, r20): the occupancy tile read "16.7%"
  // in French and Spanish.
  for (const [lang, expected] of [
    ['fr', '16,7 %'],
    ['es', '16,7 %'],
    ['en', '16.7%'],
  ]) {
    it(`shows the occupancy in the reader's notation (${lang}: ${expected})`, () => {
      localStorage.setItem('lang', lang);
      resetStoredLangForTests();
      try {
        boardSpy.getBoard.and.returnValue(
          of(board({ census: { ...board().census, occupancyRate: 16.7 } })),
        );
        const fixture = TestBed.createComponent(BedBoardComponent);
        fixture.detectChanges();
        const values = Array.from(
          (fixture.nativeElement as HTMLElement).querySelectorAll('.census-value'),
        ).map((e) => e.textContent?.trim());
        expect(values).toContain(expected);
      } finally {
        localStorage.removeItem('lang');
        resetStoredLangForTests();
      }
    });
  }
});
