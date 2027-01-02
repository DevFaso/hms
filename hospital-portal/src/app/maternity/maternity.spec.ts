import { fakeAsync, tick } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { expectKeyboardModal } from '../testing/modal-dialog-keyboard';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import fr from '../../assets/i18n/fr.json';
import en from '../../assets/i18n/en.json';

import { MaternityComponent, historyFormProblem } from './maternity';
import {
  MaternityService,
  MaternalHistoryRequest,
  MaternalHistoryResponse,
} from '../services/maternity.service';
import { ObgynReferralService } from '../services/obgyn-referral.service';
import { PatientService } from '../services/patient.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { isSubmitBlocked } from '../shared/forms/submit-guard.testing';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The maternity page's tab strip: which tabs a role sees, where it lands and
 * what it loads on open. Asserted through the rendered DOM in French (the #661
 * shape), so a tab label only counts once it reads translated.
 */
describe('MaternityComponent — tabs', () => {
  let fixture: ComponentFixture<MaternityComponent>;
  let maternity: jasmine.SpyObj<MaternityService>;
  let referrals: jasmine.SpyObj<ObgynReferralService>;
  let roleCtx: RoleContextStub;

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  /** The page's own tab strip: the first filter bar (the board has a second). */
  const tabButtons = (): HTMLElement[] =>
    Array.from(host().querySelector('.filter-bar')?.querySelectorAll('.tab-btn') ?? []);
  const tabs = (): string[] => tabButtons().map((el) => el.textContent?.trim() ?? '');
  const activeTab = (): string =>
    tabButtons()
      .find((el) => el.classList.contains('active'))
      ?.textContent?.trim() ?? '';

  function create(roles: string[]): void {
    roleCtx.set({ roles });
    fixture = TestBed.createComponent(MaternityComponent);
    fixture.detectChanges();
  }

  beforeEach(() => {
    const emptyPage = of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 });
    maternity = jasmine.createSpyObj<MaternityService>('MaternityService', [
      'highRisk',
      'pendingReview',
      'specialistReferral',
      'psychosocialConcerns',
      'search',
    ]);
    maternity.highRisk.and.returnValue(emptyPage);
    maternity.search.and.returnValue(emptyPage);
    referrals = jasmine.createSpyObj<ObgynReferralService>('ObgynReferralService', [
      'summary',
      'byHospital',
      'assignedTo',
      'awaiting',
    ]);
    const patients = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patients.list.and.returnValue(of([]));
    const auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'getHospitalId',
      'getUserProfile',
    ]);
    roleCtx = roleContextStub({ superAdmin: false, hospitalId: 'h-1', roles: [] });

    TestBed.configureTestingModule({
      imports: [MaternityComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: MaternityService, useValue: maternity },
        { provide: ObgynReferralService, useValue: referrals },
        { provide: PatientService, useValue: patients },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
        { provide: RoleContextService, useValue: roleCtx },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      MATERNITY: {
        TITLE: 'Maternité',
        BOARD_TAB: 'Tableau',
        REFERRALS_TAB: 'Références',
        ULTRASOUND_TAB: 'Échographies',
        BIRTH_PLANS_TAB: 'Projets de naissance',
        PRENATAL_TAB: 'Prénatal',
        LABOR_TAB: 'Travail',
        POSTPARTUM_TAB: 'Post-partum',
      },
    });
  });

  it('renders the cancelled referral count beside its label', () => {
    create(['ROLE_MIDWIFE']);
    const c = fixture.componentInstance;
    c.activeTab.set('referrals');
    c.summary.set({
      submitted: 1,
      acknowledged: 2,
      inProgress: 3,
      completed: 4,
      cancelled: 7,
      overdue: 5,
    });
    fixture.detectChanges();
    const item = Array.from(host().querySelectorAll('.summary-item')).find((el) =>
      el.textContent?.includes('MATERNITY.SUM_CANCELLED'),
    );
    expect(item?.querySelector('.summary-value')?.textContent?.trim()).toBe('7');
  });

  it('QA r117: a board that could not be read says so with « Réessayer », never « no record in this list »', () => {
    maternity.search.and.returnValue(throwError(() => ({ status: 504 })));
    create(['ROLE_MIDWIFE']);
    const shown = (id: string) => host().querySelector(`[data-testid="${id}"]`);
    expect(shown('board-load-failed')).not.toBeNull();
    expect(shown('board-empty-title')).toBeNull();
    expect(shown('board-record-count')).toBeNull();

    maternity.search.and.returnValue(
      of({
        content: [{ id: 'm-1', patientId: 'p-1' }],
        totalElements: 1,
        totalPages: 1,
        number: 0,
        size: 20,
      }) as never,
    );
    (shown('board-load-failed')!.querySelector('button') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(shown('board-load-failed')).toBeNull();
    expect(fixture.componentInstance.histories().map((h) => h.id)).toEqual(['m-1']);

    // A refresh that fails keeps the same view's rows, marked; never the empty state.
    maternity.search.and.returnValue(throwError(() => ({ status: 504 })));
    fixture.componentInstance.loadBoard(false);
    fixture.detectChanges();
    expect(shown('board-load-failed')).not.toBeNull();
    expect(fixture.componentInstance.histories().length).toBe(1);
    expect(shown('board-empty-title')).toBeNull();
  });

  it('r101 follow-up: a worklist tab never reads the board while the history form shows a day the field refuses', () => {
    create(['ROLE_MIDWIFE']);
    const c = fixture.componentInstance;
    c.openCreateHistory();
    fixture.detectChanges();
    const input = host().querySelector<HTMLInputElement>('#history-lmp')!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    const before = maternity.highRisk.calls.count();
    c.setWorklist('high-risk');
    expect(maternity.highRisk.calls.count()).toBe(before);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    type(input, '01/02/2026');
    c.setWorklist('high-risk');
    expect(maternity.highRisk.calls.count()).toBe(before + 1);
  });

  it('r94: the default board shows all histories rather than an empty risk subset', () => {
    create(['ROLE_NURSE']);
    expect(fixture.componentInstance.worklist()).toBe('all');
    expect(maternity.search).toHaveBeenCalled();
    fixture.componentInstance.setWorklist('high-risk');
    expect(fixture.componentInstance.worklist()).toBe('high-risk');
    expect(maternity.highRisk).toHaveBeenCalled();
  });

  it('identifies an empty selected worklist without claiming the hospital has no histories', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    create(['ROLE_NURSE']);
    fixture.componentInstance.setWorklist('high-risk');
    fixture.detectChanges();
    // QA r81 D4107: the empty list names the open list (« Haut risque »), not « Aucun antécédent maternel ».
    expect(host().querySelector('.empty-state h3')?.textContent?.trim()).toBe(
      'Aucun dossier dans la liste « Haut risque »',
    );
  });

  it('QA r81 D4107: an empty list says how many records « Tous » holds', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    maternity.search.and.returnValue(
      of({ content: [], totalElements: 3, totalPages: 3, number: 0, size: 1 }),
    );
    create(['ROLE_NURSE']);
    fixture.componentInstance.setWorklist('high-risk');
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="board-empty-hint"]')?.textContent?.trim()).toBe(
      '3 dossiers dans « Tous » : choisissez une autre liste ci-dessus.',
    );
  });

  it('uses singular and plural worklist counts for the selected language', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.setTranslation('en', en);
    create(['ROLE_NURSE']);
    for (const [language, count, expected] of [
      ['fr', 0, '0 dossier'],
      ['fr', 1, '1 dossier'],
      ['fr', 2, '2 dossiers'],
      ['en', 0, '0 records'],
      ['en', 1, '1 record'],
      ['en', 2, '2 records'],
    ] as const) {
      translate.use(language);
      fixture.componentInstance.boardTotal.set(count);
      fixture.detectChanges();
      expect(host().querySelector('[data-testid="board-record-count"]')?.textContent?.trim()).toBe(
        expected,
      );
    }
  });

  it('shows server totals beyond the current page and never requests restricted nurse counts', () => {
    maternity.highRisk.and.returnValue(
      of({ content: [], totalElements: 42, totalPages: 3, number: 0, size: 1 }),
    );
    maternity.psychosocialConcerns.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 1 }),
    );
    maternity.search.and.returnValue(
      of({ content: [], totalElements: 70, totalPages: 4, number: 0, size: 1 }),
    );
    create(['ROLE_NURSE']);
    expect(
      Array.from(host().querySelectorAll('.worklist-count')).map((el) => el.textContent?.trim()),
    ).toEqual(['42', '0', '70']);
    expect(maternity.highRisk).toHaveBeenCalledWith('h-1', 0, 1);
    expect(maternity.pendingReview).not.toHaveBeenCalled();
    expect(maternity.specialistReferral).not.toHaveBeenCalled();
    fixture.componentInstance.boardSearch.set('no matching name');
    fixture.detectChanges();
    expect(fixture.componentInstance.boardCounts.values()['high-risk']).toBe(42);
  });

  it('overdue, urgency and status filters narrow referral rows without changing the source', () => {
    create(['ROLE_MIDWIFE']);
    const cmp = fixture.componentInstance;
    cmp.referrals.set([
      { id: 'a', status: 'SUBMITTED', urgency: 'URGENT', slaDueAt: '2020-01-01T00:00:00Z' },
      { id: 'b', status: 'COMPLETED', urgency: 'URGENT', slaDueAt: '2020-01-01T00:00:00Z' },
    ]);
    cmp.overdueOnly.set(true);
    cmp.referralUrgency.set('URGENT');
    cmp.referralStatus.set('SUBMITTED');
    expect(cmp.visibleReferrals().map((row) => row.id)).toEqual(['a']);
    expect(cmp.referrals().length).toBe(2);
    expect(cmp.overdueMinutes(cmp.referrals()[0])).toBeGreaterThan(0);
  });

  it('gives a receptionist the prenatal tab alone, and loads nothing it would be refused', () => {
    create(['ROLE_RECEPTIONIST']);
    expect(host().querySelector('h1')?.textContent?.trim()).toBe('Maternité');
    expect(tabs()).toEqual(['Prénatal']);
    expect(activeTab()).toBe('Prénatal');
    expect(host().querySelector('app-prenatal-tab')).not.toBeNull();
    expect(maternity.highRisk).not.toHaveBeenCalled();
    expect(referrals.summary).not.toHaveBeenCalled();
  });

  it('gives a nurse every tab but ultrasound, landing on the board', () => {
    create(['ROLE_NURSE']);
    expect(tabs()).toEqual([
      'Tableau',
      'Références',
      'Projets de naissance',
      'Prénatal',
      'Travail',
      'Post-partum',
    ]);
    expect(activeTab()).toBe('Tableau');
    expect(maternity.search).toHaveBeenCalledWith('h-1', { page: 0, size: 20 });
    // Referral data waits for its tab.
    expect(referrals.summary).not.toHaveBeenCalled();
  });

  it('the labour board link (?tab=labor) lands on the labour tab, for a role that has it only', () => {
    TestBed.inject(ActivatedRoute).snapshot.queryParams = { tab: 'labor' };
    create(['ROLE_MIDWIFE']);
    expect(activeTab()).toBe('Travail');
    expect(host().querySelector('app-labor-tab')).not.toBeNull();
  });

  it('?tab=labor gives a receptionist nothing more than her prenatal tab', () => {
    TestBed.inject(ActivatedRoute).snapshot.queryParams = { tab: 'labor' };
    create(['ROLE_RECEPTIONIST']);
    expect(tabs()).toEqual(['Prénatal']);
    expect(activeTab()).toBe('Prénatal');
    expect(host().querySelector('app-labor-tab')).toBeNull();
  });

  it('gives a midwife the ultrasound tab and renders it on click', () => {
    create(['ROLE_MIDWIFE']);
    expect(tabs()).toContain('Échographies');
    const ultrasound = tabButtons().find((b) => b.textContent?.trim() === 'Échographies')!;
    ultrasound.click();
    fixture.detectChanges();
    expect(activeTab()).toBe('Échographies');
    expect(host().querySelector('app-ultrasound-tab')).not.toBeNull();
  });

  describe('keyboard modals (QA D1004)', () => {
    afterEach(() => (fixture.nativeElement as HTMLElement).remove());

    it('"Nouvel historique": focus moves in, Escape closes, focus returns', () => {
      create(['ROLE_MIDWIFE']);
      document.body.appendChild(fixture.nativeElement);
      const opener = host().querySelector<HTMLElement>('.page-actions .btn-primary')!;
      expectKeyboardModal(fixture, opener);
    });

    it('"Nouvelle orientation OB/GYN": focus moves in, Escape closes, focus returns', () => {
      referrals.summary.and.returnValue(of(null) as never);
      referrals.byHospital.and.returnValue(
        of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 }) as never,
      );
      create(['ROLE_MIDWIFE']);
      document.body.appendChild(fixture.nativeElement);
      tabButtons()
        .find((b) => b.textContent?.trim() === 'Références')!
        .click();
      fixture.detectChanges();
      const opener = host().querySelector<HTMLElement>('.page-actions .btn-primary')!;
      expectKeyboardModal(fixture, opener);
    });
  });
});

