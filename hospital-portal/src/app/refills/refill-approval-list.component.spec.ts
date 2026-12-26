import {
  ComponentFixture,
  DeferBlockBehavior,
  DeferBlockState,
  TestBed,
} from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { NEVER, of, throwError } from 'rxjs';

import { RefillApprovalListComponent } from './refill-approval-list.component';
import {
  RefillApprovalService,
  RefillRequest,
  RefillStatus,
} from '../services/refill-approval.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { StoryboardService } from '../services/storyboard.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('RefillApprovalListComponent', () => {
  let fixture: ComponentFixture<RefillApprovalListComponent>;
  let component: RefillApprovalListComponent;
  let service: jasmine.SpyObj<RefillApprovalService>;
  let toast: jasmine.SpyObj<ToastService>;

  function refill(overrides: Partial<RefillRequest> = {}): RefillRequest {
    return {
      id: 'r1',
      prescriptionId: 'rx1',
      medicationName: 'Metformin 500mg',
      patientId: 'p1',
      status: 'REQUESTED',
      preferredPharmacy: 'CVS',
      notes: 'running low',
      providerNotes: null,
      requestedAt: '2026-05-01T10:00:00',
      updatedAt: '2026-05-01T10:00:00',
      ...overrides,
    };
  }

  function page(items: RefillRequest[]) {
    return of({
      content: items,
      totalElements: items.length,
      totalPages: 1,
      size: 50,
      number: 0,
    });
  }

  /** Reaches past `protected` — the spec exercises the same surface the template does. */
  interface TemplateApi {
    approve(r: RefillRequest): void;
    reject(r: RefillRequest): Promise<void>;
    pause(r: RefillRequest): void;
    isOpen(s: RefillStatus): boolean;
    canPause(s: RefillStatus): boolean;
    statusBadgeClass(s: RefillStatus): string;
    decisionNotes: Record<string, string>;
    setFilter(v: RefillStatus | 'ALL'): void;
    dismissChecks(r: RefillRequest): void;
  }

  let storyboardReads = 0;

  function api(): TemplateApi {
    return component as unknown as TemplateApi;
  }

  beforeEach(async () => {
    service = jasmine.createSpyObj<RefillApprovalService>('RefillApprovalService', [
      'list',
      'approve',
      'reject',
      'pause',
      'pharmacistReview',
      'pharmacistRefuse',
      'releaseAsPrescribed',
    ]);
    service.list.and.returnValue(page([]));
    service.approve.and.returnValue(of(refill({ status: 'APPROVED' })));
    service.reject.and.returnValue(of(refill({ status: 'DENIED' })));
    service.pause.and.returnValue(of(refill({ status: 'PAUSED' })));
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);

    storyboardReads = 0;
    await TestBed.configureTestingModule({
      imports: [RefillApprovalListComponent, TranslateTestingModule.forRoot()],
      // The patient-safety band waits for its card to come into view: the specs say when it does.
      deferBlockBehavior: DeferBlockBehavior.Manual,
      providers: [
        provideRouter([]),
        { provide: RefillApprovalService, useValue: service },
        { provide: ToastService, useValue: toast },
        // The patient-safety band of a prescriber's open card reads the storyboard.
        {
          provide: StoryboardService,
          useValue: {
            getStoryboard: () => {
              storyboardReads++;
              return NEVER;
            },
            getDispenseStrip: () => NEVER,
          },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(RefillApprovalListComponent);
    component = fixture.componentInstance;
  });

  it('loads the pending queue on init', () => {
    fixture.detectChanges();
    expect(service.list).toHaveBeenCalledWith('REQUESTED', 0, 200); // QA D1347
  });

  // QA D1276 (round 27): three "Paracétamol" cards could not be told apart.
  it('QA D1276: each card names the patient and the MRN', () => {
    service.list.and.returnValue(
      page([
        refill({ id: 'r1', patientName: 'Awa Kaboré', patientMrn: 'CHW9395' }),
        refill({ id: 'r2', patientName: 'Ali Ouédraogo', patientMrn: null }),
        refill({ id: 'r3' }),
      ]),
    );
    fixture.detectChanges();
    const patientOf = (id: string) =>
      (fixture.nativeElement as HTMLElement)
        .querySelector(`[data-testid="refill-card-${id}"] [data-testid="refill-patient"]`)
        ?.textContent?.replace(/\s+/g, ' ')
        .trim();
    expect(patientOf('r1')).toContain('Awa Kaboré (CHW9395)');
    expect(patientOf('r2')).toContain('Ali Ouédraogo');
    expect(patientOf('r2')).not.toContain('(');
    expect(patientOf('r3')).toContain('REFILLS.UNKNOWN_PATIENT');
  });

  it('renders the empty state when the queue is clear', () => {
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="refill-list-empty"]')).not.toBeNull();
  });

  it('surfaces an error state when the queue cannot be loaded', () => {
    service.list.and.returnValue(throwError(() => new Error('500')));
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="refill-list-error"]')).not.toBeNull();
  });

  it('sends no status param for the ALL filter', () => {
    fixture.detectChanges();
    api().setFilter('ALL');
    expect(service.list).toHaveBeenCalledWith(undefined, 0, 200); // QA D1347
  });

  it('offers a PAUSED filter so held requests stay findable', () => {
    fixture.detectChanges();
    api().setFilter('PAUSED');
    expect(service.list).toHaveBeenCalledWith('PAUSED', 0, 200); // QA D1347
  });

  // ── The decision actions ────────────────────────────────────

  it('approves without notes, which the backend allows', () => {
    fixture.detectChanges();
    api().approve(refill());

    expect(service.approve).toHaveBeenCalledWith('r1', {});
    expect(toast.success).toHaveBeenCalled();
  });

  it('passes provider notes through on approval when they were typed', () => {
    fixture.detectChanges();
    api().decisionNotes['r1'] = '  pick up by Friday  ';
    api().approve(refill());

    expect(service.approve).toHaveBeenCalledWith('r1', { providerNotes: 'pick up by Friday' });
  });

  it('refuses to reject without a reason and never calls the server', () => {
    fixture.detectChanges();
    api().reject(refill());

    expect(service.reject).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalled();
  });

  it('QA D1305: a refusal without notes marks the card notes box, not only a toast', () => {
    service.list.and.returnValue(page([refill()]));
    fixture.detectChanges();
    api().reject(refill());
    fixture.detectChanges();
    const box = (fixture.nativeElement as HTMLElement).querySelector('#refill-notes-r1')!;
    expect(box.getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement).toBe(box);
  });

  it('refuses to pause without a reason — the patient is shown that note', () => {
    fixture.detectChanges();
    api().pause(refill());

    expect(service.pause).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalled();
  });

  it('pauses with the typed reason and reloads the queue', () => {
    fixture.detectChanges();
    service.list.calls.reset();
    api().decisionNotes['r1'] = 'Need an A1c first';
    api().pause(refill());

    expect(service.pause).toHaveBeenCalledWith('r1', { providerNotes: 'Need an A1c first' });
    expect(toast.success).toHaveBeenCalled();
    expect(service.list).toHaveBeenCalled();
  });

  it('reports a failed decision instead of silently reloading', () => {
    service.pause.and.returnValue(throwError(() => new Error('500')));
    fixture.detectChanges();
    api().decisionNotes['r1'] = 'Need an A1c first';
    api().pause(refill());

    expect(toast.error).toHaveBeenCalled();
    expect(toast.success).not.toHaveBeenCalled();
  });

  it('ignores a second action while one is in flight', () => {
    fixture.detectChanges();
    // A call that never settles keeps busyId set.
    service.approve.and.returnValue(NEVER);
    api().approve(refill());
    api().approve(refill({ id: 'r2' }));

    expect(service.approve).toHaveBeenCalledTimes(1);
  });

  // ── Which cards stay actionable ─────────────────────────────

  it('keeps a paused request open to a decision', () => {
    expect(api().isOpen('PAUSED')).toBeTrue();
    expect(api().isOpen('REQUESTED')).toBeTrue();
  });

  it('closes the action row once a request is decided', () => {
    expect(api().isOpen('APPROVED')).toBeFalse();
    expect(api().isOpen('DENIED')).toBeFalse();
    expect(api().isOpen('CANCELLED')).toBeFalse();
    expect(api().isOpen('DISPENSED')).toBeFalse();
  });

  it('hides the hold button on an already-held request', () => {
    expect(api().canPause('REQUESTED')).toBeTrue();
    expect(api().canPause('PAUSED')).toBeFalse();
  });

  it('renders the action row for a paused card, hold button excluded', () => {
    service.list.and.returnValue(page([refill({ status: 'PAUSED' })]));
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="refill-approve-r1"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="refill-reject-r1"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="refill-pause-r1"]')).toBeNull();
  });

  it('renders all three actions on a pending card', () => {
    service.list.and.returnValue(page([refill()]));
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="refill-pause-r1"]')).not.toBeNull();
  });

  it('gives a paused request its own badge, distinct from pending', () => {
    expect(api().statusBadgeClass('PAUSED')).not.toBe(api().statusBadgeClass('REQUESTED'));
  });

  it('QA CX-010: refusing a refill asks first even with its reason written; a no sends nothing', async () => {
    fixture.detectChanges();
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    api().decisionNotes['r1'] = 'Not without a visit';
    await api().reject(refill());
    expect(ask).toHaveBeenCalledTimes(1);
    expect(service.reject).not.toHaveBeenCalled();
  });

  // ── Policy rule 1 (provisional, QA D2308): only a prescriber approves a renewal ─────────────

  describe('policy rule 1: the pharmacy reviews, flags, refuses and releases; it never approves', () => {
    function renderFor(items: RefillRequest[]): HTMLElement {
      service.list.and.returnValue(page(items));
      (component as unknown as { setFilter(v: RefillStatus | 'ALL'): void }).setFilter('REQUESTED');
      fixture.detectChanges();
      return fixture.nativeElement as HTMLElement;
    }

    interface PharmacyApi {
      forward(r: RefillRequest): void;
      release(r: RefillRequest): void;
      pharmacistRefuse(r: RefillRequest): Promise<void>;
      decisionNotes: Record<string, string>;
    }

    function pharmacy(): PharmacyApi {
      return component as unknown as PharmacyApi;
    }

    let confirmAsk: jasmine.Spy;

    beforeEach(() => {
      confirmAsk = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
    });

    it('no pharmacist-approved renewal: a pharmacist sees no Approve, Hold or Refuse-as-prescriber', () => {
      const host = renderFor([refill({ pharmacyView: true, writtenRefillLeft: false })]);
      expect(host.querySelector('[data-testid="refill-approve-r1"]')).toBeNull();
      expect(host.querySelector('[data-testid="refill-pause-r1"]')).toBeNull();
      expect(host.querySelector('[data-testid="refill-reject-r1"]')).toBeNull();
      expect(host.querySelector('[data-testid="refill-forward-r1"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="refill-pharmacist-refuse-r1"]')).not.toBeNull();
      // No written refill is left: the pharmacy cannot release it either, and the card says who can.
      expect(host.querySelector('[data-testid="refill-release-r1"]')).toBeNull();
      expect(host.querySelector('[data-testid="refill-needs-prescriber"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="refill-pharmacy-rule"]')).not.toBeNull();
    });

    it('a prescriber keeps the three decisions and gets none of the pharmacy steps', () => {
      const host = renderFor([refill({ pharmacyView: false, writtenRefillLeft: true })]);
      expect(host.querySelector('[data-testid="refill-approve-r1"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="refill-pause-r1"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="refill-reject-r1"]')).not.toBeNull();
      expect(host.querySelector('[data-testid="refill-release-r1"]')).toBeNull();
      expect(host.querySelector('[data-testid="refill-forward-r1"]')).toBeNull();
    });

    it('a refill already written on the prescription is released as ordinary dispensing', () => {
      const item = refill({ pharmacyView: true, writtenRefillLeft: true });
      const host = renderFor([item]);
      service.releaseAsPrescribed.and.returnValue(of(item));
      expect(host.querySelector('[data-testid="refill-release-r1"]')).not.toBeNull();
      pharmacy().release(item);
      expect(service.releaseAsPrescribed).toHaveBeenCalledOnceWith('r1');
      expect(service.approve).not.toHaveBeenCalled();
    });

    it('forwarding needs the remarks of the pharmacist, marked on the card, and sends them to the prescriber', () => {
      const item = refill({ pharmacyView: true });
      const host = renderFor([item]);
      service.pharmacistReview.and.returnValue(of(item));
      pharmacy().forward(item);
      expect(service.pharmacistReview).not.toHaveBeenCalled();
      expect(host.querySelector('#refill-notes-r1')!.getAttribute('aria-invalid')).toBe('true');

      pharmacy().decisionNotes['r1'] = '  Demandé 12 jours trop tôt ';
      pharmacy().forward(item);
      expect(service.pharmacistReview).toHaveBeenCalledOnceWith('r1', 'Demandé 12 jours trop tôt');
    });

    it('a refusal to dispense needs its reason and asks first; a no sends nothing', async () => {
      const item = refill({ pharmacyView: true });
      renderFor([item]);
      service.pharmacistRefuse.and.returnValue(of(item));
      await pharmacy().pharmacistRefuse(item);
      expect(service.pharmacistRefuse).not.toHaveBeenCalled();

      pharmacy().decisionNotes['r1'] = 'Interaction avec la warfarine';
      confirmAsk.and.resolveTo(false);
      await pharmacy().pharmacistRefuse(item);
      expect(service.pharmacistRefuse).not.toHaveBeenCalled();

      confirmAsk.and.resolveTo(true);
      await pharmacy().pharmacistRefuse(item);
      expect(service.pharmacistRefuse).toHaveBeenCalledOnceWith(
        'r1',
        'Interaction avec la warfarine',
      );
    });

    it('a decided card shows the note of the pharmacist and on what authority it was decided', () => {
      service.list.and.returnValue(
        page([
          refill({
            status: 'DENIED',
            pharmacyView: true,
            pharmacistNote: 'Interaction avec la warfarine',
            decisionBasis: 'PHARMACIST_REFUSAL',
          }),
        ]),
      );
      (component as unknown as { setFilter(v: RefillStatus | 'ALL'): void }).setFilter('DENIED');
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      expect(host.querySelector('[data-testid="refill-pharmacist-note"]')!.textContent).toContain(
        'Interaction avec la warfarine',
      );
      expect(host.querySelector('[data-testid="refill-decision-basis"]')!.textContent).toContain(
        'REFILLS.BASIS_PHARMACIST_REFUSAL',
      );
      expect(host.querySelector('[data-testid="refill-pharmacy-actions"]')).toBeNull();
    });
  });

  describe('QA R117 RT-K: the prescriber decides on the original order, and an approval shows what the checks found', () => {
    const host = () => fixture.nativeElement as HTMLElement;
    const text = (testId: string) =>
      host().querySelector(`[data-testid="${testId}"]`)?.textContent?.replace(/\s+/g, ' ').trim();

    /** The body of an approval the server answered with findings. */
    function findings(
      cards: {
        summary: string;
        indicator: 'warning' | 'critical';
        exceptionKey?: string;
        reasonAtSignature?: boolean;
        reviewRequired?: boolean;
      }[],
      extra: Record<string, unknown> = {},
    ) {
      return throwError(() => ({
        status: 400,
        error: {
          message: 'Des alertes concernent cette ordonnance.',
          cdsAdvisories: cards.map((c) => ({ ...c, source: { label: 'test' } })),
          ...extra,
        },
      }));
    }

    it('shows the dose, frequency, duration, quantity, the dates, the patient safety band and a link to the orders', async () => {
      service.list.and.returnValue(
        page([
          refill({
            order: {
              dosage: '500 mg',
              frequency: '2 fois par jour',
              duration: '30 jours',
              quantity: 60,
              prescribedAt: '2026-11-02T09:30:00',
              lastDispensedAt: null,
              refillsAllowed: 2,
              refillsUsed: 2,
              otherActiveOrders: 0,
            },
          }),
        ]),
      );
      fixture.detectChanges();

      expect(text('refill-order-posology')).toContain('500 mg');
      expect(text('refill-order-posology')).toContain('2 fois par jour');
      expect(text('refill-order-quantity')).toContain('60');
      expect(text('refill-order-prescribed')).not.toContain('ORDER_NOT_RECORDED');
      expect(text('refill-order-last-dispensed')).toContain('REFILLS.ORDER_NEVER_DISPENSED');
      expect(text('refill-order-refills')).toContain('REFILLS.ORDER_REFILLS_VALUE');
      // Review of #1814: the band is read when its card comes into view, not for every row of the queue.
      expect(host().querySelector('app-patient-safety-header')).toBeNull();
      expect(storyboardReads).toBe(0);
      // Round 2 of #1814: its place says so until then, and says so when it cannot be loaded.
      expect(text('refill-safety-wait')).toBe('PATIENT_SAFETY.LOADING');
      const [band] = await fixture.getDeferBlocks();
      await band.render(DeferBlockState.Complete);
      expect(host().querySelector('app-patient-safety-header')).not.toBeNull();
      expect(storyboardReads).toBe(1);
      expect(host().querySelector('[data-testid="refill-other-orders"]')).toBeNull();
      const link = host().querySelector<HTMLAnchorElement>('[data-testid="refill-view-orders-r1"]');
      expect(link?.getAttribute('href')).toBe('/prescriptions?patientId=p1');
      await band.render(DeferBlockState.Error);
      expect(text('refill-safety-error')).toBe('PATIENT_SAFETY.UNAVAILABLE');
    });

    it('says when the patient has other running orders of the same medicine', () => {
      service.list.and.returnValue(page([refill({ order: { otherActiveOrders: 2 } })]));
      fixture.detectChanges();
      expect(text('refill-other-orders')).toContain('REFILLS.OTHER_ORDERS_OTHER');
    });

    it('a card with no order (the pharmacy view, a decided request) shows no order block and no safety band', () => {
      service.list.and.returnValue(page([refill({ pharmacyView: true }), refill({ id: 'r2' })]));
      fixture.detectChanges();
      expect(host().querySelector('[data-testid^="refill-order-"]')).toBeNull();
      expect(host().querySelector('app-patient-safety-header')).toBeNull();
    });

    it('an approval answered with findings shows them; the second press sends their token back', () => {
      service.list.and.returnValue(page([refill()]));
      service.approve.and.returnValue(
        findings([
          { summary: 'Interaction : warfarine', indicator: 'warning', exceptionKey: 'renewal:abc' },
        ]),
      );
      fixture.detectChanges();
      api().approve(refill());
      fixture.detectChanges();

      expect(service.approve).toHaveBeenCalledWith('r1', {});
      expect(toast.success).not.toHaveBeenCalled();
      expect(text('refill-checks-r1')).toContain('Interaction : warfarine');
      expect(text('refill-approve-r1')).toBe('REFILLS.ACTION_APPROVE_CONFIRM');
      expect(host().querySelector('[data-testid="refill-checks-reason-r1"]')).toBeNull();

      service.approve.and.returnValue(of(refill({ status: 'APPROVED' })));
      api().approve(refill());
      expect(service.approve).toHaveBeenCalledWith('r1', { checksToken: 'renewal:abc' });
      expect(toast.success).toHaveBeenCalled();
      fixture.detectChanges();
      expect(host().querySelector('[data-testid="refill-checks-r1"]')).toBeNull();
    });

    it('review of #1814: a reload keeps the cards of the same requests, so their safety band is not read again', async () => {
      service.list.and.returnValue(page([refill({ order: { otherActiveOrders: 0 } })]));
      fixture.detectChanges();
      const [band] = await fixture.getDeferBlocks();
      await band.render(DeferBlockState.Complete);
      const card = host().querySelector('[data-testid="refill-card-r1"]');
      expect(storyboardReads).toBe(1);

      // The same request, a new object: what every decision's reload answers.
      service.list.and.returnValue(page([refill({ order: { otherActiveOrders: 0 } })]));
      api().setFilter('REQUESTED');
      fixture.detectChanges();

      expect(host().querySelector('[data-testid="refill-card-r1"]')).toBe(card);
      expect(host().querySelector('app-patient-safety-header')).not.toBeNull();
      expect(storyboardReads).toBe(1);
    });

    it('review of #1814: a warning the signature holds (a reason at the signature, a dose under review) needs the written reason too', () => {
      for (const flag of [{ reasonAtSignature: true }, { reviewRequired: true }]) {
        service.list.and.returnValue(page([refill()]));
        service.approve.and.returnValue(
          findings([
            {
              summary: 'Paracétamol : plus de 4 g par 24 h',
              indicator: 'warning',
              exceptionKey: 'renewal:held',
              ...flag,
            },
          ]),
        );
        fixture.detectChanges();
        api().approve(refill());
        fixture.detectChanges();
        expect(host().querySelector('[data-testid="refill-checks-reason-r1"]'))
          .withContext(JSON.stringify(flag))
          .not.toBeNull();

        service.approve.calls.reset();
        api().approve(refill());
        expect(service.approve).withContext(JSON.stringify(flag)).not.toHaveBeenCalled();
        api().dismissChecks(refill());
        fixture.detectChanges();
      }
    });

    it('a critical finding is confirmed only with a written reason, sent with the token', () => {
      service.list.and.returnValue(page([refill()]));
      service.approve.and.returnValue(
        findings([
          { summary: 'Interaction majeure', indicator: 'critical', exceptionKey: 'renewal:xyz' },
        ]),
      );
      fixture.detectChanges();
      api().approve(refill());
      fixture.detectChanges();
      expect(host().querySelector('[data-testid="refill-checks-reason-r1"]')).not.toBeNull();

      service.approve.calls.reset();
      api().approve(refill());
      expect(service.approve).not.toHaveBeenCalled();
      expect(host().querySelector('#refill-checks-reason-r1')?.getAttribute('aria-invalid')).toBe(
        'true',
      );

      (component as unknown as { checksReasons: Record<string, string> }).checksReasons['r1'] =
        ' Bénéfice supérieur au risque ';
      service.approve.and.returnValue(of(refill({ status: 'APPROVED' })));
      api().approve(refill());
      expect(service.approve).toHaveBeenCalledWith('r1', {
        checksToken: 'renewal:xyz',
        checksReason: 'Bénéfice supérieur au risque',
      });
    });

    it('a refusal nothing sent back can pass (an allergy to review on the order) offers no confirmation', () => {
      service.list.and.returnValue(page([refill()]));
      service.approve.and.returnValue(
        findings([{ summary: 'Allergie documentée : pénicilline', indicator: 'critical' }], {
          field: 'allergyPrescriberReview',
        }),
      );
      fixture.detectChanges();
      api().approve(refill());
      fixture.detectChanges();

      expect(text('refill-checks-r1')).toContain('Allergie documentée');
      expect(text('refill-checks-blocked')).toContain('REFILLS.CHECKS_BLOCKED');
      expect(text('refill-approve-r1')).toBe('REFILLS.ACTION_APPROVE');
      expect(host().querySelector('[data-testid="refill-checks-reason-r1"]')).toBeNull();

      // Pressing again asks the server again, with no token: nothing was acknowledged.
      api().approve(refill());
      expect(service.approve.calls.mostRecent().args).toEqual(['r1', {}]);
    });

    it('closing the findings without approving forgets their token', () => {
      service.list.and.returnValue(page([refill()]));
      service.approve.and.returnValue(
        findings([{ summary: 'Doublon', indicator: 'warning', exceptionKey: 'renewal:abc' }]),
      );
      fixture.detectChanges();
      api().approve(refill());
      fixture.detectChanges();
      host().querySelector<HTMLButtonElement>('[data-testid="refill-checks-dismiss-r1"]')?.click();
      fixture.detectChanges();

      expect(host().querySelector('[data-testid="refill-checks-r1"]')).toBeNull();
      api().approve(refill());
      expect(service.approve.calls.mostRecent().args).toEqual(['r1', {}]);
    });
  });
});
