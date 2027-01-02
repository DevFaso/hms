import { provideRouter } from '@angular/router';
import { expectKeyboardModal } from '../testing/modal-dialog-keyboard';
import { ChangeDetectorRef } from '@angular/core';
import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { HttpErrorResponse, provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';

import {
  UltrasoundTabComponent,
  hasUltrasoundFinding,
  normalContradictsObservation,
  noFetusContradictsObservation,
  anomalyDescriptionContradictsAnswer,
  storedReportRecordsAFinding,
} from './ultrasound-tab';
import {
  UltrasoundOrderResponse,
  UltrasoundReportResponse,
  UltrasoundService,
} from '../services/ultrasound.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { RoleContextStub, roleContextStub } from '../testing/role-context.stub';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The ultrasound worklists of the maternity page. Asserted through the rendered
 * DOM in French (the #661 shape): scan type and status render through a key
 * built in the template, so only the DOM shows whether the key resolves.
 */
describe('UltrasoundTabComponent', () => {
  // One test pins today; this is a no-op for the others.
  afterEach(() => jasmine.clock().uninstall());

  let fixture: ComponentFixture<UltrasoundTabComponent>;
  let service: jasmine.SpyObj<UltrasoundService>;
  let toast: jasmine.SpyObj<ToastService>;
  let roleCtx: RoleContextStub;

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const texts = (selector: string): string[] =>
    Array.from(host().querySelectorAll(selector)).map((el) => {
      const label = el.cloneNode(true) as HTMLElement;
      label.querySelectorAll('.worklist-count').forEach((badge) => badge.remove());
      return label.textContent?.trim() ?? '';
    });
  const actionTitles = (): (string | null)[] =>
    Array.from(host().querySelectorAll('.actions-cell button')).map((b) => b.getAttribute('title'));

  function order(overrides: Partial<UltrasoundOrderResponse> = {}): UltrasoundOrderResponse {
    return {
      id: 'us-1',
      patientId: 'p-1',
      patientDisplayName: 'Awa Traoré',
      hospitalId: 'h-1',
      scanType: 'ANATOMY_SCAN',
      status: 'ORDERED',
      gestationalAgeAtOrder: 20,
      ...overrides,
    };
  }

  function create(roles: string[], orders: UltrasoundOrderResponse[] = [order()]): void {
    service.ordersByHospital.and.returnValue(of(orders));
    roleCtx.set({ roles });
    fixture = TestBed.createComponent(UltrasoundTabComponent);
    fixture.detectChanges();
  }

  beforeEach(() => {
    service = jasmine.createSpyObj<UltrasoundService>('UltrasoundService', [
      'ordersByHospital',
      'pendingOrders',
      'highRiskOrders',
      'followUpRequired',
      'anomalies',
      'cancelOrder',
      'createOrder',
      'updateOrder',
      'submitReport',
    ]);
    service.pendingOrders.and.returnValue(of([]));
    service.anomalies.and.returnValue(of([]));
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    roleCtx = roleContextStub({ superAdmin: false, hospitalId: 'h-1', roles: [] });
    const auth = jasmine.createSpyObj<AuthService>('AuthService', ['getHospitalId']);

    TestBed.configureTestingModule({
      imports: [UltrasoundTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: UltrasoundService, useValue: service },
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: toast },
        { provide: RoleContextService, useValue: roleCtx },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      ULTRASOUND: {
        WORKLIST_ALL: 'Toutes',
        WORKLIST_PENDING: 'En attente',
        WORKLIST_ANOMALIES: 'Anomalies',
        TYPE_ANATOMY_SCAN: 'Échographie morphologique',
        STATUS_ORDERED: 'Prescrite',
        NO_ORDERS: 'Aucune demande',
        NO_REPORTS: 'Aucun compte rendu',
        LOAD_ERROR: 'Chargement impossible',
      },
      PORTAL: {
        ENUM: {
          IMAGING_ORDER_PRIORITY: {
            ROUTINE: 'Routine',
            URGENT: 'Urgente',
            STAT: 'Immédiat (STAT)',
          },
        },
      },
    });
  });

  it('r101 follow-up: a worklist tab never reads while the order form shows a day the field refuses; a re-read after a change still does', () => {
    // Today is pinned (released by the afterEach at the top): 1 February 2030, typed
    // further down, is accepted only while it is not in the past.
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(2026, 10, 7, 10, 0));
    create(['ROLE_MIDWIFE']);
    const c = fixture.componentInstance;
    c.openCreateOrder();
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '#us-date',
    )!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    const shown = c.worklist();
    expect(shown).not.toBe('pending');
    const before = service.pendingOrders.calls.count();
    c.setWorklist('pending');
    expect(service.pendingOrders.calls.count()).toBe(before);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    // Review of #1674: the refused tab is not selected; it still names the rows on screen.
    expect(c.worklist()).toBe(shown);
    // A day the field accepts (the scheduled day has a floor): the tab moves and reads, and a
    // re-read after a change reads it again unchecked.
    type(input, '01/02/2030');
    c.setWorklist('pending');
    expect(c.worklist()).toBe('pending');
    expect(service.pendingOrders.calls.count()).toBe(before + 1);
    type(input, '31/02/2026');
    c.reloadAfterChange(false);
    expect(service.pendingOrders.calls.count()).toBe(before + 2);
  });

  it('patient MRN and priority filters preserve the loaded order sequence', () => {
    create(
      ['ROLE_SUPER_ADMIN'],
      [
        order({ id: 'a', patientMrn: 'CHW5624', priority: 'URGENT' }),
        order({ id: 'b', patientMrn: 'CHW5624', priority: 'ROUTINE' }),
      ],
    );
    const cmp = fixture.componentInstance;
    cmp.orderSearch.set('5624');
    cmp.orderPriority.set('URGENT');
    expect(cmp.visibleOrders().map((row) => row.id)).toEqual(['a']);
    expect(cmp.orders().map((row) => row.id)).toEqual(['a', 'b']);
  });

  it('QA D1117: the priority reads in French in the list, the view and the order form', () => {
    create(['ROLE_MIDWIFE'], [order({ priority: 'STAT' })]);
    expect(texts('tbody td')).toContain('Immédiat (STAT)');
    expect(host().textContent).not.toContain('STAT ');

    fixture.componentInstance.openOrder(order({ priority: 'URGENT' }));
    fixture.detectChanges();
    expect(host().textContent).toContain('Urgente');

    fixture.componentInstance.openCreateOrder();
    fixture.detectChanges();
    const options = Array.from(host().querySelectorAll('#us-priority option')).map((o) =>
      o.textContent?.trim(),
    );
    expect(options).toEqual(['Routine', 'Urgente', 'Immédiat (STAT)']);
  });

  it('QA D1447: a past date and a scan count below 1 are refused on the field, and the time is a time input', () => {
    create(['ROLE_MIDWIFE']);
    const cmp = fixture.componentInstance;
    const sent = service.createOrder.and.returnValue(of(order()) as never);
    (cmp as unknown as { hospitalId: string }).hospitalId = 'h1';
    cmp.openCreateOrder();
    fixture.detectChanges();
    // QA R101-06: the 24-hour time field (HH:mm), not the browser's native time input.
    expect(
      host().querySelector<HTMLInputElement>('#us-time')?.hasAttribute('data-time-field'),
    ).toBeTrue();
    expect(host().querySelector<HTMLInputElement>('#us-date')?.min).toBe(cmp.orderDateMin());

    cmp.orderForm.patientId = 'p1';
    cmp.orderForm.scheduledDate = '2026-09-01';
    cmp.submitOrder();
    expect(sent).not.toHaveBeenCalled();
    expect(host().querySelector('#us-date')?.getAttribute('aria-invalid')).toBe('true');

    cmp.orderForm.scheduledDate = undefined;
    cmp.orderForm.scanCountForPregnancy = -1;
    cmp.submitOrder();
    expect(sent).not.toHaveBeenCalled();
    expect(host().querySelector('#us-scan-count')?.getAttribute('aria-invalid')).toBe('true');
    expect(host().querySelector('#us-date')?.getAttribute('aria-invalid')).not.toBe('true');

    cmp.orderForm.scanCountForPregnancy = 2;
    cmp.submitOrder();
    expect(sent).toHaveBeenCalledTimes(1);
  });

  it('QA D1447: an order whose date has passed stays editable on its other fields', () => {
    create(['ROLE_MIDWIFE']);
    const cmp = fixture.componentInstance;
    const sent = service.updateOrder.and.returnValue(of(order()) as never);
    (cmp as unknown as { hospitalId: string }).hospitalId = 'h1';
    cmp.openEditOrder(
      order({
        scheduledDate: '2026-09-01',
        scanCountForPregnancy: -1,
        scheduledTime: '99:99 demain',
      }),
    );
    fixture.detectChanges();
    expect(cmp.orderDateMin()).toBe('2026-09-01');
    cmp.orderForm.clinicalIndication = 'contrôle';
    cmp.submitOrder();
    expect(sent).toHaveBeenCalledTimes(1);
    expect(sent.calls.mostRecent().args[1].scheduledTime).toBe('99:99 demain');
  });

  it('QA D1144: the cancel prompt takes the keyboard, and gives it back to "Cancel the order"', fakeAsync(() => {
    create(['ROLE_MIDWIFE']);
    const cmp = fixture.componentInstance;
    spyOn(cmp, 'canCancelThisOrder').and.returnValue(true);
    document.body.appendChild(host());
    try {
      cmp.openOrder(order());
      fixture.detectChanges();
      host().querySelector<HTMLButtonElement>('[data-testid="us-cancel-order"]')!.click();
      fixture.detectChanges();
      tick();
      expect(document.activeElement?.id).toBe('us-cancel-reason');

      cmp.closeCancelPrompt();
      fixture.detectChanges();
      tick();
      expect(document.activeElement).toBe(host().querySelector('[data-testid="us-cancel-order"]'));

      // Once cancelled there is no "Cancel" to return to: the dialog's Close takes the keyboard.
      service.cancelOrder.and.returnValue(of(order({ status: 'CANCELLED' })));
      cmp.openCancelPrompt();
      fixture.detectChanges();
      tick();
      cmp.cancelReason = 'Doublon';
      cmp.submitCancel();
      fixture.detectChanges();
      tick();
      expect(document.activeElement).toBe(host().querySelector('[data-testid="us-order-close"]'));
    } finally {
      host().remove();
    }
  }));

  it('QA D1155: Escape in the cancel prompt closes only the prompt, and asks before dropping a typed reason', fakeAsync(() => {
    create(['ROLE_MIDWIFE']);
    const cmp = fixture.componentInstance;
    spyOn(cmp, 'canCancelThisOrder').and.returnValue(true);
    document.body.appendChild(host());
    const escape = (target: Element) => {
      target.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      fixture.detectChanges();
      tick();
    };
    const reason = () => host().querySelector<HTMLTextAreaElement>('#us-cancel-reason');
    try {
      cmp.openOrder(order());
      fixture.detectChanges();
      host().querySelector<HTMLButtonElement>('[data-testid="us-cancel-order"]')!.click();
      fixture.detectChanges();
      tick();
      expect(document.activeElement).toBe(reason());

      reason()!.value = 'Doublon';
      reason()!.dispatchEvent(new Event('input'));
      escape(reason()!);
      // The view dialog is still open, the text is still there, and the prompt asks.
      expect(cmp.viewedOrder()).not.toBeNull();
      expect(reason()!.value).toBe('Doublon');
      expect(host().querySelector('[data-testid="inline-discard-ask"]')).not.toBeNull();
      expect(document.activeElement).toBe(host().querySelector('[data-testid="inline-keep"]'));

      // Escape on the question goes back to the text.
      escape(document.activeElement!);
      expect(host().querySelector('[data-testid="inline-discard-ask"]')).toBeNull();
      expect(document.activeElement).toBe(reason());

      // Discarding closes only the prompt; the keyboard goes back to "Cancel the order".
      escape(reason()!);
      host().querySelector<HTMLButtonElement>('[data-testid="inline-discard"]')!.click();
      fixture.detectChanges();
      tick();
      expect(cmp.showCancelPrompt()).toBeFalse();
      expect(cmp.viewedOrder()).not.toBeNull();
      expect(document.activeElement).toBe(host().querySelector('[data-testid="us-cancel-order"]'));

      // An empty prompt closes on Escape at once, still leaving the dialog open.
      host().querySelector<HTMLButtonElement>('[data-testid="us-cancel-order"]')!.click();
      fixture.detectChanges();
      tick();
      escape(reason()!);
      expect(cmp.showCancelPrompt()).toBeFalse();
      expect(cmp.viewedOrder()).not.toBeNull();
      expect(document.activeElement).toBe(host().querySelector('[data-testid="us-cancel-order"]'));
    } finally {
      host().remove();
    }
  }));

  it('QA D1150: the finding is never preselected and a report with no finding is refused, field by field', () => {
    create(['ROLE_MIDWIFE']);
    const cmp = fixture.componentInstance;
    cmp.openReport(order());
    fixture.detectChanges();
    expect(cmp.reportForm.findingCategory).toBe('');
    const save = () => {
      const buttons = Array.from(
        host().querySelectorAll<HTMLButtonElement>('.modal-actions .btn-primary'),
      );
      buttons[buttons.length - 1].click();
      fixture.detectChanges();
    };
    // QA D1525: an empty report is refused first, as on the server.
    save();
    expect(service.submitReport).not.toHaveBeenCalled();
    expect(host().querySelector('#rep-summary')?.getAttribute('aria-invalid')).toBe('true');

    // A finding category alone is not a report: nothing was measured or written.
    cmp.reportForm.findingCategory = 'NORMAL';
    save();
    expect(service.submitReport).not.toHaveBeenCalled();
    expect(host().querySelector('#rep-summary')?.getAttribute('aria-invalid')).toBe('true');

    // A finding without a category: the category is named, never assumed.
    cmp.reportForm.findingCategory = '';
    cmp.reportForm.fetalHeartRate = 142;
    save();
    expect(service.submitReport).not.toHaveBeenCalled();
    expect(host().querySelector('#rep-category')?.getAttribute('aria-invalid')).toBe('true');
    expect(host().querySelector('#rep-summary')?.getAttribute('aria-invalid')).toBeNull();

    service.submitReport.and.returnValue(of({}) as never);
    cmp.reportForm.findingCategory = 'NORMAL';
    save();
    expect(service.submitReport).toHaveBeenCalledWith(
      'us-1',
      jasmine.objectContaining({ findingCategory: 'NORMAL', fetalHeartRate: 142 }),
    );
  });

  // QA D1182 (round 22): editing a blank stored report re-sent the server's
  // defaults (cardiac activity yes, one fetus) and saved a blank "Normal".
  // QA D1525 review: the server reads a legacy row's possible defaults as
  // unknown (null) and keeps a typed FALSE; the form loads exactly that, so a
  // default is never re-sent and a typed "absent" is never erased.
  it('QA D1182/D1525: editing a blank legacy report is refused, its unknowns stay unknown and a typed FALSE stays', () => {
    create(['ROLE_MIDWIFE']);
    const cmp = fixture.componentInstance;
    const stored = {
      id: 'rep-1',
      ultrasoundOrderId: 'us-1',
      scanDate: '2026-11-01',
      fetalMovementObserved: false,
      observationsStated: false,
    };
    cmp.openReport({ ...order(), report: stored } as never);
    fixture.detectChanges();
    expect(cmp.reportForm.findingCategory).toBe('');
    expect(cmp.reportForm.fetalCardiacActivity).toBeNull();
    expect(cmp.reportForm.fetalMovementObserved).withContext('typed, kept').toBeFalse();
    expect(cmp.reportForm.fetalToneNormal).toBeNull();
    expect(cmp.reportForm.anomaliesDetected).toBeNull();
    expect(cmp.reportForm.numberOfFetuses).toBeUndefined();
    cmp.reportForm.fetalMovementObserved = null;
    const save = () => {
      const buttons = Array.from(
        host().querySelectorAll<HTMLButtonElement>('.modal-actions .btn-primary'),
      );
      buttons[buttons.length - 1].click();
      fixture.detectChanges();
    };
    save();
    expect(service.submitReport).not.toHaveBeenCalled();
    expect(host().querySelector('#rep-summary')?.getAttribute('aria-invalid')).toBe('true');

    service.submitReport.and.returnValue(of({}) as never);
    cmp.reportForm.findingsSummary = 'Grossesse évolutive, activité cardiaque visible';
    // The legacy NORMAL read as unknown: the clinician chooses the category.
    cmp.reportForm.findingCategory = 'NORMAL';
    save();
    const sent = service.submitReport.calls.mostRecent().args[1] as unknown as Record<
      string,
      unknown
    >;
    expect(sent['findingsSummary']).toContain('activité cardiaque');
    expect(sent['fetalCardiacActivity']).toBeNull();
    expect(sent['fetalMovementObserved']).toBeNull();
    expect(sent['fetalToneNormal']).toBeNull();
    expect(sent['anomaliesDetected']).toBeNull();
    expect(sent['numberOfFetuses']).toBeUndefined();
    expect('observationsStated' in sent)
      .withContext('no client flag: any save states the report on the server')
      .toBeFalse();
  });

  it('QA D1525: a stated observation is shown, and "not assessed" is sent as null', () => {
    create(['ROLE_MIDWIFE']);
    const cmp = fixture.componentInstance;
    cmp.openReport({
      ...order(),
      report: {
        id: 'rep-1',
        scanDate: '2026-11-01',
        findingCategory: 'NORMAL',
        findingsSummary: 'Grossesse évolutive',
        fetalCardiacActivity: true,
        fetalMovementObserved: true,
        numberOfFetuses: 1,
        observationsStated: true,
      },
    } as never);
    fixture.detectChanges();
    expect(cmp.reportForm.fetalCardiacActivity).toBeTrue();
    expect(cmp.reportForm.fetalToneNormal).toBeNull();
    expect(cmp.reportForm.numberOfFetuses).toBe(1);
    service.submitReport.and.returnValue(of({}) as never);
    cmp.reportForm.fetalMovementObserved = null;
    cmp.submitReport();
    const sent = service.submitReport.calls.mostRecent().args[1];
    expect(sent.fetalCardiacActivity).toBeTrue();
    expect(sent.fetalMovementObserved).toBeNull();
    expect(sent.fetalToneNormal).toBeNull();
    expect('observationsStated' in sent)
      .withContext('a stated report needs no flag')
      .toBeFalse();
  });

  describe('QA D1525: a finding is charted only when the clinician states it', () => {
    const save = () => {
      const buttons = Array.from(
        host().querySelectorAll<HTMLButtonElement>('.modal-actions .btn-primary'),
      );
      buttons[buttons.length - 1].click();
      fixture.detectChanges();
    };

    it('preselects no category and leaves every observation not assessed', () => {
      create(['ROLE_MIDWIFE']);
      const form = fixture.componentInstance.emptyReportForm();
      expect(form.findingCategory).toBe('');
      expect(form.fetalCardiacActivity).toBeNull();
      expect(form.fetalMovementObserved).toBeNull();
      expect(form.fetalToneNormal).toBeNull();
      expect(form.anomaliesDetected).toBeNull();
    });

    it('offers no template button: a template stated findings, or overwrote the scan date', () => {
      create(['ROLE_MIDWIFE']);
      fixture.componentInstance.openReport(order());
      fixture.detectChanges();
      expect(host().querySelector('.template-buttons')).toBeNull();
    });

    it('refuses a report whose every observation is not assessed, before asking for the category', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      cmp.openReport(order());
      fixture.detectChanges();
      save();
      expect(service.submitReport).not.toHaveBeenCalled();
      expect(host().querySelector('#rep-summary')?.getAttribute('aria-invalid')).toBe('true');
      expect(host().querySelector('#rep-category')?.getAttribute('aria-invalid')).toBeNull();
    });

    it('saves "cardiac activity: absent" with URGENT and nothing else', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      service.submitReport.and.returnValue(of({ id: 'r-1' } as UltrasoundReportResponse));
      cmp.openReport(order());
      fixture.detectChanges();
      cmp.reportForm.fetalCardiacActivity = false;
      cmp.reportForm.findingCategory = 'URGENT';
      save();
      const sent = service.submitReport.calls.mostRecent().args[1];
      expect(sent.fetalCardiacActivity).toBeFalse();
      expect(sent.fetalMovementObserved).toBeNull();
      expect(sent.findingCategory).toBe('URGENT');
      expect('observationsStated' in sent)
        .withContext('a new report needs no flag')
        .toBeFalse();
    });

    it('refuses NORMAL with absent cardiac activity, abnormal tone or anomalies, on the category', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      cmp.openReport(order());
      fixture.detectChanges();
      for (const contradiction of [
        { fetalCardiacActivity: false },
        { fetalToneNormal: false },
        { anomaliesDetected: true, anomalyDescription: 'Hygroma' },
      ]) {
        cmp.reportForm = {
          ...cmp.emptyReportForm(),
          findingCategory: 'NORMAL',
          ...contradiction,
        };
        fixture.detectChanges();
        save();
        expect(service.submitReport)
          .withContext(JSON.stringify(contradiction))
          .not.toHaveBeenCalled();
        expect(host().querySelector('#rep-category')?.getAttribute('aria-invalid'))
          .withContext(JSON.stringify(contradiction))
          .toBe('true');
      }
    });

    it('renders the observations and the anomalies answer as tri-state selects', () => {
      create(['ROLE_MIDWIFE']);
      fixture.componentInstance.openReport(order());
      fixture.detectChanges();
      for (const id of [
        'fetalCardiacActivity',
        'fetalMovementObserved',
        'fetalToneNormal',
        'nasalBonePresent',
        'anomalies',
      ]) {
        const select = host().querySelector<HTMLSelectElement>(`#rep-${id}`);
        expect(select).withContext(id).not.toBeNull();
        expect(select!.options.length).withContext(id).toBe(3);
      }
    });

    it('shows every observation in the report view, "not assessed" and legacy included', () => {
      const viewed = (report: Partial<UltrasoundReportResponse>): string[] => {
        create(['ROLE_DOCTOR']);
        fixture.componentInstance.openOrder(
          order({
            status: 'IN_PROGRESS',
            report: { id: 'r-1', ...report } as UltrasoundReportResponse,
          }),
        );
        fixture.detectChanges();
        return texts('[data-testid="ultrasound-observations"] li');
      };
      const stated = viewed({
        observationsStated: true,
        fetalCardiacActivity: false,
        fetalToneNormal: true,
      });
      expect(stated.length).toBe(6);
      expect(stated[0]).toContain('ULTRASOUND.FLAG_CARDIAC_ABSENT');
      expect(stated[1]).toContain('ULTRASOUND.FLAG_MOVEMENT_NOT_ASSESSED');
      expect(stated[2]).toContain('ULTRASOUND.FLAG_TONE_NORMAL');
      expect(stated[3]).toContain('ULTRASOUND.NASAL_BONE_NOT_ASSESSED');
      expect(stated[4]).toContain('ULTRASOUND.ANOMALIES_NOT_ASSESSED');
      expect(stated[5]).toContain('ULTRASOUND.FETUSES_NOT_COUNTED');
    });

    it('reads a stated report with every observation and the fetus count null as not assessed', () => {
      create(['ROLE_DOCTOR']);
      fixture.componentInstance.openOrder(
        order({
          status: 'IN_PROGRESS',
          report: {
            id: 'r-1',
            observationsStated: true,
            fetalCardiacActivity: null,
            fetalMovementObserved: null,
            fetalToneNormal: null,
            numberOfFetuses: undefined,
          } as UltrasoundReportResponse,
        }),
      );
      fixture.detectChanges();
      const items = texts('[data-testid="ultrasound-observations"] li');
      expect(items).toEqual([
        jasmine.stringContaining('ULTRASOUND.FLAG_CARDIAC_NOT_ASSESSED'),
        jasmine.stringContaining('ULTRASOUND.FLAG_MOVEMENT_NOT_ASSESSED'),
        jasmine.stringContaining('ULTRASOUND.FLAG_TONE_NOT_ASSESSED'),
        jasmine.stringContaining('ULTRASOUND.NASAL_BONE_NOT_ASSESSED'),
        jasmine.stringContaining('ULTRASOUND.ANOMALIES_NOT_ASSESSED'),
        jasmine.stringContaining('ULTRASOUND.FETUSES_NOT_COUNTED'),
      ]);
      for (const item of items) {
        expect(item).not.toContain('ABSENT');
        expect(item).not.toContain('ABNORMAL');
      }
    });

    it('reads a legacy report’s unknowns as "no answer (legacy)" and keeps its typed answers', () => {
      create(['ROLE_DOCTOR']);
      fixture.componentInstance.openOrder(
        order({
          status: 'IN_PROGRESS',
          report: {
            id: 'r-1',
            fetalToneNormal: false,
            anomaliesDetected: true,
            numberOfFetuses: 2,
            observationsStated: false,
          } as UltrasoundReportResponse,
        }),
      );
      fixture.detectChanges();
      const items = texts('[data-testid="ultrasound-observations"] li');
      expect(items).toEqual([
        jasmine.stringContaining('ULTRASOUND.FLAG_NOT_STATED_LEGACY'),
        jasmine.stringContaining('ULTRASOUND.FLAG_NOT_STATED_LEGACY'),
        jasmine.stringContaining('ULTRASOUND.FLAG_TONE_ABNORMAL'),
        jasmine.stringContaining('ULTRASOUND.FLAG_NOT_STATED_LEGACY'),
        jasmine.stringContaining('ULTRASOUND.ANOMALIES_YES'),
        jasmine.stringContaining('2'),
      ]);
    });

    it('refuses a negative or implausible fetus count on the field, and takes 0 as no fetus seen', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      service.submitReport.and.returnValue(of({ id: 'r-1' } as UltrasoundReportResponse));
      cmp.openReport(order());
      fixture.detectChanges();
      for (const bad of [-1, 9, 1.5]) {
        cmp.reportForm = {
          ...cmp.emptyReportForm(),
          findingCategory: 'URGENT',
          numberOfFetuses: bad,
        };
        fixture.detectChanges();
        save();
        expect(service.submitReport).withContext(String(bad)).not.toHaveBeenCalled();
        expect(host().querySelector('#rep-fetuses')?.getAttribute('aria-invalid'))
          .withContext(String(bad))
          .toBe('true');
      }
      cmp.reportForm = { ...cmp.emptyReportForm(), findingCategory: 'URGENT', numberOfFetuses: 0 };
      fixture.detectChanges();
      save();
      expect(service.submitReport.calls.mostRecent().args[1].numberOfFetuses).toBe(0);
    });

    it('counts a stated answer as a finding, true or false, and nothing when every answer is unstated', () => {
      expect(
        hasUltrasoundFinding({
          fetalCardiacActivity: null,
          fetalMovementObserved: null,
          fetalToneNormal: null,
          anomaliesDetected: null,
          findingCategory: 'NORMAL',
          findingsSummary: '  ',
        }),
      ).toBeFalse();
      expect(hasUltrasoundFinding({ fetalCardiacActivity: false })).toBeTrue();
      expect(hasUltrasoundFinding({ fetalToneNormal: true })).toBeTrue();
      expect(hasUltrasoundFinding({ anomaliesDetected: false })).toBeTrue();
      expect(hasUltrasoundFinding({ numberOfFetuses: 1 })).toBeTrue();
      expect(hasUltrasoundFinding({ numberOfFetuses: 0 }))
        .withContext('no fetus seen')
        .toBeTrue();
      expect(hasUltrasoundFinding({ fetalHeartRate: 150 })).toBeTrue();
      expect(hasUltrasoundFinding({ findingsSummary: 'Grossesse évolutive' })).toBeTrue();
    });

    it('reads a reviewed legacy report’s old defaults as "no answer", and its typed values as recorded', () => {
      create(['ROLE_DOCTOR']);
      fixture.componentInstance.openOrder(
        order({
          status: 'COMPLETED',
          report: {
            id: 'r-1',
            reportReviewedByProvider: true,
            observationsStated: false,
            fetalCardiacActivity: true,
            fetalMovementObserved: false,
            fetalToneNormal: true,
            nasalBonePresent: true,
            anomaliesDetected: false,
            numberOfFetuses: 1,
          } as UltrasoundReportResponse,
        }),
      );
      fixture.detectChanges();
      expect(texts('[data-testid="ultrasound-observations"] li')).toEqual([
        jasmine.stringContaining('ULTRASOUND.FLAG_NOT_STATED_LEGACY'),
        jasmine.stringContaining('ULTRASOUND.FLAG_MOVEMENT_ABSENT'),
        jasmine.stringContaining('ULTRASOUND.FLAG_NOT_STATED_LEGACY'),
        jasmine.stringContaining('ULTRASOUND.NASAL_BONE_PRESENT'),
        jasmine.stringContaining('ULTRASOUND.FLAG_NOT_STATED_LEGACY'),
        jasmine.stringContaining('ULTRASOUND.FLAG_NOT_STATED_LEGACY'),
      ]);
    });

    it('accepts a legacy fetus count out of range sent back unchanged, and refuses changing it out of range', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      service.submitReport.and.returnValue(of({ id: 'r-1' } as UltrasoundReportResponse));
      cmp.openReport(
        order({
          report: {
            id: 'r-1',
            scanDate: '2026-01-10',
            findingCategory: 'MONITORING_REQUIRED',
            numberOfFetuses: 9,
            observationsStated: false,
          } as UltrasoundReportResponse,
        }),
      );
      fixture.detectChanges();
      cmp.reportForm.findingsSummary = 'Résumé corrigé';
      save();
      expect(service.submitReport).toHaveBeenCalled();
      service.submitReport.calls.reset();
      // The save closed the modal: open the same legacy report again.
      cmp.openReport(
        order({
          report: {
            id: 'r-1',
            scanDate: '2026-01-10',
            findingCategory: 'MONITORING_REQUIRED',
            numberOfFetuses: 9,
            observationsStated: false,
          } as UltrasoundReportResponse,
        }),
      );
      fixture.detectChanges();
      cmp.reportForm.numberOfFetuses = 10;
      save();
      expect(service.submitReport).not.toHaveBeenCalled();
      expect(host().querySelector('#rep-fetuses')?.getAttribute('aria-invalid')).toBe('true');
    });

    it('loads a legacy report’s old defaults as not assessed, and keeps its typed values', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      cmp.openReport(
        order({
          report: {
            id: 'r-1',
            scanDate: '2026-01-10',
            findingCategory: 'MONITORING_REQUIRED',
            observationsStated: false,
            fetalCardiacActivity: true,
            fetalMovementObserved: false,
            fetalToneNormal: true,
            anomaliesDetected: false,
            numberOfFetuses: 1,
            nasalBonePresent: true,
          } as UltrasoundReportResponse,
        }),
      );
      expect(cmp.reportForm.fetalCardiacActivity).withContext('old default').toBeNull();
      expect(cmp.reportForm.fetalToneNormal).withContext('old default').toBeNull();
      expect(cmp.reportForm.anomaliesDetected).withContext('old default').toBeNull();
      expect(cmp.reportForm.numberOfFetuses).withContext('old default').toBeUndefined();
      expect(cmp.reportForm.fetalMovementObserved).withContext('typed').toBeFalse();
      expect(cmp.reportForm.nasalBonePresent).withContext('never defaulted').toBeTrue();
    });

    it('lets a typo fix save an old contradictory legacy report, and judges a changed category', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      service.submitReport.and.returnValue(of({ id: 'r-1' } as UltrasoundReportResponse));
      const legacy = {
        id: 'r-1',
        scanDate: '2026-01-10',
        findingCategory: 'NORMAL',
        observationsStated: false,
        fetalCardiacActivity: false,
        anomalyDescription: 'Kyste',
        findingsSummary: 'Ancien compte rendu',
      } as UltrasoundReportResponse;
      cmp.openReport(order({ report: legacy }));
      fixture.detectChanges();
      cmp.reportForm.findingsSummary = 'Ancien compte rendu (typo corrigé)';
      save();
      expect(service.submitReport).toHaveBeenCalled();

      service.submitReport.calls.reset();
      cmp.openReport(order({ report: legacy }));
      fixture.detectChanges();
      cmp.reportForm.findingCategory = 'VARIANT';
      save();
      expect(service.submitReport).not.toHaveBeenCalled();
      expect(host().querySelector('#rep-category')?.getAttribute('aria-invalid')).toBe('true');
    });

    it('refuses to review or notify a report that records no finding', () => {
      service.reviewReport = jasmine.createSpy('reviewReport');
      service.notifyPatient = jasmine.createSpy('notifyPatient');
      create(['ROLE_DOCTOR']);
      const cmp = fixture.componentInstance;
      const emptied = {
        id: 'r-1',
        findingCategory: 'NORMAL',
        observationsStated: false,
      } as UltrasoundReportResponse;
      cmp.reviewReport(emptied);
      cmp.notifyPatient(emptied);
      expect(service.reviewReport).not.toHaveBeenCalled();
      expect(service.notifyPatient).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledTimes(2);
    });

    it('refuses to review or notify a legacy report whose only observations are old defaults', () => {
      service.reviewReport = jasmine.createSpy('reviewReport');
      service.notifyPatient = jasmine.createSpy('notifyPatient');
      create(['ROLE_DOCTOR']);
      const cmp = fixture.componentInstance;
      const defaultsOnly = {
        id: 'r-1',
        findingCategory: 'NORMAL',
        observationsStated: false,
        fetalCardiacActivity: true,
        fetalMovementObserved: true,
        fetalToneNormal: true,
        anomaliesDetected: false,
        numberOfFetuses: 1,
      } as UltrasoundReportResponse;
      cmp.reviewReport(defaultsOnly);
      cmp.notifyPatient(defaultsOnly);
      expect(service.reviewReport).not.toHaveBeenCalled();
      expect(service.notifyPatient).not.toHaveBeenCalled();
      expect(storedReportRecordsAFinding({ ...defaultsOnly, observationsStated: true })).toBeTrue();
      expect(storedReportRecordsAFinding({ ...defaultsOnly, fetalMovementObserved: false }))
        .withContext('a typed legacy value counts')
        .toBeTrue();
    });

    it('notifies a signed legacy report holding only old defaults, but not an unreviewed one', () => {
      service.notifyPatient = jasmine.createSpy('notifyPatient').and.returnValue(of({ id: 'r-1' }));
      create(['ROLE_DOCTOR']);
      const cmp = fixture.componentInstance;
      const legacy = {
        id: 'r-1',
        findingCategory: 'NORMAL',
        observationsStated: false,
        fetalCardiacActivity: true,
        anomaliesDetected: false,
        numberOfFetuses: 1,
      } as UltrasoundReportResponse;
      cmp.notifyPatient({ ...legacy, reportReviewedByProvider: true });
      expect(service.notifyPatient).toHaveBeenCalledTimes(1);
      cmp.notifyPatient({ ...legacy, reportReviewedByProvider: false });
      expect(service.notifyPatient).toHaveBeenCalledTimes(1);
    });

    it('does not count free-text anatomy findings as a sign of a fetus', () => {
      expect(
        noFetusContradictsObservation({
          numberOfFetuses: 0,
          anatomyFindings: 'Sac gestationnel 25 mm, pas d’embryon visible',
        }),
      ).toBeFalse();
    });

    it('never reads a response without observationsStated as legacy', () => {
      create(['ROLE_DOCTOR']);
      fixture.componentInstance.openOrder(
        order({
          status: 'IN_PROGRESS',
          report: {
            id: 'r-1',
            fetalCardiacActivity: true,
            numberOfFetuses: 1,
          } as UltrasoundReportResponse,
        }),
      );
      fixture.detectChanges();
      const items = texts('[data-testid="ultrasound-observations"] li');
      expect(items[0]).toContain('ULTRASOUND.FLAG_CARDIAC_PRESENT');
      expect(items[5]).toContain('1');
      expect(items.join(' ')).not.toContain('ULTRASOUND.FLAG_NOT_STATED_LEGACY');
    });

    it('shows the labelled anatomy findings in the report view', () => {
      create(['ROLE_DOCTOR']);
      fixture.componentInstance.openOrder(
        order({
          status: 'IN_PROGRESS',
          report: {
            id: 'r-1',
            observationsStated: true,
            anatomyFindings: 'Quatre cavités',
          } as UltrasoundReportResponse,
        }),
      );
      fixture.detectChanges();
      const anatomy = host().querySelector('[data-testid="ultrasound-anatomy"]')?.textContent ?? '';
      expect(anatomy).toContain('ULTRASOUND.ANATOMY_FINDINGS');
      expect(anatomy).toContain('Quatre cavités');
    });

    it('shows the anatomy findings on the form, so a refusal they cause is visible', () => {
      create(['ROLE_MIDWIFE']);
      fixture.componentInstance.openReport(order());
      fixture.detectChanges();
      expect(host().querySelector('#rep-anatomy')).not.toBeNull();
    });

    it('refuses no fetus seen with any sign of a fetus on the fetus count, but not with NORMAL', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      cmp.openReport(order());
      fixture.detectChanges();
      for (const present of [
        { fetalCardiacActivity: true },
        { fetalMovementObserved: true },
        { fetalHeartRate: 140 },
        { biparietalDiameterMm: 48 },
        { headCircumferenceMm: 170 },
        { abdominalCircumferenceMm: 150 },
        { femurLengthMm: 32 },
        { crownRumpLengthMm: 55 },
        { estimatedFetalWeightGrams: 320 },
        { nuchalTranslucencyMm: 2.1 },
        { nasalBonePresent: false },
        { fetalToneNormal: true },
        { anomaliesDetected: true },
      ]) {
        cmp.reportForm = {
          ...cmp.emptyReportForm(),
          findingCategory: 'URGENT',
          numberOfFetuses: 0,
          ...present,
        };
        fixture.detectChanges();
        save();
        expect(service.submitReport).withContext(JSON.stringify(present)).not.toHaveBeenCalled();
        expect(host().querySelector('#rep-fetuses')?.getAttribute('aria-invalid'))
          .withContext(JSON.stringify(present))
          .toBe('true');
      }
      // A very early sac with no fetal pole can be normal: 0 with NORMAL is not refused.
      service.submitReport.and.returnValue(of({ id: 'r-1' } as UltrasoundReportResponse));
      cmp.reportForm = { ...cmp.emptyReportForm(), findingCategory: 'NORMAL', numberOfFetuses: 0 };
      fixture.detectChanges();
      save();
      expect(service.submitReport).toHaveBeenCalled();
      expect(
        noFetusContradictsObservation({ numberOfFetuses: 0, fetalCardiacActivity: false }),
      ).toBeFalse();
    });

    /**
     * QA D1525 review: the server's createOrUpdateReport_runsTheContradictionsInThePortalsOrder
     * runs these two inputs and refuses on the same fields with the same messages.
     */
    it('refuses the same input on the same field as the server, in the same order', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      const translate = TestBed.inject(TranslateService);
      spyOn(translate, 'instant').and.callFake(((key: string) => key) as never);
      cmp.openReport(order());
      fixture.detectChanges();
      cmp.reportForm = {
        ...cmp.emptyReportForm(),
        numberOfFetuses: 0,
        fetalHeartRate: 140,
        anomaliesDetected: true,
        findingCategory: 'NORMAL',
      };
      fixture.detectChanges();
      save();
      expect(host().querySelector('#rep-category')?.getAttribute('aria-invalid')).toBe('true');
      expect(host().querySelector('#rep-fetuses')?.getAttribute('aria-invalid')).toBeNull();
      expect(host().textContent).toContain('ULTRASOUND.NORMAL_CONTRADICTS_OBSERVATION');
      cmp.reportForm = {
        ...cmp.emptyReportForm(),
        numberOfFetuses: 0,
        fetalHeartRate: 140,
        findingCategory: 'URGENT',
      };
      fixture.detectChanges();
      save();
      expect(host().querySelector('#rep-fetuses')?.getAttribute('aria-invalid')).toBe('true');
      expect(host().querySelector('#rep-category')?.getAttribute('aria-invalid')).toBeNull();
      expect(host().textContent).toContain('ULTRASOUND.NO_FETUS_CONTRADICTS_OBSERVATION');
      expect(service.submitReport).not.toHaveBeenCalled();
    });

    it('refuses "no anomaly" with a written description on the description, server message', () => {
      create(['ROLE_MIDWIFE']);
      const cmp = fixture.componentInstance;
      cmp.openReport(order());
      fixture.detectChanges();
      cmp.reportForm = {
        ...cmp.emptyReportForm(),
        anomaliesDetected: false,
        anomalyDescription: 'Hygroma',
        findingCategory: 'URGENT',
      };
      // OnPush: the plain form object changed outside a template event.
      fixture.componentRef.injector.get(ChangeDetectorRef).markForCheck();
      fixture.detectChanges();
      expect(host().querySelector('#rep-anomaly'))
        .withContext('the description stays visible while it has text')
        .not.toBeNull();
      save();
      expect(service.submitReport).not.toHaveBeenCalled();
      expect(host().querySelector('#rep-anomaly')?.getAttribute('aria-invalid')).toBe('true');
      expect(
        anomalyDescriptionContradictsAnswer({ anomaliesDetected: true, anomalyDescription: 'x' }),
      ).toBeFalse();
      expect(
        anomalyDescriptionContradictsAnswer({ anomaliesDetected: false, anomalyDescription: ' ' }),
      ).toBeFalse();
      expect(
        anomalyDescriptionContradictsAnswer({
          anomaliesDetected: null,
          anomalyDescription: 'Kyste',
        }),
      )
        .withContext('a description with anomalies not assessed')
        .toBeTrue();
    });

    it('shows the red anomalies badge and the labelled description on the report card', () => {
      create(['ROLE_DOCTOR']);
      fixture.componentInstance.openOrder(
        order({
          status: 'IN_PROGRESS',
          report: {
            id: 'r-1',
            observationsStated: true,
            anomaliesDetected: true,
            anomalyDescription: 'Hygroma kystique',
          } as UltrasoundReportResponse,
        }),
      );
      fixture.detectChanges();
      expect(host().querySelector('.view-section .risk-badge.risk-high')).not.toBeNull();
      expect(texts('.view-section p').join(' ')).toContain('ULTRASOUND.ANOMALY_DESCRIPTION');
      expect(texts('[data-testid="ultrasound-observations"] li')[4]).toContain(
        'ULTRASOUND.ANOMALIES_YES',
      );
    });

    it('NORMAL contradicts only a stated absent heart, abnormal tone, anomaly or no fetus', () => {
      expect(normalContradictsObservation({ findingCategory: 'NORMAL', numberOfFetuses: 0 }))
        .withContext('a very early sac with no fetal pole can be normal')
        .toBeFalse();
      expect(
        normalContradictsObservation({ findingCategory: 'VARIANT', fetalCardiacActivity: false }),
      )
        .withContext('VARIANT also claims no significant finding')
        .toBeTrue();
      expect(
        normalContradictsObservation({ findingCategory: 'VARIANT', anomaliesDetected: true }),
      ).toBeTrue();
      expect(
        normalContradictsObservation({
          findingCategory: 'MONITORING_REQUIRED',
          fetalCardiacActivity: false,
        }),
      ).toBeFalse();
      expect(normalContradictsObservation({ findingCategory: 'NORMAL', nasalBonePresent: false }))
        .withContext('an isolated absent nasal bone is not a hard contradiction')
        .toBeFalse();
      expect(
        normalContradictsObservation({ findingCategory: 'NORMAL', fetalMovementObserved: false }),
      )
        .withContext('absent movement can be normal on a single scan')
        .toBeFalse();
      expect(
        normalContradictsObservation({ findingCategory: 'NORMAL', fetalCardiacActivity: false }),
      ).toBeTrue();
      expect(
        normalContradictsObservation({ findingCategory: 'URGENT', fetalCardiacActivity: false }),
      ).toBeFalse();
      expect(
        normalContradictsObservation({
          findingCategory: 'NORMAL',
          fetalCardiacActivity: null,
          fetalToneNormal: true,
        }),
      ).toBeFalse();
    });
  });

  it('lists the hospital’s orders with a translated scan type and status', () => {
    create(['ROLE_MIDWIFE']);
    expect(service.ordersByHospital).toHaveBeenCalledWith('h-1');
    const cells = texts('tbody td');
    expect(cells[0]).toBe('Awa Traoré');
    expect(cells[1]).toBe('Échographie morphologique');
    expect(texts('tbody .status-badge')).toEqual(['Prescrite']);
  });

  it('counts each hospital worklist independently, retaining unknown failures and zero', () => {
    service.highRiskOrders.and.returnValue(throwError(() => new Error('unavailable')));
    service.followUpRequired.and.returnValue(
      of([{ id: 'report-1' }, { id: 'report-2' }] as UltrasoundReportResponse[]),
    );
    create(['ROLE_SUPER_ADMIN']);
    expect(texts('.worklist-count')).toEqual(['1', '0', '—', '2', '0']);
    expect(service.followUpRequired).toHaveBeenCalledWith('h-1');
    fixture.componentInstance.orderSearch.set('no matching name');
    fixture.detectChanges();
    expect(texts('.worklist-count')).toEqual(['1', '0', '—', '2', '0']);
    service.ordersByHospital.calls.reset();
    fixture.componentInstance.setWorklist('pending');
    expect(service.ordersByHospital).not.toHaveBeenCalled();
  });

  it('renders the worklist tabs translated', () => {
    create(['ROLE_MIDWIFE']);
    const tabs = texts('.tab-btn');
    expect(tabs[0]).toBe('Toutes');
    expect(tabs[1]).toBe('En attente');
    expect(tabs[4]).toBe('Anomalies');
  });

  it('gives the ordering roles edit and report, and nobody writes a cancelled order', () => {
    create(['ROLE_MIDWIFE'], [order(), order({ id: 'us-2', status: 'CANCELLED' })]);
    expect(host().querySelector('.filter-bar .btn-primary')).not.toBeNull();
    expect(actionTitles()).toEqual([
      'COMMON.VIEW',
      'COMMON.EDIT',
      'ULTRASOUND.RECORD_REPORT',
      'COMMON.VIEW',
    ]);
  });

  it('offers a nurse the list but no write control', () => {
    create(['ROLE_NURSE']);
    expect(host().querySelector('.filter-bar .btn-primary')).toBeNull();
    expect(actionTitles()).toEqual(['COMMON.VIEW']);
  });

  it('switches to a report worklist and shows its translated empty state', () => {
    create(['ROLE_DOCTOR']);
    const anomalies = Array.from(host().querySelectorAll('.tab-btn'))[4] as HTMLElement;
    anomalies.click();
    fixture.detectChanges();
    expect(service.anomalies).toHaveBeenCalledWith('h-1');
    expect(texts('.empty-state h3')).toEqual(['Aucun compte rendu']);
  });

  it('shows the translated empty state for an empty order list', () => {
    create(['ROLE_DOCTOR'], []);
    expect(texts('.empty-state h3')).toEqual(['Aucune demande']);
  });

  it('toasts the translated error when the list cannot load', () => {
    service.ordersByHospital.and.returnValue(throwError(() => new Error('500')));
    fixture = TestBed.createComponent(UltrasoundTabComponent);
    fixture.detectChanges();
    expect(toast.error).toHaveBeenCalledWith('Chargement impossible');
    expect(host().querySelector('.loading-state')).toBeNull();
  });

  describe('keyboard modals (QA D1004)', () => {
    afterEach(() => (fixture.nativeElement as HTMLElement).remove());

    it('"Nouvelle demande d’échographie": focus moves in, Escape closes, focus returns', () => {
      create(['ROLE_MIDWIFE']);
      document.body.appendChild(fixture.nativeElement);
      const opener = host().querySelector<HTMLElement>('.btn-primary')!;
      expectKeyboardModal(fixture, opener);
    });

    it('the view-échographie dialog: focus moves in, Escape closes, focus returns', () => {
      create(['ROLE_DOCTOR']);
      document.body.appendChild(fixture.nativeElement);
      const opener = host().querySelector<HTMLElement>('.actions-cell button')!;
      expectKeyboardModal(fixture, opener);
    });
  });
  it('distinguishes the maternity circuit from imaging without combining their counts', () => {
    create(['ROLE_MIDWIFE'], []);
    expect(host().querySelector('[data-testid="maternity-ultrasound-scope"]')).not.toBeNull();
    expect(host().querySelector('a[href="/imaging"]')).not.toBeNull();
    expect(fixture.componentInstance.orders().length).toBe(0);
  });
  describe('review of #1802: an answer that comes late touches nothing of what is on screen now', () => {
    for (const ending of ['answers', 'fails'] as const) {
      it(`the list of a worklist that ${ending} after another worklist was chosen does not replace the one chosen`, () => {
        const slow = new Subject<UltrasoundOrderResponse[]>();
        service.ordersByHospital.and.returnValue(slow);
        roleCtx.set({ roles: ['ROLE_DOCTOR'] });
        fixture = TestBed.createComponent(UltrasoundTabComponent);
        fixture.detectChanges();
        const cmp = fixture.componentInstance;
        service.pendingOrders.and.returnValue(of([order({ id: 'o-pending' })]));
        cmp.setWorklist('pending');
        expect(cmp.orders().map((o) => o.id)).toEqual(['o-pending']);

        if (ending === 'answers') slow.next([order({ id: 'o-all-1' }), order({ id: 'o-all-2' })]);
        else slow.error(new Error('500'));

        expect(cmp.orders().map((o) => o.id)).toEqual(['o-pending']);
        expect(cmp.loading()).toBeFalse();
        expect(toast.error).not.toHaveBeenCalled();
      });
    }

    function sendOrder(): Subject<UltrasoundOrderResponse> {
      const cmp = fixture.componentInstance;
      const pending = new Subject<UltrasoundOrderResponse>();
      service.createOrder.and.returnValue(pending);
      cmp.openCreateOrder();
      cmp.orderForm.patientId = 'p1';
      cmp.submitOrder();
      expect(service.createOrder).toHaveBeenCalledTimes(1);
      expect(cmp.orderSaving()).toBeTrue();
      return pending;
    }

    it('fifth review of #1809: a new order saved after its form was closed, opened again for the same patient and typed in, ends as it always did: the form is closed, and nothing is marked stale', () => {
      create(['ROLE_DOCTOR']);
      const cmp = fixture.componentInstance;
      const pending = sendOrder();

      cmp.closeOrderModal();
      cmp.openCreateOrder();
      cmp.orderForm.patientId = 'p1';
      cmp.orderForm.clinicalIndication = 'typed since';

      pending.next(order());

      expect(cmp.showOrderModal()).toBeFalse();
      expect(cmp.orderScope.stale()).toBeFalse();
      expect(toast.success).toHaveBeenCalledOnceWith('ULTRASOUND.ORDER_CREATED');
      expect(toast.info).not.toHaveBeenCalled();
      expect(toast.warning).not.toHaveBeenCalled();
      // Opened once more it is a blank order.
      cmp.openCreateOrder();
      expect(cmp.orderForm.clinicalIndication).toBeUndefined();
      expect(service.createOrder).toHaveBeenCalledTimes(1);
    });

    for (const ending of ['saved', 'failed'] as const) {
      it(`an order that ends (${ending}) after its form was closed and another opened leaves that one as it is`, () => {
        create(['ROLE_DOCTOR']);
        const cmp = fixture.componentInstance;
        const pending = sendOrder();

        cmp.closeOrderModal();
        cmp.openCreateOrder();
        cmp.orderForm.patientId = 'p2';
        expect(cmp.orderSaving()).toBeTrue(); // held until the answer of its request (review of #1809)
        const listReads = service.ordersByHospital.calls.count();

        if (ending === 'saved') pending.next(order());
        else
          pending.error(
            new HttpErrorResponse({ status: 400, error: { message: 'Refusé pour p1' } }),
          );

        expect(cmp.showOrderModal()).toBeTrue();
        expect(cmp.orderForm.patientId).toBe('p2');
        expect(toast.success).not.toHaveBeenCalled();
        if (ending === 'saved') {
          expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
          expect(toast.error).not.toHaveBeenCalled();
        } else {
          expect(toast.error).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FAILED');
        }
        // The list is read again: the order may be in it now.
        expect(service.ordersByHospital.calls.count()).toBeGreaterThan(listReads);
      });
    }

    it('an order that ends in place still closes its form and reads the list again', () => {
      create(['ROLE_DOCTOR']);
      const cmp = fixture.componentInstance;
      const pending = sendOrder();

      pending.next(order());

      expect(cmp.showOrderModal()).toBeFalse();
      expect(cmp.orderSaving()).toBeFalse();
      expect(toast.success).toHaveBeenCalledWith('ULTRASOUND.ORDER_CREATED');
      expect(toast.info).not.toHaveBeenCalled();
    });

    it('an order that ends after the tab was left reads nothing and is said in one sentence', () => {
      create(['ROLE_DOCTOR']);
      const pending = sendOrder();
      const listReads = service.ordersByHospital.calls.count();
      fixture.destroy();

      pending.next(order());

      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
      expect(service.ordersByHospital.calls.count()).toBe(listReads);
    });

    it('a cancellation that ends after another order was opened does not show the cancelled one in its place', () => {
      create(['ROLE_DOCTOR'], [order({ id: 'o-a' }), order({ id: 'o-b' })]);
      const cmp = fixture.componentInstance;
      const pending = new Subject<UltrasoundOrderResponse>();
      service.cancelOrder.and.returnValue(pending);
      cmp.openOrder(order({ id: 'o-a' }));
      cmp.openCancelPrompt();
      cmp.cancelReason = 'Doublon';
      cmp.submitCancel();
      expect(cmp.cancelBusy()).toBeTrue();

      cmp.closeOrder();
      cmp.openOrder(order({ id: 'o-b' }));
      expect(cmp.cancelBusy()).toBeTrue(); // held until the answer of its request (review of #1809)
      pending.next(order({ id: 'o-a', status: 'CANCELLED' }));

      // The detail of the other order is not replaced. The prompt the cancellation was sent from is
      // closed, so the save ends as it always did (fourth review of #1809).
      expect(cmp.viewedOrder()?.id).toBe('o-b');
      expect(toast.success).toHaveBeenCalledOnceWith('ULTRASOUND.ORDER_CANCELLED');
      expect(toast.info).not.toHaveBeenCalled();
    });

    it('fourth review of #1809: a cancellation that ends while the prompt is open on ANOTHER order leaves that prompt and its reason alone', () => {
      create(['ROLE_DOCTOR'], [order({ id: 'o-a' }), order({ id: 'o-b' })]);
      const cmp = fixture.componentInstance;
      const pending = new Subject<UltrasoundOrderResponse>();
      service.cancelOrder.and.returnValue(pending);
      cmp.openOrder(order({ id: 'o-a' }));
      cmp.openCancelPrompt();
      cmp.cancelReason = 'Doublon';
      cmp.submitCancel();

      cmp.closeOrder();
      cmp.openOrder(order({ id: 'o-b' }));
      cmp.openCancelPrompt();
      cmp.cancelReason = 'Motif pour une autre';
      pending.next(order({ id: 'o-a', status: 'CANCELLED' }));

      expect(cmp.viewedOrder()?.id).toBe('o-b');
      expect(cmp.showCancelPrompt()).toBeTrue();
      expect(cmp.cancelReason).toBe('Motif pour une autre');
      expect(cmp.cancelScope.stale()).toBeFalse();
      expect(cmp.orders().find((o) => o.id === 'o-a')?.status).toBe('CANCELLED');
      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
    });

    it('review of #1809: a cancellation that ends after its prompt was dismissed, opened again and typed in shows the order cancelled, keeps the reason typed since and refuses to send it', () => {
      create(['ROLE_DOCTOR'], [order({ id: 'o-a' }), order({ id: 'o-b' })]);
      const cmp = fixture.componentInstance;
      const pending = new Subject<UltrasoundOrderResponse>();
      service.cancelOrder.and.returnValue(pending);
      cmp.openOrder(order({ id: 'o-a' }));
      cmp.openCancelPrompt();
      cmp.cancelReason = 'Doublon';
      cmp.submitCancel();

      cmp.closeCancelPrompt();
      expect(cmp.cancelBusy()).toBeTrue(); // held until the answer of its request (review of #1809)
      cmp.openCancelPrompt();
      cmp.cancelReason = 'Autre motif en cours';
      pending.next(order({ id: 'o-a', status: 'CANCELLED' }));

      // The order is hers and still open: it says cancelled, in the detail and in its row.
      expect(cmp.viewedOrder()?.status).toBe('CANCELLED');
      expect(cmp.orders().find((o) => o.id === 'o-a')?.status).toBe('CANCELLED');
      // The prompt opened since is not closed, nor its reason emptied.
      expect(cmp.showCancelPrompt()).toBeTrue();
      expect(cmp.cancelReason).toBe('Autre motif en cours');
      expect(toast.success).not.toHaveBeenCalled();
      // Fourth review of #1809: opened on the order as it was before the save, it is not sent.
      expect(toast.warning).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FORM_STALE');
      expect(cmp.cancelScope.stale()).toBeTrue();
      cmp.submitCancel();
      expect(service.cancelOrder).toHaveBeenCalledTimes(1);
    });

    // Fourth review of #1809: Save, Escape while it is on its way, « Modifier » again on the same
    // row before the answer. The dialog kept the values from before the save with Save enabled: a
    // second Save wrote them back.
    describe('fourth review of #1809: an edit form opened again while its save is on its way', () => {
      const stored = () => order({ id: 'o-a', clinicalIndication: 'before' });
      const forms = {
        order: {
          send: (cmp: UltrasoundTabComponent) => {
            const pending = new Subject<UltrasoundOrderResponse>();
            service.updateOrder.and.returnValue(pending);
            cmp.openEditOrder(stored());
            cmp.orderForm.clinicalIndication = 'after';
            cmp.submitOrder();
            cmp.closeOrderModal();
            return pending as Subject<unknown>;
          },
          sent: () => service.updateOrder,
          reopen: (cmp: UltrasoundTabComponent, id = 'o-a') =>
            cmp.openEditOrder({ ...stored(), id }),
          type: (cmp: UltrasoundTabComponent) =>
            (cmp.orderForm.specialInstructions = 'typed since'),
          typed: (cmp: UltrasoundTabComponent) => cmp.orderForm.specialInstructions,
          isOpen: (cmp: UltrasoundTabComponent) => cmp.showOrderModal(),
          openOn: (cmp: UltrasoundTabComponent) => cmp.editingOrderId(),
          scope: (cmp: UltrasoundTabComponent) => cmp.orderScope,
          submit: (cmp: UltrasoundTabComponent) => cmp.submitOrder(),
          success: 'ULTRASOUND.ORDER_UPDATED',
        },
        report: {
          send: (cmp: UltrasoundTabComponent) => {
            const pending = new Subject<unknown>();
            service.submitReport.and.returnValue(pending as never);
            cmp.openReport(stored());
            cmp.reportForm.fetalHeartRate = 142;
            cmp.reportForm.findingCategory = 'NORMAL';
            cmp.submitReport();
            cmp.closeReportModal();
            return pending;
          },
          sent: () => service.submitReport,
          reopen: (cmp: UltrasoundTabComponent, id = 'o-a') => cmp.openReport({ ...stored(), id }),
          // A report that could be sent: only the stale refusal stops it.
          type: (cmp: UltrasoundTabComponent) => {
            cmp.reportForm.fetalHeartRate = 150;
            cmp.reportForm.findingCategory = 'NORMAL';
            cmp.reportForm.findingsSummary = 'typed since';
          },
          typed: (cmp: UltrasoundTabComponent) => cmp.reportForm.findingsSummary,
          isOpen: (cmp: UltrasoundTabComponent) => cmp.showReportModal(),
          openOn: (cmp: UltrasoundTabComponent) => cmp.reportTargetOrder()?.id,
          scope: (cmp: UltrasoundTabComponent) => cmp.reportScope,
          submit: (cmp: UltrasoundTabComponent) => cmp.submitReport(),
          success: 'ULTRASOUND.REPORT_SAVED',
        },
      } as const;

      for (const [name, form] of Object.entries(forms)) {
        it(`${name}: opened again on the same row and left as it was, it is closed by the answer: the values from before the save cannot be sent`, () => {
          create(['ROLE_DOCTOR'], [stored(), order({ id: 'o-b' })]);
          const cmp = fixture.componentInstance;
          const pending = form.send(cmp);
          expect(form.sent()).toHaveBeenCalledTimes(1);
          form.reopen(cmp);
          fixture.detectChanges();

          pending.next(order({ id: 'o-a', clinicalIndication: 'after' }));
          fixture.detectChanges();

          expect(form.isOpen(cmp)).toBeFalse();
          expect(toast.success).toHaveBeenCalledWith(form.success);
          expect(toast.info).not.toHaveBeenCalled();
          expect(form.sent()).toHaveBeenCalledTimes(1);
        });

        it(`${name}: opened again on the same row and typed in, it keeps what was typed and refuses to be sent until it is opened again`, () => {
          create(['ROLE_DOCTOR'], [stored(), order({ id: 'o-b' })]);
          const cmp = fixture.componentInstance;
          const pending = form.send(cmp);
          form.reopen(cmp);
          form.type(cmp);
          const listReads = service.ordersByHospital.calls.count();

          pending.next(order({ id: 'o-a', clinicalIndication: 'after' }));
          fixture.detectChanges();

          expect(form.isOpen(cmp)).toBeTrue();
          expect(form.typed(cmp)).toBe('typed since');
          expect(form.scope(cmp).stale()).toBeTrue();
          expect(toast.warning).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FORM_STALE');
          expect(toast.success).not.toHaveBeenCalled();
          // The row shows what was saved.
          expect(service.ordersByHospital.calls.count()).toBeGreaterThan(listReads);
          form.submit(cmp);
          expect(form.sent()).toHaveBeenCalledTimes(1);

          form.reopen(cmp);
          expect(form.scope(cmp).stale()).toBeFalse();
        });

        it(`${name}: opened on ANOTHER row meanwhile, that dialog is left as it is`, () => {
          create(['ROLE_DOCTOR'], [stored(), order({ id: 'o-b' })]);
          const cmp = fixture.componentInstance;
          const pending = form.send(cmp);
          form.reopen(cmp, 'o-b');
          form.type(cmp);

          pending.next(order({ id: 'o-a', clinicalIndication: 'after' }));
          fixture.detectChanges();

          expect(form.isOpen(cmp)).toBeTrue();
          expect(form.openOn(cmp)).toBe('o-b');
          expect(form.typed(cmp)).toBe('typed since');
          expect(form.scope(cmp).stale()).toBeFalse();
          expect(toast.success).not.toHaveBeenCalled();
          expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
        });
      }
    });

    it('review of #1809: an order saved after the tab was left and opened again is read by the tab now open', () => {
      create(['ROLE_DOCTOR']);
      const pending = sendOrder();
      fixture.destroy();
      fixture = TestBed.createComponent(UltrasoundTabComponent);
      fixture.detectChanges();
      const listReads = service.ordersByHospital.calls.count();

      pending.next(order());

      // The list, and the count of its worklist.
      expect(service.ordersByHospital.calls.count()).toBeGreaterThan(listReads);
    });

    it('review of #1809: an order sent for one patient that ends after another was picked in the dialog leaves her dialog as it is', () => {
      create(['ROLE_DOCTOR']);
      const cmp = fixture.componentInstance;
      const pending = sendOrder();

      cmp.onOrderPatientPicked({ id: 'p2' } as never);
      expect(cmp.orderSaving()).toBeTrue();
      pending.next(order());

      expect(cmp.showOrderModal()).toBeTrue();
      expect(cmp.orderForm.patientId).toBe('p2');
      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
      expect(cmp.orderSaving()).toBeFalse();
    });

    it('second review of #1809: the orders of one worklist are not left under the worklist chosen next whose read fails', () => {
      create(['ROLE_DOCTOR'], [order({ id: 'o-all-1' }), order({ id: 'o-all-2' })]);
      const cmp = fixture.componentInstance;
      expect(cmp.orders().map((o) => o.id)).toEqual(['o-all-1', 'o-all-2']);
      const failing = new Subject<UltrasoundOrderResponse[]>();
      service.pendingOrders.and.returnValue(failing);

      cmp.setWorklist('pending');
      expect(cmp.orders()).toEqual([]);
      failing.error(new Error('500'));

      expect(cmp.orders()).toEqual([]);
      expect(cmp.loading()).toBeFalse();
    });
  });
});