/**
 * QA D826 (round-13 re-test): "Nouvel historique" for a patient who already
 * has a maternal history ended on the server's English 400. The form now finds
 * her current history when she is picked and offers to open it, and a 409 from
 * a race shows the French reason and the same offer.
 */
describe('MaternityComponent — new history for a patient who already has one (QA D826)', () => {
  let fixture: ComponentFixture<MaternityComponent>;
  let maternity: jasmine.SpyObj<MaternityService>;
  let toast: jasmine.SpyObj<ToastService>;
  const existing = {
    id: 'mh-1',
    patientId: 'p-fatimata',
    hospitalId: 'h-1',
    obstetricHistory: { gravida: 2, para: 1 },
  } as unknown as MaternalHistoryResponse;
  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const notice = (): HTMLElement | null => host().querySelector('[data-testid="history-exists"]');
  const heldElsewhere = (): HTMLElement | null =>
    host().querySelector('[data-testid="history-held-elsewhere"]');
  const saveButton = (): HTMLButtonElement =>
    host().querySelector('.modal-actions .btn-primary') as HTMLButtonElement;

  beforeEach(() => {
    const emptyPage = of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 });
    maternity = jasmine.createSpyObj<MaternityService>('MaternityService', [
      'highRisk',
      'search',
      'currentForPatient',
      'create',
    ]);
    maternity.highRisk.and.returnValue(emptyPage);
    maternity.search.and.returnValue(emptyPage);
    const patients = jasmine.createSpyObj<PatientService>('PatientService', [
      'list',
      'search',
      'lookup',
    ]);
    patients.list.and.returnValue(of([]));
    patients.search.and.returnValue(of([]));
    patients.lookup.and.returnValue(of([]));
    const auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'getHospitalId',
      'getUserProfile',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['error', 'success']);
    TestBed.configureTestingModule({
      imports: [MaternityComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: MaternityService, useValue: maternity },
        {
          provide: ObgynReferralService,
          useValue: jasmine.createSpyObj('ObgynReferralService', ['summary']),
        },
        { provide: PatientService, useValue: patients },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_MIDWIFE'],
          }),
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    fixture = TestBed.createComponent(MaternityComponent);
    fixture.detectChanges();
    fixture.componentInstance.openCreateHistory();
    fixture.detectChanges();
  });

  it('picking a patient who has a history offers to open it, in French, and holds the create', () => {
    maternity.currentForPatient.and.returnValue(of(existing));

    fixture.componentInstance.onHistoryPatientPicked({ id: 'p-fatimata' } as never);
    fixture.detectChanges();

    expect(maternity.currentForPatient).toHaveBeenCalledWith('p-fatimata');
    expect(notice()?.textContent).toContain('Cette patiente a déjà un historique maternel');
    expect(notice()?.textContent).toContain('Ouvrir et mettre à jour l’historique');
    expect(isSubmitBlocked(saveButton())).toBeTrue();

    (notice()!.querySelector('button') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(fixture.componentInstance.editingHistoryId()).toBe('mh-1');
    expect(fixture.componentInstance.historyForm.obstetricHistory?.gravida).toBe(2);
    expect(notice()).toBeNull();
  });

  it('QA D1005: the due date follows the LMP and the gestational age is shown', () => {
    // Today is pinned: the gestational age is only shown for a pregnancy still
    // in progress, so a real clock loses it once 20 May 2026 is too far back.
    jasmine.clock().install();
    try {
      jasmine.clock().mockDate(new Date(2026, 10, 7, 12, 0));
      const page = fixture.componentInstance;
      // Through the field, as the midwife types it (the page is OnPush).
      const lmp = host().querySelector('#history-lmp') as HTMLInputElement;
      lmp.value = '2026-05-20';
      lmp.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      expect(page.historyForm.menstrualHistory?.estimatedDueDate).toBe('2027-02-24');
      expect(host().querySelector('[data-testid="history-ga"]')).not.toBeNull();
      // A due date the midwife typed herself is kept when the LMP changes.
      page.historyForm.menstrualHistory!.estimatedDueDate = '2027-03-01';
      page.onLmpChange('2026-05-21');
      expect(page.historyForm.menstrualHistory?.estimatedDueDate).toBe('2027-03-01');
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('a patient with no history (404) keeps the create open', () => {
    maternity.currentForPatient.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 404 })),
    );

    fixture.componentInstance.onHistoryPatientPicked({ id: 'p-new' } as never);
    fixture.detectChanges();

    expect(notice()).toBeNull();
    expect(isSubmitBlocked(saveButton())).toBeFalse();
  });

  it('QA D1082: a patient with no history (204, a null body) keeps the create open', () => {
    maternity.currentForPatient.and.returnValue(of(null));

    fixture.componentInstance.onHistoryPatientPicked({ id: 'p-new' } as never);
    fixture.detectChanges();

    expect(notice()).toBeNull();
    expect(isSubmitBlocked(saveButton())).toBeFalse();
  });

  it('QA D1067: the history list shows a delivered woman as delivered, never a running term', () => {
    const page = fixture.componentInstance;
    const lmp = new Date();
    lmp.setDate(lmp.getDate() - 39 * 7 - 1);
    const pad = (n: number) => String(n).padStart(2, '0');
    const base = {
      ...existing,
      menstrualHistory: {
        lastMenstrualPeriod: `${lmp.getFullYear()}-${pad(lmp.getMonth() + 1)}-${pad(lmp.getDate())}`,
      },
    };
    expect(page.gestationalAgeOf(base)).not.toBeNull();
    const delivered = { ...base, deliveredAt: '2026-10-30T17:12:00' };
    expect(page.gestationalAgeOf(delivered)).toBeNull();
    expect(page.deliveredAtOf(delivered)).toBe('2026-10-30T17:12:00');
    expect(page.deliveredAtOf(base)).toBeNull();
  });

  it('a 409 on save shows the French reason, never the English server text, and the offer', () => {
    maternity.currentForPatient.and.returnValues(
      throwError(() => new HttpErrorResponse({ status: 404 })),
      of(existing),
    );
    maternity.create.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 409,
            error: { message: 'Maternal history already exists for patient.', field: 'patientId' },
          }),
      ),
    );
    fixture.componentInstance.onHistoryPatientPicked({ id: 'p-fatimata' } as never);

    fixture.componentInstance.submitHistory();
    fixture.detectChanges();

    expect(toast.error).toHaveBeenCalledWith(
      jasmine.stringContaining('Cette patiente a déjà un historique maternel'),
    );
    expect(toast.error).not.toHaveBeenCalledWith(jasmine.stringContaining('already exists'));
    expect(notice()).not.toBeNull();
  });

  it('a current history held by another facility is never offered for edit: notice, Save disabled', () => {
    maternity.currentForPatient.and.returnValue(of({ ...existing, hospitalId: 'h-2' }));

    fixture.componentInstance.onHistoryPatientPicked({ id: 'p-fatimata' } as never);
    fixture.detectChanges();

    expect(notice()).toBeNull();
    expect(heldElsewhere()?.textContent).toContain('détenu par un autre établissement');
    expect(heldElsewhere()?.querySelector('button')).toBeNull();
    expect(isSubmitBlocked(saveButton())).toBeTrue();

    fixture.componentInstance.submitHistory();
    expect(maternity.create).not.toHaveBeenCalled();
  });

  it('a 409 whose lookup finds nothing readable (404) says the history is held elsewhere, and holds Save', () => {
    maternity.currentForPatient.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 404 })),
    );
    maternity.create.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 409,
            error: { message: 'Maternal history already exists for patient.', field: 'patientId' },
          }),
      ),
    );
    fixture.componentInstance.onHistoryPatientPicked({ id: 'p-fatimata' } as never);
    fixture.detectChanges();
    expect(isSubmitBlocked(saveButton())).toBeFalse();

    fixture.componentInstance.submitHistory();
    fixture.detectChanges();

    expect(toast.error).toHaveBeenCalledWith(
      jasmine.stringContaining('détenu par un autre établissement'),
    );
    expect(toast.error).not.toHaveBeenCalledWith(jasmine.stringContaining('Ouvrez-le'));
    expect(notice()).toBeNull();
    expect(heldElsewhere()).not.toBeNull();
    expect(isSubmitBlocked(saveButton())).toBeTrue();

    fixture.componentInstance.submitHistory();
    expect(maternity.create).toHaveBeenCalledTimes(1);
  });

  it('a 409 whose lookup finds a record of another facility says it is held elsewhere, not "open it"', () => {
    maternity.currentForPatient.and.returnValues(
      throwError(() => new HttpErrorResponse({ status: 404 })),
      of({ ...existing, hospitalId: 'h-2' }),
    );
    maternity.create.and.returnValue(throwError(() => new HttpErrorResponse({ status: 409 })));
    fixture.componentInstance.onHistoryPatientPicked({ id: 'p-fatimata' } as never);

    fixture.componentInstance.submitHistory();
    fixture.detectChanges();

    expect(toast.error).toHaveBeenCalledWith(
      jasmine.stringContaining('détenu par un autre établissement'),
    );
    expect(notice()).toBeNull();
    expect(heldElsewhere()).not.toBeNull();
    expect(isSubmitBlocked(saveButton())).toBeTrue();
  });

  // Fourth review of #1809: « Modifier », Save, Escape while it is on its way, « Modifier » again on
  // the same row before the answer. The dialog kept the values from before the save with Save
  // enabled: a second Save wrote them back.
  describe('fourth review of #1809: the history form opened again while its save is on its way', () => {
    const row = (id = 'h-a') =>
      ({ id, patientId: `p-${id}`, hospitalId: 'h-1', clinicalNotes: 'before' }) as never;
    let update: jasmine.Spy;
    let pending: Subject<never>;
    let late: { info: jasmine.Spy; warning: jasmine.Spy };

    function sendEdit(): MaternityComponent {
      late = toast as unknown as { info: jasmine.Spy; warning: jasmine.Spy };
      late.info = jasmine.createSpy('info');
      late.warning = jasmine.createSpy('warning');
      pending = new Subject<never>();
      update = (maternity as unknown as { update: jasmine.Spy }).update = jasmine
        .createSpy('update')
        .and.returnValue(pending);
      const cmp = fixture.componentInstance;
      cmp.openEditHistory(row());
      cmp.historyForm.clinicalNotes = 'after';
      cmp.submitHistory();
      expect(update).toHaveBeenCalledTimes(1);
      cmp.closeHistoryModal();
      toast.success.calls.reset();
      return cmp;
    }

    it('left as it was, it is closed by the answer: the values from before the save cannot be sent', () => {
      const cmp = sendEdit();
      cmp.openEditHistory(row());
      fixture.detectChanges();

      pending.next({} as never);
      fixture.detectChanges();

      expect(cmp.showHistoryModal()).toBeFalse();
      expect(toast.success).toHaveBeenCalledOnceWith(
        jasmine.stringContaining('Antécédents mis à jour'),
      );
      expect(late.info).not.toHaveBeenCalled();
      expect(update).toHaveBeenCalledTimes(1);
    });

    it('typed in, it keeps what was typed and refuses to be sent until it is opened again', () => {
      const cmp = sendEdit();
      cmp.openEditHistory(row());
      cmp.historyForm.clinicalNotes = 'typed since';
      const boardReads = maternity.search.calls.count();

      pending.next({} as never);
      fixture.detectChanges();

      expect(cmp.showHistoryModal()).toBeTrue();
      expect(cmp.historyForm.clinicalNotes).toBe('typed since');
      expect(cmp.historyScope.stale()).toBeTrue();
      expect(late.warning).toHaveBeenCalledOnceWith(
        jasmine.stringContaining('ouvert sur ses anciennes valeurs'),
      );
      expect(toast.success).not.toHaveBeenCalled();
      // The board shows what was saved.
      expect(maternity.search.calls.count()).toBeGreaterThan(boardReads);
      cmp.submitHistory();
      expect(update).toHaveBeenCalledTimes(1);

      cmp.openEditHistory(row());
      expect(cmp.historyScope.stale()).toBeFalse();
    });

    it('opened on ANOTHER row meanwhile, that dialog is left as it is', () => {
      const cmp = sendEdit();
      cmp.openEditHistory(row('h-b'));
      cmp.historyForm.clinicalNotes = 'typed since';

      pending.next({} as never);
      fixture.detectChanges();

      expect(cmp.showHistoryModal()).toBeTrue();
      expect(cmp.editingHistoryId()).toBe('h-b');
      expect(cmp.historyForm.clinicalNotes).toBe('typed since');
      expect(cmp.historyScope.stale()).toBeFalse();
      expect(toast.success).not.toHaveBeenCalled();
      expect(late.info).toHaveBeenCalledOnceWith(jasmine.stringContaining('est terminé'));
    });

    it('a refusal that comes after the form was dismissed is shown, and opens nothing', () => {
      const cmp = sendEdit();
      toast.error.calls.reset();

      pending.error(new HttpErrorResponse({ status: 400, error: { message: 'Refusé' } }));
      fixture.detectChanges();

      expect(cmp.showHistoryModal()).toBeFalse();
      expect(toast.error).toHaveBeenCalledOnceWith('Refusé');
    });
  });

  // Review of #1809: the patient picked INSIDE the create dialog is the dialog's record. A save sent
  // for the first one closes nothing of the dialog now turned to the second, and looks nothing up for her.
  for (const ending of ['saved', 'conflict'] as const) {
    it(`a history sent for one patient that ends (${ending}) after another was picked in the dialog leaves her dialog as it is`, () => {
      const late = toast as unknown as { info: jasmine.Spy; warning: jasmine.Spy };
      late.info = jasmine.createSpy('info');
      late.warning = jasmine.createSpy('warning');
      maternity.currentForPatient.and.returnValue(
        throwError(() => new HttpErrorResponse({ status: 404 })),
      );
      const pending = new Subject<never>();
      maternity.create.and.returnValue(pending);
      const cmp = fixture.componentInstance;
      cmp.onHistoryPatientPicked({ id: 'p-a' } as never);
      cmp.submitHistory();
      expect(maternity.create).toHaveBeenCalledTimes(1);
      expect(maternity.create.calls.mostRecent().args[0].patientId).toBe('p-a');

      cmp.onHistoryPatientPicked({ id: 'p-b' } as never);
      // One save in flight per form: hers cannot be sent before the first one's answer.
      expect(cmp.historySaving()).toBeTrue();
      const lookups = maternity.currentForPatient.calls.count();
      toast.error.calls.reset();
      if (ending === 'saved') pending.next({} as never);
      else
        pending.error(
          new HttpErrorResponse({
            status: 409,
            error: { message: 'Maternal history already exists for patient.', field: 'patientId' },
          }),
        );
      fixture.detectChanges();

      expect(cmp.showHistoryModal()).toBeTrue();
      expect(cmp.historyForm.patientId).toBe('p-b');
      // No conflict look-up is started for the patient now in the dialog, and nothing is held against her.
      expect(maternity.currentForPatient.calls.count()).toBe(lookups);
      expect(cmp.existingHistory()).toBeNull();
      expect(cmp.historyHeldElsewhere()).toBeFalse();
      expect(notice()).toBeNull();
      expect(toast.success).not.toHaveBeenCalled();
      if (ending === 'saved') {
        expect(late.info).toHaveBeenCalledOnceWith(jasmine.stringContaining('enregistrement'));
        expect(toast.error).not.toHaveBeenCalled();
      } else {
        expect(toast.error).toHaveBeenCalledTimes(1);
        expect(toast.error.calls.mostRecent().args[0]).not.toContain('historique');
      }
      expect(cmp.historySaving()).toBeFalse();
    });
  }
});

