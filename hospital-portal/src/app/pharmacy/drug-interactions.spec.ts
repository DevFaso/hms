import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';

import { DrugInteractionsComponent } from './drug-interactions';
import { DrugInteractionEntry, DrugInteractionService } from '../services/drug-interaction.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { clearReportedSilent403s, errorInterceptor } from '../interceptors/error.interceptor';
import { AuthService } from '../auth/auth.service';
import { OidcAuthService } from '../auth/oidc-auth.service';
import { ImpersonationService } from '../services/impersonation.service';
import { SessionScopeService } from '../core/session-scope.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Drug-interaction KB curation (P2 #14) — first caller of the admin API.
 */
describe('DrugInteractionsComponent', () => {
  let fixture: ComponentFixture<DrugInteractionsComponent>;
  let component: DrugInteractionsComponent;
  let interactionService: jasmine.SpyObj<DrugInteractionService>;
  let toast: jasmine.SpyObj<ToastService>;

  function entry(overrides: Partial<DrugInteractionEntry>): DrugInteractionEntry {
    return {
      id: 'i-1',
      drug1Code: '11289',
      drug1Name: 'warfarin',
      drug2Code: '1191',
      drug2Name: 'aspirin',
      severity: 'MAJOR',
      recommendation: 'Avoid unless a specific indication exists.',
      active: true,
      ...overrides,
    };
  }

  function setup(activeRoles: string[], rows: DrugInteractionEntry[]) {
    interactionService = jasmine.createSpyObj<DrugInteractionService>('DrugInteractionService', [
      'list',
      'create',
      'update',
      'deactivate',
      'reactivate',
    ]);
    interactionService.list.and.returnValue(of(rows));

    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);

    TestBed.configureTestingModule({
      imports: [DrugInteractionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: DrugInteractionService, useValue: interactionService },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: {
            hasAnyActiveRole: (roles: string[]) => roles.some((r) => activeRoles.includes(r)),
            isSuperAdmin: () => activeRoles.includes('ROLE_SUPER_ADMIN'),
          },
        },
      ],
    });

    fixture = TestBed.createComponent(DrugInteractionsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  it('shows and searches catalogue display names while the edit form preserves recorded names', () => {
    const row = entry({
      displayDrug1Name: 'Warfarine',
      displayDrug2Name: 'Acide acétylsalicylique',
    });
    setup(['ROLE_SUPER_ADMIN'], [row]);
    expect(
      fixture.nativeElement.querySelector('[data-testid="ddi-row-i-1"]').textContent,
    ).toContain('Acide acétylsalicylique');
    component.searchTerm.set('acétylsalicylique');
    expect(component.filtered()).toEqual([row]);
    component.searchTerm.set('aspirin');
    expect(component.filtered()).toEqual([row]);
    // R102-01: accents fold, and a stored code is found whatever case is typed.
    component.searchTerm.set('acetylsalicylique');
    expect(component.filtered()).toEqual([row]);
    const coded = entry({ id: 'i-9', drug1Code: 'amox-500', drug2Code: 'cla-125' });
    component.items.set([coded]);
    component.searchTerm.set('AMOX-500');
    expect(component.filtered()).toEqual([coded]);
    component.searchTerm.set('CLA-125');
    expect(component.filtered()).toEqual([coded]);
    component.openEdit(row);
    expect(component.form.drug1Name).toBe('warfarin');
    expect(component.form.drug2Name).toBe('aspirin');
  });

  it('r94: a long clinical recommendation remains readable without an ellipsis', () => {
    const recommendation = 'Recommandation complète à lire avant toute décision. '.repeat(20);
    setup(['ROLE_DOCTOR'], [entry({ recommendation })]);
    fixture.detectChanges();
    document.body.appendChild(fixture.nativeElement);
    const cell = fixture.nativeElement.querySelector('.recommendation-cell') as HTMLElement;
    expect(cell.textContent?.trim()).toBe(recommendation.trim());
    expect(getComputedStyle(cell).whiteSpace).not.toBe('nowrap');
    expect(getComputedStyle(cell).textOverflow).not.toBe('ellipsis');
    fixture.nativeElement.remove();
  });

  it('loads the KB and renders a row per pair', () => {
    setup(['ROLE_SUPER_ADMIN'], [entry({ id: 'i-1' }), entry({ id: 'i-2', severity: 'MODERATE' })]);

    expect(interactionService.list).toHaveBeenCalledWith('', true);
    expect(fixture.nativeElement.querySelector('[data-testid="ddi-row-i-1"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="ddi-row-i-2"]')).not.toBeNull();
  });

  it('shows the advice in the reader language when the server sends it (QA D887)', () => {
    setup(
      ['ROLE_SUPER_ADMIN'],
      [
        entry({
          id: 'i-1',
          recommendation: 'Avoid unless the indication is documented.',
          displayRecommendation: "À éviter sauf indication documentée ; surveiller l'INR.",
        }),
        entry({ id: 'i-2', recommendation: 'Texte saisi par la pharmacie.' }),
      ],
    );
    const cell = (id: string): string =>
      (
        fixture.nativeElement.querySelector(
          `[data-testid="ddi-recommendation-${id}"]`,
        ) as HTMLElement
      ).textContent!.trim();

    expect(cell('i-1')).toBe("À éviter sauf indication documentée ; surveiller l'INR.");
    // A row with no translation (edited by a person) shows what they typed.
    expect(cell('i-2')).toBe('Texte saisi par la pharmacie.');
  });

  it('explains that editing replaces saved text, not the translated list display', () => {
    const row = entry({ recommendation: 'Avoid.', displayRecommendation: 'Texte traduit.' });
    setup(['ROLE_SUPER_ADMIN'], [row]);
    component.openEdit(row);
    fixture.detectChanges();

    expect(
      fixture.nativeElement.querySelector('[data-testid="ddi-edit-language-note"]'),
    ).not.toBeNull();
    expect(component.form.recommendation).toBe('Avoid.');
  });

  it('hides write controls from read-only roles the backend would refuse', () => {
    // READ spans PHARMACIST/DOCTOR/NURSE/MIDWIFE/admins; WRITE is
    // SUPER_ADMIN only (the list is shared by every hospital).
    setup(['ROLE_DOCTOR'], [entry({})]);

    expect(fixture.nativeElement.querySelector('[data-testid="ddi-add"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="ddi-edit-i-1"]')).toBeNull();
  });

  it('refuses a non-RxCUI drug code before any request is made', () => {
    // A free-text code creates a row that fires at dispense but silently never
    // at CDS-Hooks (exact rxnormCode equality) — a KB row that lies.
    setup(['ROLE_SUPER_ADMIN'], []);
    component.form = {
      drug1Code: 'amox-500',
      drug1Name: 'amoxicillin',
      drug2Code: '1191',
      drug2Name: 'aspirin',
      severity: 'MAJOR',
      recommendation: 'Something.',
    };

    component.submit();

    expect(toast.error).toHaveBeenCalled();
    expect(interactionService.create).not.toHaveBeenCalled();
  });

  it('QA D1306: a non-RxCUI code marks that code field, not only a toast', () => {
    setup(['ROLE_SUPER_ADMIN'], []);
    component.openCreate();
    fixture.detectChanges();
    component.form = {
      drug1Code: 'amox-500',
      drug1Name: 'amoxicillin',
      drug2Code: '1191',
      drug2Name: 'aspirin',
      severity: 'MAJOR',
      recommendation: 'Something.',
    };

    component.submit();

    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('#ddi-drug1-code')?.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#ddi-drug2-code')?.hasAttribute('aria-invalid')).toBeFalse();
    expect(interactionService.create).not.toHaveBeenCalled();
  });

  it('surfaces the retired-pair refusal verbatim so the admin knows to reactivate', () => {
    setup(['ROLE_SUPER_ADMIN'], []);
    const backendMessage =
      'An interaction between these two drugs exists but was retired; reactivate it instead of re-creating it.';
    interactionService.create.and.returnValue(
      throwError(() => ({ status: 400, error: { message: backendMessage } }) as unknown),
    );
    component.form = {
      drug1Code: '11289',
      drug1Name: 'warfarin',
      drug2Code: '1191',
      drug2Name: 'aspirin',
      severity: 'MAJOR',
      recommendation: 'Avoid.',
    };

    component.submit();

    expect(toast.error).toHaveBeenCalledWith(backendMessage);
  });

  it('shows reactivate — not edit/deactivate — on retired rows, and calls it through', () => {
    const retired = entry({ id: 'i-ret', active: false });
    setup(['ROLE_SUPER_ADMIN'], [retired]);
    interactionService.reactivate.and.returnValue(of({ ...retired, active: true }));

    expect(
      fixture.nativeElement.querySelector('[data-testid="ddi-reactivate-i-ret"]'),
    ).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="ddi-edit-i-ret"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="ddi-deactivate-i-ret"]')).toBeNull();

    component.reactivate(retired);

    expect(interactionService.reactivate).toHaveBeenCalledWith('i-ret');
    expect(interactionService.list).toHaveBeenCalledTimes(2);
  });

  it('reloads with activeOnly=false when the retired toggle is on', () => {
    setup(['ROLE_SUPER_ADMIN'], [entry({})]);

    component.setShowInactive(true);

    expect(interactionService.list).toHaveBeenCalledWith('', false);
  });

  it('deactivates only through the confirm modal, whose copy owns the blast radius', () => {
    const row = entry({ id: 'i-1' });
    setup(['ROLE_SUPER_ADMIN'], [row]);
    interactionService.deactivate.and.returnValue(of({ ...row, active: false }));

    component.confirmDeactivate(row);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="ddi-deactivate-modal"]'),
    ).not.toBeNull();

    component.executeDeactivate();

    expect(interactionService.deactivate).toHaveBeenCalledWith('i-1');
  });

  it('filters client-side by name or code', () => {
    setup(
      ['ROLE_SUPER_ADMIN'],
      [
        entry({ id: 'i-1', drug1Name: 'warfarin' }),
        entry({ id: 'i-2', drug1Name: 'digoxin', drug1Code: '6835' }),
      ],
    );

    component.searchTerm.set('digo');
    fixture.detectChanges();

    expect(component.filtered().map((i) => i.id)).toEqual(['i-2']);
  });

  for (const role of ['ROLE_PHARMACIST', 'ROLE_HOSPITAL_ADMIN']) {
    it(`${role} reads the shared list but is offered no add, edit, retire or reactivate`, () => {
      setup([role], [entry({ id: 'i-1' }), entry({ id: 'i-ret', active: false })]);
      const el: HTMLElement = fixture.nativeElement;

      expect(el.querySelector('[data-testid="ddi-row-i-1"]')).not.toBeNull();
      expect(el.querySelector('[data-testid="ddi-add"]')).toBeNull();
      expect(el.querySelector('[data-testid="ddi-edit-i-1"]')).toBeNull();
      expect(el.querySelector('[data-testid="ddi-deactivate-i-1"]')).toBeNull();
      expect(el.querySelector('[data-testid="ddi-reactivate-i-ret"]')).toBeNull();
      expect(el.querySelector('[data-testid="ddi-read-only"]')).not.toBeNull();
    });
  }

  it('the platform administrator is offered the controls and no read-only note', () => {
    setup(['ROLE_SUPER_ADMIN'], [entry({ id: 'i-1' })]);
    const el: HTMLElement = fixture.nativeElement;

    expect(el.querySelector('[data-testid="ddi-add"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="ddi-edit-i-1"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="ddi-read-only"]')).toBeNull();
  });

  it('a 403 on save says the list is platform-maintained, closes the form and drops the controls', () => {
    setup(['ROLE_SUPER_ADMIN'], [entry({ id: 'i-1' })]);
    interactionService.create.and.returnValue(
      throwError(() => ({ status: 403, error: { message: 'Access denied' } }) as unknown),
    );
    component.openCreate();
    component.form = {
      drug1Code: '11289',
      drug1Name: 'warfarin',
      drug2Code: '1191',
      drug2Name: 'aspirin',
      severity: 'MAJOR',
      recommendation: 'Avoid.',
    };

    component.submit();
    fixture.detectChanges();

    expect(toast.error).toHaveBeenCalledWith('DRUG_INTERACTIONS.PLATFORM_ONLY');
    expect(component.modalOpen()).toBeFalse();
    expect(component.saving()).toBeFalse();
    expect(component.canManage()).toBeFalse();
    expect(fixture.nativeElement.querySelector('[data-testid="ddi-add"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="ddi-read-only"]')).not.toBeNull();
  });

  it('a 403 on retire or reactivate is handled the same way', () => {
    const row = entry({ id: 'i-1' });
    const retired = entry({ id: 'i-ret', active: false });
    setup(['ROLE_SUPER_ADMIN'], [row, retired]);
    const refused = throwError(() => ({ status: 403 }) as unknown);
    interactionService.deactivate.and.returnValue(refused);
    interactionService.reactivate.and.returnValue(refused);

    component.confirmDeactivate(row);
    component.executeDeactivate();
    expect(component.deactivateTarget()).toBeNull();
    expect(component.deactivating()).toBeFalse();

    component.reactivate(retired);
    expect(component.reactivatingId()).toBeNull();

    expect(toast.error).toHaveBeenCalledWith('DRUG_INTERACTIONS.PLATFORM_ONLY');
    expect(toast.error).not.toHaveBeenCalledWith('DRUG_INTERACTIONS.DEACTIVATE_ERROR');
    expect(component.canManage()).toBeFalse();
  });
});

