import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { expectKeyboardModal } from '../testing/modal-dialog-keyboard';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';

import { BirthPlanTabComponent } from './birth-plan-tab';
import { BirthPlanResponse, BirthPlanService } from '../services/birth-plan.service';
import { PageResponse } from '../services/maternity.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The birth-plan worklist of the maternity page. Asserted through the rendered
 * DOM in French (the #661 shape): a translated header, an empty state and a
 * status badge only count once the page shows them.
 */
describe('BirthPlanTabComponent', () => {
  let fixture: ComponentFixture<BirthPlanTabComponent>;
  let service: jasmine.SpyObj<BirthPlanService>;
  let toast: jasmine.SpyObj<ToastService>;
  let roleCtx: RoleContextStub;

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const texts = (selector: string): string[] =>
    Array.from(host().querySelectorAll(selector)).map((el) => {
      const label = el.cloneNode(true) as HTMLElement;
      label.querySelectorAll('.worklist-count').forEach((badge) => badge.remove());
      return label.textContent?.trim() ?? '';
    });

  function page(content: BirthPlanResponse[]): PageResponse<BirthPlanResponse> {
    return { content, totalElements: content.length, totalPages: 1, number: 0, size: 20 };
  }

  function plan(overrides: Partial<BirthPlanResponse> = {}): BirthPlanResponse {
    return {
      id: 'bp-1',
      patientId: 'p-1',
      introduction: {
        patientName: 'Awa Traoré',
        placeOfBirth: 'CHU Yalgado',
        healthcareProvider: 'Sage-femme Ouédraogo',
      },
      providerReviewed: false,
      ...overrides,
    } as BirthPlanResponse;
  }

  function create(roles: string[], plans: BirthPlanResponse[] = [plan()]): void {
    service.search.and.returnValue(of(page(plans)));
    roleCtx.set({ roles });
    fixture = TestBed.createComponent(BirthPlanTabComponent);
    fixture.detectChanges();
  }

  beforeEach(() => {
    service = jasmine.createSpyObj<BirthPlanService>('BirthPlanService', [
      'search',
      'pendingReview',
      'delete',
      'getById',
    ]);
    service.pendingReview.and.returnValue(of(page([])));
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    roleCtx = roleContextStub({ superAdmin: false, hospitalId: 'h-1', roles: [] });
    const auth = jasmine.createSpyObj<AuthService>('AuthService', ['getHospitalId']);
    auth.getHospitalId.and.returnValue('h-1');

    TestBed.configureTestingModule({
      imports: [BirthPlanTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: BirthPlanService, useValue: service },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: toast },
        { provide: RoleContextService, useValue: roleCtx },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      MATERNITY: { PATIENT: 'Patiente', WORKLIST_ALL: 'Tous' },
      BIRTH_PLAN: {
        NONE: 'Aucun projet de naissance',
        PENDING_REVIEW: 'À valider',
        REVIEWED: 'Validé',
        NEW: 'Nouveau projet',
        LOAD_ERROR: 'Chargement impossible',
      },
    });
  });

  it('keeps edited wishes when the user declines to discard them', async () => {
    create(['ROLE_MIDWIFE']);
    const component = fixture.componentInstance;
    component.openCreatePlan();
    component.planForm.additionalWishes = 'Test';
    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    await component.requestPlanClose();
    expect(component.showPlanModal()).toBeTrue();
  });

  it('r101 follow-up: a filter tab or a page never reads while the plan form shows a day the field refuses; a re-read after a change still does', () => {
    create(['ROLE_MIDWIFE']);
    const c = fixture.componentInstance;
    c.openCreatePlan();
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '#bp-edd',
    )!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    const before = service.search.calls.count();
    c.setFilter('reviewed');
    expect(service.search.calls.count()).toBe(before);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    // Review of #1674: the refused tab and page do not move; they still name the rows on screen.
    expect(c.filter()).toBe('all');
    c.totalPages.set(3);
    c.next();
    expect(c.page()).toBe(0);
    c.page.set(1);
    c.prev();
    expect(c.page()).toBe(1);
    c.page.set(0);
    expect(service.search.calls.count()).toBe(before);
    c.reloadAfterChange(false);
    expect(service.search.calls.count()).toBe(before + 1);
    type(input, '01/02/2026');
    c.setFilter('all');
    expect(service.search.calls.count()).toBe(before + 2);
  });

  it('lists the plans for the hospital with translated headers and status', () => {
    create(['ROLE_MIDWIFE']);
    expect(service.search).toHaveBeenCalledWith(jasmine.objectContaining({ hospitalId: 'h-1' }));
    expect(texts('th')[0]).toBe('Patiente');
    const row = texts('tbody tr td');
    expect(row[0]).toBe('Awa Traoré');
    expect(row[2]).toBe('CHU Yalgado');
    expect(texts('.status-badge')).toEqual(['À valider']);
  });

  it('shows the translated empty state when there is nothing to list', () => {
    create(['ROLE_MIDWIFE'], []);
    expect(texts('.empty-state h3')).toEqual(['Aucun projet de naissance']);
    expect(host().querySelector('table')).toBeNull();
  });

  it('counts server totals per hospital and patient without querying restricted nurse worklists', () => {
    create(['ROLE_NURSE']);
    service.search.and.callFake((params = {}) =>
      of({
        content: [],
        totalElements: params.providerReviewed ? 12 : 47,
        totalPages: 3,
        number: 0,
        size: 1,
      }),
    );
    fixture.componentInstance.onFilterPatientPicked({ id: 'patient-selected' } as never);
    fixture.detectChanges();
    expect(
      Array.from(host().querySelectorAll('.worklist-count')).map((el) => el.textContent?.trim()),
    ).toEqual(['47', '12']);
    expect(service.search).toHaveBeenCalledWith({
      hospitalId: 'h-1',
      patientId: 'patient-selected',
      providerReviewed: true,
      page: 0,
      size: 1,
    });
    expect(service.pendingReview).not.toHaveBeenCalled();
  });

  it('gives a nurse edit but not review, delete or the pending-review worklist', () => {
    create(['ROLE_NURSE']);
    const tabs = texts('.tab-btn');
    expect(tabs).not.toContain('À valider');
    expect(host().querySelector('.filter-bar .btn-primary')).not.toBeNull();
    const titles = Array.from(host().querySelectorAll('.actions-cell button')).map((b) =>
      b.getAttribute('title'),
    );
    expect(titles).toEqual(['COMMON.VIEW', 'COMMON.EDIT']);
  });

  it('gives a midwife review and delete on an unreviewed plan', () => {
    create(['ROLE_MIDWIFE']);
    expect(texts('.tab-btn')).toContain('À valider');
    const titles = Array.from(host().querySelectorAll('.actions-cell button')).map((b) =>
      b.getAttribute('title'),
    );
    expect(titles).toEqual(['COMMON.VIEW', 'COMMON.EDIT', 'BIRTH_PLAN.REVIEW', 'COMMON.DELETE']);
  });

  it('offers no write control to a read-only role', () => {
    create(['ROLE_RECEPTIONIST']);
    expect(host().querySelector('.filter-bar .btn-primary')).toBeNull();
    const titles = Array.from(host().querySelectorAll('.actions-cell button')).map((b) =>
      b.getAttribute('title'),
    );
    expect(titles).toEqual(['COMMON.VIEW']);
  });

  it('reads the pending-review worklist from its own endpoint', () => {
    create(['ROLE_MIDWIFE']);
    const pending = Array.from(host().querySelectorAll('.tab-btn')).find((b) =>
      b.textContent?.trim().startsWith('À valider'),
    ) as HTMLElement;
    pending.click();
    fixture.detectChanges();
    expect(service.pendingReview).toHaveBeenCalledWith('h-1', 0);
  });

  it('keeps the pending-review worklist readable by a super-admin without write controls', () => {
    create(['ROLE_SUPER_ADMIN']);
    expect(fixture.componentInstance.canSeePendingReview).toBeTrue();
    expect(host().querySelector('.filter-bar .btn-primary')).toBeNull();
    const titles = Array.from(host().querySelectorAll('.actions-cell button')).map((b) =>
      b.getAttribute('title'),
    );
    expect(titles).toEqual(['COMMON.VIEW']);
    fixture.componentInstance.setFilter('pending-review');
    expect(service.pendingReview).toHaveBeenCalledWith('h-1', 0);
  });

  it('toasts the translated error when the list cannot load', () => {
    service.search.and.returnValue(throwError(() => new Error('500')));
    roleCtx.set({ roles: ['ROLE_MIDWIFE'] });
    fixture = TestBed.createComponent(BirthPlanTabComponent);
    fixture.detectChanges();
    expect(toast.error).toHaveBeenCalledWith('Chargement impossible');
    expect(fixture.componentInstance.loading()).toBeFalse();
  });

  describe('keyboard modals (QA D1004)', () => {
    afterEach(() => (fixture.nativeElement as HTMLElement).remove());

    it('"Nouveau plan de naissance": focus moves in, Escape closes, focus returns', () => {
      create(['ROLE_MIDWIFE']);
      document.body.appendChild(fixture.nativeElement);
      const opener = host().querySelector<HTMLElement>('.filter-bar .btn-primary')!;
      expectKeyboardModal(fixture, opener);
    });
  });
  describe('QA D1241: removing a plan asks why and says what happened', () => {
    const component = () => fixture.componentInstance;

    it('asks a reason in the shared dialog and sends it as ?reason=', () => {
      create(['ROLE_MIDWIFE']);
      service.delete.and.returnValue(of(undefined));
      service.getById.and.returnValue(throwError(() => ({ status: 404 })));
      component().confirmDelete(plan());
      fixture.detectChanges();
      expect(host().querySelector('[data-testid="reason-dialog"]')).not.toBeNull();
      expect(service.delete).not.toHaveBeenCalled();

      component().submitDelete('Saisi pour la mauvaise patiente');
      expect(service.delete).toHaveBeenCalledWith('bp-1', 'Saisi pour la mauvaise patiente');
      expect(toast.success).toHaveBeenCalledWith('BIRTH_PLAN.DELETED');
    });

    it('a reviewed plan is announced as withdrawn, kept for the record', () => {
      const reviewed = plan({ providerReviewed: true });
      create(['ROLE_MIDWIFE'], [reviewed]);
      expect(component().isReviewed(reviewed)).toBeTrue();
      service.delete.and.returnValue(of(undefined));
      service.getById.and.returnValue(
        of({ ...reviewed, withdrawnAt: '2026-11-02T08:00:00', withdrawalReason: 'Doublon' }),
      );
      component().confirmDelete(reviewed);
      fixture.detectChanges();
      component().submitDelete('Doublon');
      expect(toast.success).toHaveBeenCalledWith('BIRTH_PLAN.WITHDRAWN');
    });
  });
  describe('review of #1802: an answer that comes late touches nothing of what is on screen now', () => {
    for (const ending of ['answers', 'fails'] as const) {
      it(`the list of a filter that ${ending} after another filter was chosen does not replace the one chosen`, () => {
        const slow = new Subject<PageResponse<BirthPlanResponse>>();
        service.search.and.returnValue(slow);
        roleCtx.set({ roles: ['ROLE_MIDWIFE'] });
        fixture = TestBed.createComponent(BirthPlanTabComponent);
        fixture.detectChanges();
        const cmp = fixture.componentInstance;
        service.search.and.returnValue(of(page([plan({ id: 'bp-reviewed' })])));
        cmp.setFilter('reviewed');
        expect(cmp.plans().map((p) => p.id)).toEqual(['bp-reviewed']);

        if (ending === 'answers')
          slow.next(page([plan({ id: 'bp-all-1' }), plan({ id: 'bp-all-2' })]));
        else slow.error(new Error('500'));

        expect(cmp.plans().map((p) => p.id)).toEqual(['bp-reviewed']);
        expect(cmp.loading()).toBeFalse();
        expect(toast.error).not.toHaveBeenCalled();
      });
    }

    for (const ending of ['saved', 'failed'] as const) {
      it(`a removal that ends (${ending}) after its dialog was closed and another plan's opened leaves that one open`, () => {
        create(['ROLE_MIDWIFE'], [plan({ id: 'bp-a' }), plan({ id: 'bp-b' })]);
        const cmp = fixture.componentInstance;
        const pending = new Subject<void>();
        service.delete.and.returnValue(pending);
        service.getById.and.returnValue(throwError(() => ({ status: 404 })));
        cmp.confirmDelete(plan({ id: 'bp-a' }));
        cmp.submitDelete('Doublon');
        expect(cmp.deleteBusy()).toBeTrue();

        cmp.closeDelete();
        cmp.confirmDelete(plan({ id: 'bp-b' }));
        expect(cmp.deleteBusy()).toBeTrue(); // held until the answer of its request (review of #1809)
        const listReads = service.search.calls.count();
        if (ending === 'saved') pending.next();
        else pending.error({ status: 409, error: { message: 'Refusé pour bp-a' } });

        expect(cmp.showDeleteConfirm()).toBeTrue();
        expect(cmp.deleteTarget()?.id).toBe('bp-b');
        expect(toast.success).not.toHaveBeenCalled();
        if (ending === 'saved') {
          expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
          expect(toast.error).not.toHaveBeenCalled();
        } else {
          expect(toast.error).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FAILED');
        }
        expect(service.search.calls.count()).toBeGreaterThan(listReads);
      });
    }

    it('a removal that ends after the tab was left reads nothing and is said in one sentence', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      const pending = new Subject<void>();
      service.delete.and.returnValue(pending);
      service.getById.and.returnValue(throwError(() => ({ status: 404 })));
      cmp.confirmDelete(plan());
      cmp.submitDelete('Doublon');
      const listReads = service.search.calls.count();
      fixture.destroy();

      pending.next();

      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
      expect(service.search.calls.count()).toBe(listReads);
    });

    // Fourth review of #1809: « Modifier », Save, Escape while it is on its way, « Modifier » again
    // on the same row before the answer: the dialog kept the values from before the save.
    describe('fourth review of #1809: the plan form opened again while its save is on its way', () => {
      const stored = (id = 'bp-a') =>
        plan({
          id,
          introduction: { patientName: 'Patiente Test 01', expectedDueDate: '2027-03-01' },
          flexibilityAcknowledgment: true,
          additionalWishes: 'before',
        } as never);
      let update: jasmine.Spy;
      let pending: Subject<BirthPlanResponse>;

      function sendEdit(): BirthPlanTabComponent {
        create(['ROLE_MIDWIFE'], [stored(), stored('bp-b')]);
        const cmp = fixture.componentInstance;
        pending = new Subject<BirthPlanResponse>();
        update = (service as unknown as { update: jasmine.Spy }).update = jasmine
          .createSpy('update')
          .and.returnValue(pending);
        cmp.openEditPlan(stored());
        cmp.planForm.additionalWishes = 'after';
        cmp.submitPlan();
        expect(update).toHaveBeenCalledTimes(1);
        cmp.closePlanModal();
        toast.success.calls.reset();
        return cmp;
      }

      it('left as it was, it is closed by the answer: the values from before the save cannot be sent', () => {
        const cmp = sendEdit();
        cmp.openEditPlan(stored());
        fixture.detectChanges();

        pending.next(stored());
        fixture.detectChanges();

        expect(cmp.showPlanModal()).toBeFalse();
        expect(toast.success).toHaveBeenCalledOnceWith('BIRTH_PLAN.UPDATED');
        expect(toast.info).not.toHaveBeenCalled();
        expect(update).toHaveBeenCalledTimes(1);
      });

      it('typed in, it keeps what was typed and refuses to be sent until it is opened again', () => {
        const cmp = sendEdit();
        cmp.openEditPlan(stored());
        cmp.planForm.additionalWishes = 'typed since';
        const listReads = service.search.calls.count();

        pending.next(stored());
        fixture.detectChanges();

        expect(cmp.showPlanModal()).toBeTrue();
        expect(cmp.planForm.additionalWishes).toBe('typed since');
        expect(cmp.planScope.stale()).toBeTrue();
        expect(toast.warning).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FORM_STALE');
        expect(toast.success).not.toHaveBeenCalled();
        // The list shows what was saved.
        expect(service.search.calls.count()).toBeGreaterThan(listReads);
        cmp.submitPlan();
        expect(update).toHaveBeenCalledTimes(1);

        cmp.openEditPlan(stored());
        expect(cmp.planScope.stale()).toBeFalse();
      });

      it('opened on ANOTHER row meanwhile, that dialog is left as it is', () => {
        const cmp = sendEdit();
        cmp.openEditPlan(stored('bp-b'));
        cmp.planForm.additionalWishes = 'typed since';

        pending.next(stored());
        fixture.detectChanges();

        expect(cmp.showPlanModal()).toBeTrue();
        expect(cmp.editingPlanId()).toBe('bp-b');
        expect(cmp.planForm.additionalWishes).toBe('typed since');
        expect(cmp.planScope.stale()).toBeFalse();
        expect(toast.success).not.toHaveBeenCalled();
        expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
      });
    });

    it('review of #1809: a plan sent for one patient that ends after another was picked in the dialog leaves her dialog as it is', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      const pending = new Subject<BirthPlanResponse>();
      const sent = ((service as unknown as { create: jasmine.Spy }).create = jasmine
        .createSpy('create')
        .and.returnValue(pending));
      cmp.openCreatePlan();
      cmp.onPlanPatientPicked({ id: 'p-a', firstName: 'Awa', lastName: 'Test' } as never);
      cmp.planForm.introduction.patientName = 'Patiente Test 01';
      cmp.planForm.introduction.expectedDueDate = '2027-03-01';
      cmp.planForm.flexibilityAcknowledgment = true;
      cmp.submitPlan();
      expect(sent).toHaveBeenCalledTimes(1);

      cmp.onPlanPatientPicked({ id: 'p-b', firstName: 'Bintou', lastName: 'Test' } as never);
      expect(cmp.planSaving()).toBeTrue();
      toast.success.calls.reset();
      pending.next(plan());

      expect(cmp.showPlanModal()).toBeTrue();
      expect(cmp.planForm.patientId).toBe('p-b');
      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
      expect(cmp.planSaving()).toBeFalse();
    });

    for (const [changed, change] of [
      [
        'patient',
        (cmp: BirthPlanTabComponent) => cmp.onFilterPatientPicked({ id: 'p-b' } as never),
      ],
      ['filter', (cmp: BirthPlanTabComponent) => cmp.setFilter('reviewed')],
    ] as const) {
      it(`second review of #1809: the plans shown are not left, nor their pages, under the ${changed} chosen next whose read fails`, () => {
        service.search.and.returnValue(
          of({ ...page([plan({ id: 'bp-a1' }), plan({ id: 'bp-a2' })]), totalPages: 3 }),
        );
        roleCtx.set({ roles: ['ROLE_MIDWIFE'] });
        fixture = TestBed.createComponent(BirthPlanTabComponent);
        fixture.detectChanges();
        const cmp = fixture.componentInstance;
        cmp.onFilterPatientPicked({ id: 'p-a' } as never);
        expect(cmp.plans().map((p) => p.id)).toEqual(['bp-a1', 'bp-a2']);
        expect(cmp.totalPages()).toBe(3);

        const failing = new Subject<PageResponse<BirthPlanResponse>>();
        service.search.and.returnValue(failing);
        (service as unknown as { pendingReview: jasmine.Spy }).pendingReview ??=
          jasmine.createSpy();
        change(cmp);
        // Not even while the next list is being read.
        expect(cmp.plans()).toEqual([]);
        expect(cmp.totalPages()).toBe(0);
        failing.error(new Error('500'));

        expect(cmp.plans()).toEqual([]);
        expect(cmp.totalPages()).toBe(0);
        expect(cmp.loading()).toBeFalse();
      });
    }
  });
});