describe('historyFormProblem (QA D1465)', () => {
  const now = new Date('2026-11-07T12:00:00');
  const form = (over: Partial<MaternalHistoryRequest>): MaternalHistoryRequest =>
    ({
      patientId: 'p',
      hospitalId: 'h',
      recordedDate: '2026-11-07T10:00',
      ...over,
    }) as MaternalHistoryRequest;

  it('refuses a due date on or before the last menstrual period', () => {
    const dated = (estimatedDueDate: string) =>
      form({ menstrualHistory: { lastMenstrualPeriod: '2026-06-10', estimatedDueDate } });
    expect(historyFormProblem(dated('2026-01-10'), now)).toBe('MATERNITY.EDD_BEFORE_LMP');
    expect(historyFormProblem(dated('2026-06-10'), now)).toBe('MATERNITY.EDD_BEFORE_LMP');
    expect(historyFormProblem(dated('2027-03-17'), now)).toBeNull();
  });

  it('refuses living children above parity until a multiple birth is stated', () => {
    const counts = form({ obstetricHistory: { gravida: 2, para: 1, livingChildren: 7 } });
    expect(historyFormProblem(counts, now)).toBe('MATERNITY.LIVING_ABOVE_PARA');
    const twins = form({
      obstetricHistory: { gravida: 1, para: 1, livingChildren: 2, multipleBirth: true },
    });
    expect(historyFormProblem(twins, now)).toBeNull();
  });

  it('refuses births above parity, and compares nothing with a blank parity', () => {
    expect(
      historyFormProblem(
        form({ obstetricHistory: { para: 1, termBirths: 1, pretermBirths: 1 } }),
        now,
      ),
    ).toBe('MATERNITY.TERM_PRETERM_ABOVE_PARA');
    expect(
      historyFormProblem(form({ obstetricHistory: { para: 1, previousCesareanSections: 2 } }), now),
    ).toBe('MATERNITY.CESAREANS_ABOVE_PARA');
    expect(historyFormProblem(form({ obstetricHistory: { livingChildren: 3 } }), now)).toBeNull();
  });

  it('holds no ceiling on gravidity: no source gives one', () => {
    expect(
      historyFormProblem(form({ obstetricHistory: { gravida: 99, para: 1 } }), now),
    ).toBeNull();
  });
});