/**
 * #1763 (Rex): the component tests above stub the service, so they never meet
 * the error interceptor. A stale session refused a write must stay on this
 * page with the list kept and the controls dropped — not be sent to /error/403.
 */
describe('DrugInteractionsComponent through the real error interceptor', () => {
  let fixture: ComponentFixture<DrugInteractionsComponent>;
  let component: DrugInteractionsComponent;
  let httpMock: HttpTestingController;
  let router: jasmine.SpyObj<Router>;
  let toast: jasmine.SpyObj<ToastService>;

  const row: DrugInteractionEntry = {
    id: 'i-1',
    drug1Code: '11289',
    drug1Name: 'warfarin',
    drug2Code: '1191',
    drug2Name: 'aspirin',
    severity: 'MAJOR',
    recommendation: 'Avoid unless a specific indication exists.',
    active: true,
  };
  const retired: DrugInteractionEntry = { ...row, id: 'i-ret', active: false };

  beforeEach(() => {
    clearReportedSilent403s();
    const auth = jasmine.createSpyObj(
      'AuthService',
      [
        'getRefreshToken',
        'getUserProfile',
        'logout',
        'getToken',
        'isExpired',
        'isTokenForShownAccount',
      ],
      { sessionEnded$: new Subject<void>() },
    );
    auth.isTokenForShownAccount.and.returnValue(true);
    auth.getToken.and.returnValue(null);
    auth.isExpired.and.returnValue(true);
    auth.getRefreshToken.and.returnValue(null);
    auth.getUserProfile.and.returnValue(null);
    router = jasmine.createSpyObj<Router>('Router', ['navigate']);
    router.navigate.and.resolveTo(true);
    const impersonation = jasmine.createSpyObj('ImpersonationService', [
      'isActive',
      'forceStop',
      'currentSupportSession',
    ]);
    impersonation.isActive.and.returnValue(false);
    impersonation.currentSupportSession.and.returnValue(null);
    const sessionScope = jasmine.createSpyObj('SessionScopeService', ['hydrate', 'forgetHospital']);
    sessionScope.hydrate.and.returnValue(of(null));
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);

    TestBed.configureTestingModule({
      imports: [DrugInteractionsComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withInterceptors([errorInterceptor])),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        { provide: OidcAuthService, useValue: { signInAgain: () => false } },
        { provide: Router, useValue: router },
        { provide: ImpersonationService, useValue: impersonation },
        { provide: SessionScopeService, useValue: sessionScope },
        { provide: ToastService, useValue: toast },
        {
          provide: RoleContextService,
          useValue: {
            // A stale session: the client still believes it is the platform admin.
            hasAnyActiveRole: (roles: string[]) => roles.includes('ROLE_SUPER_ADMIN'),
            isSuperAdmin: () => true,
            effectiveHospitalIdForRequest: () => null,
            noteRefusal: jasmine.createSpy('noteRefusal'),
          },
        },
      ],
    });
    httpMock = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(DrugInteractionsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    httpMock
      .expectOne((req) => req.method === 'GET' && req.url === '/drug-interactions')
      .flush([row, retired]);
    fixture.detectChanges();
  });

  afterEach(() => httpMock.verify());

  function expectReadOnlyOnPage(): void {
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(router.navigate).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith('DRUG_INTERACTIONS.PLATFORM_ONLY');
    expect(component.canManage()).toBeFalse();
    expect(el.querySelector('[data-testid="ddi-row-i-1"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="ddi-add"]')).toBeNull();
    expect(el.querySelector('[data-testid="ddi-read-only"]')).not.toBeNull();
  }

  it('a refused create keeps the list on the page, read-only', () => {
    component.openCreate();
    component.form = {
      drug1Code: '11289',
      drug1Name: 'warfarin',
      drug2Code: '1191',
      drug2Name: 'aspirin',
      severity: 'MAJOR',
      recommendation: 'Avoid.',
    };
    component.submit();
    httpMock
      .expectOne((req) => req.method === 'POST' && req.url === '/drug-interactions')
      .flush(null, { status: 403, statusText: 'Forbidden' });

    expect(component.modalOpen()).toBeFalse();
    expectReadOnlyOnPage();
  });

  it('a refused edit keeps the list on the page, read-only', () => {
    component.openEdit(row);
    component.submit();
    httpMock
      .expectOne((req) => req.method === 'PUT' && req.url === '/drug-interactions/i-1')
      .flush(null, { status: 403, statusText: 'Forbidden' });

    expectReadOnlyOnPage();
  });

  it('a refused retire keeps the list on the page, read-only', () => {
    component.confirmDeactivate(row);
    component.executeDeactivate();
    httpMock
      .expectOne((req) => req.method === 'PUT' && req.url === '/drug-interactions/i-1/deactivate')
      .flush(null, { status: 403, statusText: 'Forbidden' });

    expect(component.deactivateTarget()).toBeNull();
    expectReadOnlyOnPage();
  });

  it('a refused reactivate keeps the list on the page, read-only', () => {
    component.reactivate(retired);
    httpMock
      .expectOne((req) => req.method === 'PUT' && req.url === '/drug-interactions/i-ret/reactivate')
      .flush(null, { status: 403, statusText: 'Forbidden' });

    expect(component.reactivatingId()).toBeNull();
    expectReadOnlyOnPage();
  });
});