describe('historyFormProblem (QA D809, D821)', () => {
  const now = new Date(2026, 9, 25, 12, 0);
  const form = (over: Record<string, unknown>) =>
    ({
      patientId: 'p1',
      hospitalId: 'h1',
      recordedDate: '2026-10-25T11:30',
      obstetricHistory: {},
      ...over,
    }) as never;

  it('refuses G1 P3, as the server does', () => {
    expect(historyFormProblem(form({ obstetricHistory: { gravida: 1, para: 3 } }), now)).toBe(
      'MATERNITY.PARA_ABOVE_GRAVIDA',
    );
  });

  it('refuses births plus abortions above gravidity', () => {
    expect(
      historyFormProblem(form({ obstetricHistory: { gravida: 3, para: 1, abortions: 3 } }), now),
    ).toBe('MATERNITY.OUTCOMES_ABOVE_GRAVIDA');
  });

  it('refuses a record dated in the future (29 Oct seen on 25 Oct)', () => {
    expect(historyFormProblem(form({ recordedDate: '2026-10-29T12:00' }), now)).toBe(
      'MATERNITY.RECORDED_FUTURE',
    );
  });

  it('accepts possible counts, blank counts and a time within the clock allowance', () => {
    expect(
      historyFormProblem(form({ obstetricHistory: { gravida: 3, para: 2, abortions: 1 } }), now),
    ).toBeNull();
    expect(historyFormProblem(form({ obstetricHistory: { para: 2 } }), now)).toBeNull();
    expect(historyFormProblem(form({ recordedDate: '2026-10-25T12:05' }), now)).toBeNull();
  });
});

/**
 * QA D1155 (round 21): Escape in a referral's inline action form (cancel,
 * acknowledge, complete) closed the whole referral dialog and dropped the
 * typed text.
 */
describe('MaternityComponent — referral action forms keep Escape (QA D1155)', () => {
  let fixture: ComponentFixture<MaternityComponent>;
  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const text = () => host().querySelector<HTMLTextAreaElement>('#referral-action-text');
  const escape = (target: Element) => {
    target.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();
    tick();
  };

  beforeEach(() => {
    const emptyPage = of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 });
    const maternity = jasmine.createSpyObj<MaternityService>('MaternityService', [
      'highRisk',
      'search',
    ]);
    maternity.highRisk.and.returnValue(emptyPage);
    maternity.search.and.returnValue(emptyPage);
    const referrals = jasmine.createSpyObj<ObgynReferralService>('ObgynReferralService', [
      'summary',
      'byHospital',
      'assignedTo',
      'awaiting',
      'messages',
    ]);
    referrals.messages.and.returnValue(of([]));
    referrals.summary.and.returnValue(of(null) as never);
    referrals.assignedTo.and.returnValue(of(emptyPage) as never);
    referrals.awaiting.and.returnValue(of(emptyPage) as never);
    const patients = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patients.list.and.returnValue(of([]));
    const auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'getHospitalId',
      'getUserProfile',
    ]);
    TestBed.configureTestingModule({
      imports: [MaternityComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: MaternityService, useValue: maternity },
        { provide: ObgynReferralService, useValue: referrals },
        { provide: PatientService, useValue: patients },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_DOCTOR'],
          }),
        },
      ],
    });
    fixture = TestBed.createComponent(MaternityComponent);
    fixture.detectChanges();
    document.body.appendChild(host());
  });

  afterEach(() => host().remove());

  it('"Accuser réception": Escape closes only the form, asks over typed text, and gives the keyboard back', fakeAsync(() => {
    const cmp = fixture.componentInstance;
    cmp.openReferral({ id: 'r-1', status: 'SUBMITTED', patientId: 'p-1' } as never);
    fixture.detectChanges();
    const opener = Array.from(
      host().querySelectorAll<HTMLButtonElement>('.modal-actions button'),
    ).find((b) => b.textContent?.includes('MATERNITY.ACKNOWLEDGE'))!;
    opener.focus();
    opener.click();
    fixture.detectChanges();
    tick();
    expect(document.activeElement).toBe(text());

    text()!.value = 'Vue en consultation';
    text()!.dispatchEvent(new Event('input'));
    escape(text()!);
    expect(cmp.viewedReferral()).not.toBeNull();
    expect(cmp.referralAction()).toBe('acknowledge');
    expect(text()!.value).toBe('Vue en consultation');
    expect(document.activeElement).toBe(host().querySelector('[data-testid="inline-keep"]'));

    host().querySelector<HTMLButtonElement>('[data-testid="inline-discard"]')!.click();
    fixture.detectChanges();
    tick();
    expect(cmp.referralAction()).toBeNull();
    expect(cmp.viewedReferral()).not.toBeNull();
    expect(document.activeElement).toBe(opener);

    // An untouched form closes on the first Escape, the dialog stays.
    opener.click();
    fixture.detectChanges();
    tick();
    escape(text()!);
    expect(cmp.referralAction()).toBeNull();
    expect(cmp.viewedReferral()).not.toBeNull();
    expect(document.activeElement).toBe(opener);
  }));
});

describe('MaternityComponent: an answer that comes late touches nothing of what is on screen now (review of #1802)', () => {
  let fixture: ComponentFixture<MaternityComponent>;
  let maternity: jasmine.SpyObj<MaternityService>;
  let referrals: jasmine.SpyObj<ObgynReferralService>;
  let toast: jasmine.SpyObj<ToastService>;
  const emptyPage = { content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 };
  const pageOf = (ids: string[]) =>
    ({ ...emptyPage, content: ids.map((id) => ({ id, patientId: 'p-' + id })) }) as unknown;
  const referral = (id: string) => ({ id, status: 'SUBMITTED', patientId: 'p-' + id }) as never;

  beforeEach(() => {
    maternity = jasmine.createSpyObj<MaternityService>('MaternityService', [
      'highRisk',
      'pendingReview',
      'search',
      'markReviewed',
    ]);
    maternity.highRisk.and.returnValue(of(emptyPage) as never);
    maternity.pendingReview.and.returnValue(of(emptyPage) as never);
    maternity.search.and.returnValue(of(emptyPage) as never);
    referrals = jasmine.createSpyObj<ObgynReferralService>('ObgynReferralService', [
      'summary',
      'byHospital',
      'assignedTo',
      'awaiting',
      'messages',
      'postMessage',
      'start',
      'create',
    ]);
    referrals.messages.and.returnValue(of([]));
    referrals.summary.and.returnValue(of(null) as never);
    referrals.assignedTo.and.returnValue(of(emptyPage) as never);
    referrals.awaiting.and.returnValue(of(emptyPage) as never);
    referrals.byHospital.and.returnValue(of(emptyPage) as never);
    const patients = jasmine.createSpyObj<PatientService>('PatientService', ['list']);
    patients.list.and.returnValue(of([]));
    const auth = jasmine.createSpyObj<AuthService>('AuthService', [
      'getHospitalId',
      'getUserProfile',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    TestBed.configureTestingModule({
      imports: [MaternityComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: MaternityService, useValue: maternity },
        { provide: ObgynReferralService, useValue: referrals },
        { provide: PatientService, useValue: patients },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_DOCTOR'],
          }),
        },
      ],
    });
    fixture = TestBed.createComponent(MaternityComponent);
    fixture.detectChanges();
  });

  /**
   * QA r127 A-02: a priority or urgent obstetric referral was refused before it left the form, for
   * want of an attachment the form cannot take; and a new referral was in nobody's list.
   */
  for (const urgency of ['PRIORITY', 'URGENT'] as const) {
    it(`QA r127 A-02: a ${urgency} referral is sent, never refused for a missing attachment`, () => {
      const cmp = fixture.componentInstance;
      referrals.create.and.returnValue(of({ id: 'r-new', status: 'SUBMITTED' }) as never);
      cmp.openCreateReferral();
      cmp.referralForm.patientId = 'p-1';
      cmp.referralForm.referralReason = 'Hémorragie';
      cmp.referralForm.urgency = urgency;

      cmp.submitReferral();

      expect(referrals.create).toHaveBeenCalledTimes(1);
      expect(referrals.create.calls.mostRecent().args[0].urgency).toBe(urgency);
      expect(toast.error).not.toHaveBeenCalled();
      expect(cmp.showReferralModal()).toBeFalse();
    });
  }

  it('QA r127 A-02: a doctor opens on the referrals that await a doctor', () => {
    const cmp = fixture.componentInstance;
    referrals.awaiting.and.returnValue(of(pageOf(['r-1'])) as never);

    cmp.setTab('referrals');

    expect(cmp.referralMode()).toBe('awaiting');
    expect(referrals.awaiting).toHaveBeenCalledWith(0);
    expect(referrals.assignedTo).not.toHaveBeenCalled();
    expect(cmp.referrals().map((r) => r.id)).toEqual(['r-1']);
  });

  it('review of #1945: an acknowledged referral leaves the awaiting queue at once, and a page that no longer exists is replaced by the last one', () => {
    const cmp = fixture.componentInstance;
    referrals.awaiting.and.returnValue(of(pageOf(['r-1'])) as never);
    cmp.setTab('referrals');
    expect(cmp.referrals().map((r) => r.id)).toEqual(['r-1']);

    // The doctor acknowledges r-1: the queue is read again and no longer holds it.
    (referrals as unknown as { acknowledge: jasmine.Spy }).acknowledge = jasmine
      .createSpy('acknowledge')
      .and.returnValue(of({ id: 'r-1', status: 'ACKNOWLEDGED', patientId: 'p-r-1' }));
    referrals.awaiting.calls.reset();
    referrals.awaiting.and.returnValue(of(emptyPage) as never);
    cmp.openReferral(referral('r-1'));
    cmp.openReferralAction('acknowledge');
    cmp.referralActionText = 'Vue';
    cmp.submitReferralAction();

    expect(referrals.awaiting).toHaveBeenCalled();
    expect(cmp.referrals()).toEqual([]);
    expect(cmp.viewedReferral()?.status).toBe('ACKNOWLEDGED');

    // Page 2 emptied by the change: page 1 is read instead.
    referrals.awaiting.calls.reset();
    referrals.awaiting.and.callFake(((p: number) =>
      of(
        p === 1
          ? { ...emptyPage, totalPages: 1, number: 1 }
          : { ...(pageOf(['r-2']) as object), totalPages: 1 },
      )) as never);
    cmp.referralPage.set(1);
    cmp.loadReferrals();

    expect(referrals.awaiting.calls.allArgs()).toEqual([[1], [0]]);
    expect(cmp.referralPage()).toBe(0);
    expect(cmp.referrals().map((r) => r.id)).toEqual(['r-2']);
  });

  it('QA r127 A-09: the footer button pressed again keeps the open form and what was typed in it', () => {
    const cmp = fixture.componentInstance;
    cmp.openReferral(referral('r-a'));
    cmp.openReferralAction('acknowledge');
    cmp.referralActionText = 'Vue ce matin';

    cmp.openReferralAction('acknowledge');
    expect(cmp.referralAction()).toBe('acknowledge');
    expect(cmp.referralActionText).toBe('Vue ce matin');

    // Another action is another form: it starts empty.
    cmp.openReferralAction('cancel');
    expect(cmp.referralActionText).toBe('');
  });

  for (const ending of ['saved', 'failed'] as const) {
    it(`a message sent on one referral that ends (${ending}) after another was opened is not added to that one's thread, nor empties its draft`, () => {
      const cmp = fixture.componentInstance;
      const pending = new Subject<never>();
      referrals.postMessage.and.returnValue(pending);
      cmp.openReferral(referral('r-a'));
      cmp.messageDraft = 'Pour la première';
      cmp.sendMessage();
      expect(cmp.messageSending()).toBeTrue();

      // Straight from one referral to the next, the detail never closed in between.
      cmp.openReferral(referral('r-b'));
      cmp.messageDraft = 'Pour la seconde';
      expect(cmp.messageSending()).toBeTrue(); // held until the answer of its request (review of #1809)
      if (ending === 'saved') pending.next({ id: 'm-a', body: 'Pour la première' } as never);
      else pending.error(new HttpErrorResponse({ status: 400, error: { message: 'Refusé' } }));

      expect(cmp.messages()).toEqual([]);
      expect(cmp.messageDraft).toBe('Pour la seconde');
      if (ending === 'saved') {
        expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
        expect(toast.error).not.toHaveBeenCalled();
      } else {
        expect(toast.error).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FAILED');
      }
    });
  }

  it('a message that ends in place is added to the thread and empties the draft', () => {
    const cmp = fixture.componentInstance;
    referrals.postMessage.and.returnValue(of({ id: 'm-a', body: 'Vu' }) as never);
    cmp.openReferral(referral('r-a'));
    cmp.messageDraft = 'Vu';

    cmp.sendMessage();

    expect(cmp.messages().map((m) => m.id)).toEqual(['m-a']);
    expect(cmp.messageDraft).toBe('');
    expect(cmp.messageSending()).toBeFalse();
    expect(toast.info).not.toHaveBeenCalled();
  });

  it('a referral started that ends after another was opened does not replace the one on screen', () => {
    const cmp = fixture.componentInstance;
    const pending = new Subject<never>();
    referrals.start.and.returnValue(pending);
    cmp.openReferral(referral('r-a'));
    cmp.startReferral();
    expect(cmp.referralActionBusy()).toBeTrue();

    cmp.closeReferral();
    cmp.openReferral(referral('r-b'));
    expect(cmp.referralActionBusy()).toBeTrue(); // held until the answer of its request (review of #1809)
    pending.next({ id: 'r-a', status: 'IN_PROGRESS' } as never);

    expect(cmp.viewedReferral()?.id).toBe('r-b');
    expect(toast.success).not.toHaveBeenCalled();
    expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
  });

  it('the thread of the referral opened first that answers after a second was opened is not shown in it', () => {
    const cmp = fixture.componentInstance;
    const slow = new Subject<never[]>();
    referrals.messages.and.returnValue(slow);
    cmp.openReferral(referral('r-a'));
    referrals.messages.and.returnValue(of([{ id: 'm-b' }] as never[]));
    cmp.openReferral(referral('r-b'));
    expect(cmp.messages().map((m) => m.id)).toEqual(['m-b']);

    slow.next([{ id: 'm-a' }] as never[]);

    expect(cmp.messages().map((m) => m.id)).toEqual(['m-b']);
  });

  for (const ending of ['answers', 'fails'] as const) {
    it(`the board of a worklist that ${ending} after another worklist was chosen does not replace the one chosen`, () => {
      const cmp = fixture.componentInstance;
      const slow = new Subject<never>();
      maternity.search.and.returnValue(slow);
      cmp.loadBoard(false);
      maternity.search.and.returnValue(of(pageOf(['h-new'])) as never);
      cmp.loadBoard(false);
      expect(cmp.histories().map((h) => h.id)).toEqual(['h-new']);
      toast.error.calls.reset();

      if (ending === 'answers') slow.next(pageOf(['h-old-1', 'h-old-2']) as never);
      else slow.error(new Error('500'));

      expect(cmp.histories().map((h) => h.id)).toEqual(['h-new']);
      expect(cmp.historiesLoading()).toBeFalse();
      expect(toast.error).not.toHaveBeenCalled();
    });
  }

  it('a review that ends after the page was left is said in one sentence and reads nothing', () => {
    const cmp = fixture.componentInstance;
    const pending = new Subject<never>();
    maternity.markReviewed.and.returnValue(pending);
    cmp.markReviewed({ id: 'h-1', patientId: 'p-1' } as never);
    expect(cmp.reviewBusyId()).toBe('h-1');
    const reads = maternity.search.calls.count() + maternity.highRisk.calls.count();
    fixture.destroy();

    pending.next({ id: 'h-1', patientId: 'p-1' } as never);

    expect(toast.success).not.toHaveBeenCalled();
    expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
    expect(maternity.search.calls.count() + maternity.highRisk.calls.count()).toBe(reads);
  });

  // Review of #1809: what a save changed is shown wherever it is still on screen, the form it was
  // sent from dismissed or not; and a page left and opened again reads it again.
  it('QA r129 A L-04: in the referral queue the record number sits under the name, never glued to it', () => {
    const cmp = fixture.componentInstance;
    cmp.activeTab.set('referrals');
    cmp.referrals.set([
      {
        id: 'r-a',
        status: 'SUBMITTED',
        patientId: 'p-a',
        patient: { id: 'p-a', firstName: 'Test', lastName: 'Patiente', mrn: 'MRN-TEST-1' },
      } as never,
    ]);
    fixture.detectChanges();
    const mrn = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
      '[data-testid="referral-row-mrn"]',
    )!;
    expect(mrn.textContent).toBe('MRN-TEST-1');
    expect(getComputedStyle(mrn).display).toBe('block');
  });

  it('a referral started that ends after its detail was closed and opened again shows it started, and no longer offers to start it', () => {
    const cmp = fixture.componentInstance;
    // The doctor's own list: a referral started stays on it (the awaiting queue is read again instead).
    cmp.referralMode.set('assigned');
    cmp.referrals.set([referral('r-a'), referral('r-b')]);
    const pending = new Subject<never>();
    referrals.start.and.returnValue(pending);
    cmp.openReferral(referral('r-a'));
    cmp.startReferral();

    cmp.closeReferral();
    cmp.openReferral(referral('r-a'));
    pending.next({ id: 'r-a', status: 'IN_PROGRESS' } as never);

    expect(cmp.viewedReferral()?.status).toBe('IN_PROGRESS');
    expect(cmp.referrals().map((r) => r.status)).toEqual(['IN_PROGRESS', 'SUBMITTED']);
    // Fourth review of #1809: the same referral, so the save ends as it always did.
    expect(toast.success).toHaveBeenCalledOnceWith('MATERNITY.REFERRAL_STARTED');
    expect(toast.info).not.toHaveBeenCalled();
  });

  it('a referral action that ends after its form was dismissed and another opened leaves the reason typed since', () => {
    const cmp = fixture.componentInstance;
    const pending = new Subject<never>();
    (referrals as unknown as { acknowledge: jasmine.Spy }).acknowledge = jasmine
      .createSpy('acknowledge')
      .and.returnValue(pending);
    cmp.openReferral(referral('r-a'));
    cmp.openReferralAction('acknowledge');
    cmp.referralActionText = 'Reçu';
    cmp.submitReferralAction();
    expect(cmp.referralActionBusy()).toBeTrue();

    cmp.cancelReferralAction();
    expect(cmp.referralActionBusy()).toBeTrue(); // held until the answer of its request (review of #1809)
    cmp.openReferralAction('cancel');
    cmp.referralActionText = 'Motif en cours de saisie';
    pending.next({ id: 'r-a', status: 'ACKNOWLEDGED' } as never);

    // The form opened since is neither closed nor emptied; the referral itself shows the answer.
    expect(cmp.referralAction()).toBe('cancel');
    expect(cmp.referralActionText).toBe('Motif en cours de saisie');
    expect(cmp.viewedReferral()?.status).toBe('ACKNOWLEDGED');
    expect(toast.success).not.toHaveBeenCalled();
    expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
  });

  it('a message that ends after its referral was closed and opened again is read into the thread', () => {
    const cmp = fixture.componentInstance;
    const pending = new Subject<never>();
    referrals.postMessage.and.returnValue(pending);
    cmp.openReferral(referral('r-a'));
    cmp.messageDraft = 'Vu';
    cmp.sendMessage();
    cmp.closeReferral();
    cmp.openReferral(referral('r-a'));
    referrals.messages.and.returnValue(of([{ id: 'm-a', body: 'Vu' }] as never[]));

    pending.next({ id: 'm-a', body: 'Vu' } as never);

    expect(cmp.messages().map((m) => m.id)).toEqual(['m-a']);
  });

  it('a history reviewed that ends after its detail was opened brings the row and the detail up to date', () => {
    const cmp = fixture.componentInstance;
    const row = { id: 'h-1', patientId: 'p-1', reviewedByProvider: false } as never;
    cmp.histories.set([row]);
    const pending = new Subject<never>();
    maternity.markReviewed.and.returnValue(pending);
    (maternity as unknown as { versionsForPatient: jasmine.Spy }).versionsForPatient = jasmine
      .createSpy('versionsForPatient')
      .and.returnValue(of([]));
    cmp.markReviewed(row);
    cmp.openHistoryDetail(row);

    pending.next({ id: 'h-1', patientId: 'p-1', reviewedByProvider: true } as never);

    expect(cmp.histories()[0].reviewedByProvider).toBeTrue();
    expect(cmp.viewedHistory()?.reviewedByProvider).toBeTrue();
  });

  it('a review that ends after the page was left and opened again is read by the page now open', () => {
    const pending = new Subject<never>();
    maternity.markReviewed.and.returnValue(pending);
    fixture.componentInstance.markReviewed({ id: 'h-1', patientId: 'p-1' } as never);
    fixture.destroy();
    const again = TestBed.createComponent(MaternityComponent);
    again.detectChanges();
    const reads = () => maternity.search.calls.count() + maternity.highRisk.calls.count();
    const before = reads();

    pending.next({ id: 'h-1', patientId: 'p-1' } as never);

    expect(reads()).toBeGreaterThan(before);
    expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
  });

  it('review of #1809: a referral sent for one patient that ends after another was picked in the dialog leaves her dialog as it is', () => {
    const cmp = fixture.componentInstance;
    const pending = new Subject<never>();
    const create = ((referrals as unknown as { create: jasmine.Spy }).create = jasmine
      .createSpy('create')
      .and.returnValue(pending));
    cmp.openCreateReferral();
    cmp.onReferralFormPatientPicked({ id: 'p-a' } as never);
    cmp.referralForm.referralReason = 'Motif de la première';
    cmp.submitReferral();
    expect(create).toHaveBeenCalledTimes(1);

    cmp.onReferralFormPatientPicked({ id: 'p-b' } as never);
    cmp.referralForm.referralReason = 'Motif de la seconde';
    expect(cmp.referralSaving()).toBeTrue();
    pending.next({ id: 'r-new' } as never);

    expect(cmp.showReferralModal()).toBeTrue();
    expect(cmp.referralForm.patientId).toBe('p-b');
    expect(cmp.referralForm.referralReason).toBe('Motif de la seconde');
    expect(toast.success).not.toHaveBeenCalled();
    expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
    expect(cmp.referralSaving()).toBeFalse();
  });

  // Review of #1809: a selection emptied drops the read still on its way for what was selected.
  for (const ending of ['answers', 'fails'] as const) {
    it(`the referrals of a patient cleared while their list was being read are not put back in the table when it ${ending}`, () => {
      const cmp = fixture.componentInstance;
      const slow = new Subject<never>();
      (referrals as unknown as { byPatient: jasmine.Spy }).byPatient = jasmine
        .createSpy('byPatient')
        .and.returnValue(slow);
      cmp.setReferralMode('patient');
      cmp.onReferralPatientPicked({ id: 'p-a' } as never);
      expect(cmp.referralsLoading()).toBeTrue();

      cmp.onReferralPatientPicked(null);
      expect(cmp.referrals()).toEqual([]);
      expect(cmp.referralsLoading()).toBeFalse();
      toast.error.calls.reset();
      if (ending === 'answers')
        slow.next({
          ...emptyPage,
          content: [referral('r-a1'), referral('r-a2')],
          totalPages: 3,
        } as never);
      else slow.error(new Error('500'));

      expect(cmp.referrals()).toEqual([]);
      expect(cmp.referralTotalPages()).toBe(0);
      expect(cmp.referralsLoading()).toBeFalse();
      expect(toast.error).not.toHaveBeenCalled();
    });
  }

  it('the list of the hospital still being read when « by patient » is chosen with no patient is not shown under it', () => {
    const cmp = fixture.componentInstance;
    const slow = new Subject<never>();
    referrals.byHospital.and.returnValue(slow);
    (cmp as unknown as { canListHospitalReferrals: boolean }).canListHospitalReferrals = true;
    cmp.setReferralMode('hospital');
    expect(cmp.referralsLoading()).toBeTrue();

    cmp.setReferralMode('patient');
    slow.next({ ...emptyPage, content: [referral('r-h1')] } as never);

    expect(cmp.referrals()).toEqual([]);
    expect(cmp.referralsLoading()).toBeFalse();
  });

  it('the thread of a referral closed while it was being read is shown in no other', () => {
    const cmp = fixture.componentInstance;
    const slow = new Subject<never[]>();
    referrals.messages.and.returnValue(slow);
    cmp.openReferral(referral('r-a'));
    expect(cmp.messagesLoading()).toBeTrue();

    cmp.closeReferral();
    expect(cmp.messagesLoading()).toBeFalse();
    slow.next([{ id: 'm-a' }] as never[]);

    expect(cmp.messages()).toEqual([]);
  });

  // Review of #1809: the message box and the action form of a referral are two forms.
  it('a message being sent is neither released nor detached by an action form opened and dismissed meanwhile', () => {
    const cmp = fixture.componentInstance;
    const pending = new Subject<never>();
    referrals.postMessage.and.returnValue(pending);
    cmp.openReferral(referral('r-a'));
    cmp.messageDraft = 'Vu';
    cmp.sendMessage();
    expect(cmp.messageSending()).toBeTrue();

    cmp.openReferralAction('acknowledge');
    expect(cmp.messageSending()).toBeTrue();
    cmp.cancelReferralAction();
    // Still held: the text sent cannot be sent a second time.
    expect(cmp.messageSending()).toBeTrue();
    expect(referrals.postMessage).toHaveBeenCalledTimes(1);

    pending.next({ id: 'm-a', body: 'Vu' } as never);

    // Its own form is the one it was sent from: the message joins the thread and the box is emptied.
    expect(cmp.messages().map((m) => m.id)).toEqual(['m-a']);
    expect(cmp.messageDraft).toBe('');
    expect(cmp.messageSending()).toBeFalse();
    expect(toast.info).not.toHaveBeenCalled();
  });

  it('an action being sent is not detached by a message typed and sent meanwhile', () => {
    const cmp = fixture.componentInstance;
    const action = new Subject<never>();
    (referrals as unknown as { acknowledge: jasmine.Spy }).acknowledge = jasmine
      .createSpy('acknowledge')
      .and.returnValue(action);
    referrals.postMessage.and.returnValue(of({ id: 'm-a', body: 'Vu' }) as never);
    cmp.openReferral(referral('r-a'));
    cmp.openReferralAction('acknowledge');
    cmp.referralActionText = 'Reçu';
    cmp.submitReferralAction();

    cmp.messageDraft = 'Vu';
    cmp.sendMessage();
    expect(cmp.referralActionBusy()).toBeTrue();
    action.next({ id: 'r-a', status: 'ACKNOWLEDGED' } as never);

    expect(cmp.referralAction()).toBeNull();
    expect(toast.success).toHaveBeenCalledOnceWith('MATERNITY.REFERRAL_ACKNOWLEDGED');
    expect(toast.info).not.toHaveBeenCalled();
  });

  // Second review of #1809: the rows shown are those of what is chosen now, also when its read fails.
  it('the referrals of one patient are not left in the table, nor their pages, under the patient picked next whose read fails', () => {
    const cmp = fixture.componentInstance;
    const byPatient = ((referrals as unknown as { byPatient: jasmine.Spy }).byPatient = jasmine
      .createSpy('byPatient')
      .and.returnValue(
        of({ ...emptyPage, content: [referral('r-a1'), referral('r-a2')], totalPages: 3 }),
      ));
    cmp.setReferralMode('patient');
    cmp.onReferralPatientPicked({ id: 'p-a' } as never);
    expect(cmp.referrals().map((r) => r.id)).toEqual(['r-a1', 'r-a2']);
    expect(cmp.referralTotalPages()).toBe(3);

    const failing = new Subject<never>();
    byPatient.and.returnValue(failing);
    cmp.onReferralPatientPicked({ id: 'p-b' } as never);
    // Not even while the second patient's list is being read.
    expect(cmp.referrals()).toEqual([]);
    expect(cmp.referralTotalPages()).toBe(0);
    failing.error(new Error('500'));

    expect(cmp.referrals()).toEqual([]);
    expect(cmp.referralTotalPages()).toBe(0);
    expect(cmp.referralsLoading()).toBeFalse();
    expect(toast.error).toHaveBeenCalledOnceWith('MATERNITY.REFERRALS_LOAD_ERROR');
  });

  it('the referrals of one mode are not left under the mode chosen next whose read fails', () => {
    const cmp = fixture.componentInstance;
    (cmp as unknown as { canListHospitalReferrals: boolean }).canListHospitalReferrals = true;
    referrals.byHospital.and.returnValue(
      of({ ...emptyPage, content: [referral('r-h1')], totalPages: 2 }) as never,
    );
    cmp.setReferralMode('hospital');
    expect(cmp.referrals().map((r) => r.id)).toEqual(['r-h1']);
    (referrals as unknown as { byPatient: jasmine.Spy }).byPatient = jasmine
      .createSpy('byPatient')
      .and.returnValue(throwError(() => new Error('500')));
    cmp.referralPatient.set({ id: 'p-b' } as never);

    cmp.setReferralMode('patient');

    expect(cmp.referrals()).toEqual([]);
    expect(cmp.referralTotalPages()).toBe(0);
  });

  it('a page of the same list that fails keeps the rows shown: they are still the same choice', () => {
    const cmp = fixture.componentInstance;
    (cmp as unknown as { canListHospitalReferrals: boolean }).canListHospitalReferrals = true;
    referrals.byHospital.and.returnValue(
      of({ ...emptyPage, content: [referral('r-h1')], totalPages: 2 }) as never,
    );
    cmp.setReferralMode('hospital');
    referrals.byHospital.and.returnValue(throwError(() => new Error('500')));

    cmp.referralNext();

    expect(cmp.referrals().map((r) => r.id)).toEqual(['r-h1']);
  });

  it('the histories of one worklist are not left on the board under the worklist chosen next whose read fails', () => {
    const cmp = fixture.componentInstance;
    maternity.search.and.returnValue(
      of({ ...(pageOf(['h-1', 'h-2']) as object), totalPages: 4 }) as never,
    );
    cmp.loadBoard(false);
    expect(cmp.histories().map((h) => h.id)).toEqual(['h-1', 'h-2']);
    maternity.pendingReview.and.returnValue(throwError(() => new Error('500')));

    cmp.setWorklist('pending-review');

    expect(cmp.histories()).toEqual([]);
    expect(cmp.boardTotalPages()).toBe(0);
    expect(cmp.historiesLoading()).toBeFalse();
  });

  it('a message that is sent empties the box only of the text sent, never of what was typed meanwhile', () => {
    const cmp = fixture.componentInstance;
    const pending = new Subject<never>();
    referrals.postMessage.and.returnValue(pending);
    cmp.openReferral(referral('r-a'));
    cmp.messageDraft = 'Vu';
    cmp.sendMessage();

    cmp.messageDraft = 'Vu, et à revoir demain';
    pending.next({ id: 'm-a', body: 'Vu' } as never);

    expect(cmp.messages().map((m) => m.id)).toEqual(['m-a']);
    expect(cmp.messageDraft).toBe('Vu, et à revoir demain');
  });

  // Third review of #1809: a read asked BEFORE a save, answered after it, does not undo it on screen.
  it('a message sent while its thread is still being read is not lost when the earlier read answers', () => {
    const cmp = fixture.componentInstance;
    const firstRead = new Subject<never[]>();
    referrals.messages.and.returnValue(firstRead);
    cmp.openReferral(referral('r-a'));
    expect(cmp.messagesLoading()).toBeTrue();
    // The thread as the server has it once the message is sent.
    referrals.messages.and.returnValue(
      of([{ id: 'm-old' }, { id: 'm-new', body: 'Vu' }] as never[]),
    );
    referrals.postMessage.and.returnValue(of({ id: 'm-new', body: 'Vu' }) as never);
    cmp.messageDraft = 'Vu';

    cmp.sendMessage();
    // The read asked before the send answers last, with the thread as it was.
    firstRead.next([{ id: 'm-old' }] as never[]);

    expect(cmp.messages().map((m) => m.id)).toEqual(['m-old', 'm-new']);
    expect(cmp.messageDraft).toBe('');
  });

  it('a history reviewed while the board is still being read is not shown unreviewed when the earlier read answers', () => {
    const cmp = fixture.componentInstance;
    const row = { id: 'h-1', patientId: 'p-1', reviewedByProvider: false };
    cmp.histories.set([row as never]);
    const firstRead = new Subject<never>();
    maternity.search.and.returnValue(firstRead);
    cmp.loadBoard(false);
    maternity.search.and.returnValue(
      of({ ...emptyPage, content: [{ ...row, reviewedByProvider: true }] }) as never,
    );
    maternity.markReviewed.and.returnValue(of({ ...row, reviewedByProvider: true }) as never);

    cmp.markReviewed(row as never);
    firstRead.next({ ...emptyPage, content: [row] } as never);

    expect(cmp.histories()[0].reviewedByProvider).toBeTrue();
  });
});
