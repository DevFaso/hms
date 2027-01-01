import { EnumLabelService } from '../core/enum-label.service';
import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';
import { AuditLogService, AuditEventLog } from '../services/audit-log.service';
import { ToastService } from '../core/toast.service';
import { AuditLogsComponent } from './audit-logs';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('AuditLogsComponent (QA D330)', () => {
  let component: AuditLogsComponent;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [AuditLogsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: AuditLogService,
          useValue: {
            list: () => of({ content: [], totalElements: 12, totalPages: 1 }),
            getEventTypeStatus: () => of([]),
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']),
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      AUDIT: {
        WRITE_POST: 'Création : {{entity}}',
        WRITE_ENTITY_UNKNOWN: 'enregistrement',
        DESC: {
          LABOR_ACTIVE_DISCLOSURE_ON_REFUSAL: 'Travail actif divulgué',
          LABOR_EPISODE_START_REFUSED_COORDINATION:
            'Ouverture d’un épisode de travail refusée : coordination des soins nécessaire',
          PATIENT_RECORD_VIEWED: 'Dossier patient consulté',
          ROLE_ASSIGNED: 'Rôle {{role}} attribué à {{name}}',
          LAB_DEFINITION_STEP: 'Examen {{code}} : étape {{step}}, statut {{status}}.',
          HOSPITAL_SCOPE_REFUSED: 'Accès à l’hôpital refusé ({{reason}})',
        },
        SCOPE_REFUSAL: { NOT_PERMITTED: 'aucun rôle actif dans cet hôpital' },
      },
      LAB: { APPROVAL_STATUS: { PENDING_QA_REVIEW: 'En attente de revue qualité' } },
      PORTAL: {
        ENUM: {
          ROLE: { PATIENT: 'Patient(e)', NURSE: 'Infirmier(ère)' },
          LAB_DEFINITION_ACTION: { SUBMIT_FOR_QA: 'Soumission à la revue qualité' },
          AUDIT_ENTITY_TYPE: {
            LAB_TEST_DEFINITION: 'Définition d’examen de laboratoire',
            REFERRAL: 'Orientation',
          },
        },
      },
    });
    translate.use('fr');
    component = TestBed.createComponent(AuditLogsComponent).componentInstance;
  });

  const row = (over: Partial<AuditEventLog>) => ({ ...over }) as AuditEventLog;

  it('r94: event choices sort by their translated labels without changing source order or values', () => {
    const labels = TestBed.inject(EnumLabelService);
    spyOn(labels, 'transform').and.callFake(
      (value) =>
        (
          ({ Z_CODE: 'Annulation', A_CODE: 'Création', M_CODE: 'Émission' }) as Record<
            string,
            string
          >
        )[String(value)] ?? String(value),
    );
    const source = [
      { eventType: 'M_CODE', count: 1 },
      { eventType: 'A_CODE', count: 2 },
      { eventType: 'Z_CODE', count: 3 },
    ];
    component.eventTypes.set(source as never);
    expect(component.sortedEventTypes().map((e) => e.eventType)).toEqual([
      'Z_CODE',
      'A_CODE',
      'M_CODE',
    ]);
    expect(source.map((e) => e.eventType)).toEqual(['M_CODE', 'A_CODE', 'Z_CODE']);
  });

  it('translates the non-disclosing labour refusal without naming a source hospital', () => {
    expect(
      component.describe(
        row({ eventDescription: 'Labour episode start refused: care coordination required' }),
      ),
    ).toBe('Ouverture d’un épisode de travail refusée : coordination des soins nécessaire');
  });

  it('translates the active labour disclosure on refusal', () => {
    expect(
      component.describe(
        row({
          eventDescription:
            'Cross-hospital active labour disclosed when refusing a second labour episode',
        }),
      ),
    ).toBe('Travail actif divulgué');
  });

  it('reads a class-name or enum entity type in the reader language', () => {
    expect(component.entityLabel('LabTestDefinition')).toBe('Définition d’examen de laboratoire');
    expect(component.entityLabel('REFERRAL')).toBe('Orientation');
    expect(component.entityLabel(null)).toBe('--');
  });

  it('describes a generic write row as an action, never as a raw route', () => {
    const text = component.describe(
      row({ eventDescription: 'POST /api/referrals/{id}/accept', entityType: 'REFERRAL' }),
    );
    expect(text).toBe('Création : Orientation');
    expect(text).not.toContain('/api');
  });

  it('keeps a written description as it is', () => {
    expect(component.describe(row({ eventDescription: 'Lab test definition approval step' }))).toBe(
      'Lab test definition approval step',
    );
  });

  it('QA D869: a hospital-scope refusal reads in the reader language, never as a raw enum', () => {
    const text = component.describe(
      row({ eventDescription: 'Hospital scope refused (NOT_PERMITTED)' }),
    );
    expect(text).toBe('Accès à l’hôpital refusé (aucun rôle actif dans cet hôpital)');
    expect(text).not.toContain('NOT_PERMITTED');
  });

  it('D774: reads a known English description in the reader language', () => {
    expect(component.describe(row({ eventDescription: 'Patient record viewed' }))).toBe(
      'Dossier patient consulté',
    );
    expect(
      component.describe(row({ eventDescription: "Assigned role 'ROLE_PATIENT' to Awa Traoré" })),
    ).toBe('Rôle Patient(e) attribué à Awa Traoré');
  });

  it('D774: never shows a raw role or action code in a description', () => {
    const text = component.describe(
      row({
        eventDescription:
          'Examen de laboratoire GLU : étape d’approbation SUBMIT_FOR_QA, nouveau statut En revue (ROLE_NURSE).',
      }),
    );
    expect(text).toContain('Soumission à la revue qualité');
    expect(text).toContain('Infirmier(ère)');
    expect(text).not.toMatch(/SUBMIT_FOR_QA|ROLE_NURSE/);
  });

  it('D774: keeps identifiers verbatim (test codes, person names, underscore codes)', () => {
    expect(
      component.describe(
        row({ eventDescription: 'Lab test GLU and HB_A1C updated by ROLE_NURSE' }),
      ),
    ).toBe('Lab test GLU and HB_A1C updated by Infirmier(ère)');
    expect(
      component.describe(row({ eventDescription: "Assigned role 'ROLE_PATIENT' to AWA TRAORE" })),
    ).toBe('Rôle Patient(e) attribué à AWA TRAORE');
    expect(
      component.describe(
        row({
          eventDescription:
            'Lab test definition GLU: approval step SUBMIT_FOR_QA, new status PENDING_QA_REVIEW.',
        }),
      ),
    ).toBe('Examen GLU : étape Soumission à la revue qualité, statut En attente de revue qualité.');
  });

  it('does not glue the stat-card number to its label', () => {
    const fixture = TestBed.createComponent(AuditLogsComponent);
    fixture.detectChanges();
    const card = (fixture.nativeElement as HTMLElement).querySelector('.card-info');
    expect(card?.textContent?.replaceAll(/\s+/g, ' ').trim()).toMatch(/^12 \S/);
  });
});

describe('AuditLogsComponent (QA D794: the server searches every page)', () => {
  let component: AuditLogsComponent;
  let list: jasmine.Spy;

  const page = (content: Partial<AuditEventLog>[], totalPages = 1) =>
    of({ content: content as AuditEventLog[], totalElements: content.length, totalPages });

  beforeEach(() => {
    list = jasmine.createSpy('list').and.returnValue(page([]));
    TestBed.configureTestingModule({
      imports: [AuditLogsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuditLogService, useValue: { list, getEventTypeStatus: () => of([]) } },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']),
        },
      ],
    });
    component = TestBed.createComponent(AuditLogsComponent).componentInstance;
    component.ngOnInit();
    list.calls.reset();
  });

  it('sends the typed search to the server, from the first page, after the user pauses', fakeAsync(() => {
    component.currentPage.set(3);
    component.searchTerm = ' Multi91064 ';
    component.onSearchInput();
    tick(100);
    expect(list).not.toHaveBeenCalled();
    tick(300);

    expect(list).toHaveBeenCalledTimes(1);
    expect(list.calls.mostRecent().args[0]).toEqual(
      jasmine.objectContaining({ page: 0, search: 'Multi91064' }),
    );
  }));

  it('shows what the server returned for the search, never a client-side filter of the old page', fakeAsync(() => {
    list.and.returnValue(page([{ userName: 'Awa', eventDescription: 'New user account created' }]));
    component.searchTerm = 'Multi91064';
    component.onSearchInput();
    tick(300);

    expect(component.logs().length).toBe(1);
  }));

  it('sends the event type to the server and goes back to the first page', () => {
    component.currentPage.set(2);
    component.selectedEventType = 'INVOICE_UPDATED';
    component.onEventTypeChange();

    expect(list).toHaveBeenCalledTimes(1);
    expect(list.calls.mostRecent().args[0]).toEqual(
      jasmine.objectContaining({ page: 0, eventType: 'INVOICE_UPDATED' }),
    );
  });

  it('keeps the search and the event type when paging', () => {
    list.and.returnValue(page([{ userName: 'Awa' }], 3));
    component.searchTerm = 'awa';
    component.selectedEventType = 'LOGIN';
    component.load();
    list.calls.reset();

    component.nextPage();

    expect(list.calls.mostRecent().args[0]).toEqual(
      jasmine.objectContaining({ page: 1, search: 'awa', eventType: 'LOGIN' }),
    );
  });

  it('sends no search or event type when both are empty', () => {
    component.load();

    const params = list.calls.mostRecent().args[0] as Record<string, unknown>;
    expect(params['search']).toBeUndefined();
    expect(params['eventType']).toBeUndefined();
  });
});

describe('AuditLogsComponent: the detail of a row (QA D4226, round 81)', () => {
  const mailed: AuditEventLog = {
    userName: 'caissier',
    hospitalName: 'H',
    roleName: 'ROLE_BILLING_SPECIALIST',
    eventType: 'DATA_EXPORT',
    eventDescription: 'POST /billing-invoices/{id}/email',
    details: JSON.stringify({
      invoiceEmailRecipients: [{ recipient: 'r***@wendpanga.test', recipientKind: 'GUARANTOR' }],
      attachment: true,
      reason: 'Employeur du patient',
    }),
    eventTimestamp: '2026-11-27T05:40:00',
    ipAddress: '10.0.0.1',
    status: 'SUCCESS',
    resourceId: 'i1',
    resourceName: '',
    entityType: 'INVOICE',
  };
  const plain: AuditEventLog = {
    ...mailed,
    userName: 'autre',
    eventType: 'DATA_CREATE',
    eventDescription: 'POST /referrals',
    details: '',
  };

  function mount(first: AuditEventLog = mailed) {
    TestBed.configureTestingModule({
      imports: [AuditLogsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: AuditLogService,
          useValue: {
            list: () => of({ content: [first, plain], totalElements: 2, totalPages: 1 }),
            getEventTypeStatus: () => of([]),
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']),
        },
      ],
    });
    const fixture = TestBed.createComponent(AuditLogsComponent);
    fixture.detectChanges();
    return fixture;
  }

  it('identifies the sender in a critical lab read-back detail', () => {
    const fixture = mount({
      ...plain,
      eventType: 'LAB_CRITICAL_READ_BACK',
      eventDescription: 'POST /lab-results/{id}/critical-read-back',
      entityType: 'LabResult',
      details: JSON.stringify({ criticalReadBack: true, selfAcknowledged: true }),
    });
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('button.desc-toggle')!.click();
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="audit-detail-self-ack"]')?.textContent?.trim()).toBe(
      'AUDIT.ACKNOWLEDGED_BY_AUTHOR',
    );
  });

  it('a mailed invoice row opens a detail with the masked recipient, its kind and the reason', () => {
    const fixture = mount();
    const host = fixture.nativeElement as HTMLElement;
    const toggles = host.querySelectorAll<HTMLButtonElement>('button.desc-toggle');
    // Every row opens: the description, cut to the column's width, is read whole in the detail.
    expect(toggles.length).toBe(2);
    expect(toggles[0].getAttribute('aria-expanded')).toBe('false');
    expect(host.querySelector('[data-testid="audit-detail"]')).toBeNull();

    toggles[0].click();
    fixture.detectChanges();

    const detail = host.querySelector('[data-testid="audit-detail"]')!;
    expect(toggles[0].getAttribute('aria-expanded')).toBe('true');
    expect(toggles[0].getAttribute('aria-controls')).toBe(detail.id);
    expect(detail.textContent).toContain('r***@wendpanga.test');
    expect(detail.textContent).toContain('AUDIT.RECIPIENT_KIND.GUARANTOR');
    expect(detail.textContent).toContain('Employeur du patient');

    toggles[0].click();
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="audit-detail"]')).toBeNull();
  });

  it('a row that keeps no detail still opens, on its whole description', () => {
    const long =
      'Hospital suspended: reason="Unpaid for three months, decided by the board after two reminders went unanswered"';
    const fixture = mount({ ...plain, eventDescription: long, entityType: 'HOSPITAL' });
    const host = fixture.nativeElement as HTMLElement;
    const toggle = host.querySelector<HTMLButtonElement>('button.desc-toggle')!;
    toggle.click();
    fixture.detectChanges();

    const detail = host.querySelector('[data-testid="audit-detail"]')!;
    expect(toggle.getAttribute('aria-controls')).toBe(detail.id);
    expect(detail.querySelector('[data-testid="audit-detail-description"]')?.textContent).toBe(
      fixture.componentInstance.describe({ ...plain, eventDescription: long }),
    );
    // Nothing else is made up for a row that keeps nothing else.
    expect(detail.querySelectorAll('dt').length).toBe(1);
  });

  it('names the hospital a row is about, in the row and in its detail; a row without a name shows none', () => {
    const fixture = mount({
      ...plain,
      eventType: 'HOSPITAL_SUSPENDED',
      eventDescription: 'Hospital suspended',
      entityType: 'HOSPITAL',
      entityName: ' Clinique du Fleuve ',
    });
    const host = fixture.nativeElement as HTMLElement;
    const names = host.querySelectorAll('[data-testid="audit-entity-name"]');
    // The second row (no entityName) shows its entity alone.
    expect(names.length).toBe(1);
    expect(names[0].textContent).toBe('Clinique du Fleuve');
    expect(names[0].closest('tr')).toBe(host.querySelector<HTMLTableRowElement>('tr.data-row'));

    host.querySelector<HTMLButtonElement>('button.desc-toggle')!.click();
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="audit-detail-entity"]')?.textContent).toBe(
      'Clinique du Fleuve',
    );
  });

  it('closes the open detail when the rows are replaced (another page, another filter)', () => {
    const fixture = mount();
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('button.desc-toggle')!.click();
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="audit-detail"]')).not.toBeNull();

    fixture.componentInstance.load();
    fixture.detectChanges();
    expect(fixture.componentInstance.openDetail()).toBeNull();
    expect(host.querySelector('[data-testid="audit-detail"]')).toBeNull();
  });

  it('never reads a name from the resource columns: only the server-named entity is shown', () => {
    const fixture = mount({
      ...plain,
      entityType: 'PATIENT',
      resourceId: 'p1',
      resourceName: 'Awa Traoré',
      entityName: null,
    });
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="audit-entity-name"]')).toBeNull();
    expect(host.querySelector('.entity-cell')?.textContent).not.toContain('Awa');
  });
});

describe('r94 audit count presentation', () => {
  it('groups the KPI and renders a complete total sentence', () => {
    TestBed.configureTestingModule({
      imports: [AuditLogsComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: AuditLogService,
          useValue: {
            list: () =>
              of({
                content: [
                  {
                    userName: 'Test',
                    hospitalName: 'Hospital',
                    roleName: 'ROLE_ADMIN',
                    eventType: 'READ',
                    eventDescription: 'Test',
                    details: '',
                    eventTimestamp: '2026-11-02T10:00:00',
                    ipAddress: '',
                    status: 'SUCCESS',
                    resourceId: '',
                    resourceName: '',
                    entityType: '',
                  },
                ],
                totalElements: 7363,
                totalPages: 369,
              }),
            getEventTypeStatus: () => of([]),
          },
        },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      AUDIT: { EVENTS_TOTAL_OTHER: '{{displayCount}} events in total' },
    });
    translate.use('en');
    const fixture = TestBed.createComponent(AuditLogsComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.card-value').textContent).toContain('7,363');
    expect(fixture.nativeElement.querySelector('.pagination-info').textContent).toContain(
      '7,363 events in total',
    );
  });
});

/** Review of #1674: the date-time filters are 24-hour pairs; a refused draft holds Apply and the pager. */
describe('AuditLogsComponent date-time filters (review of #1674)', () => {
  let fixture: ComponentFixture<AuditLogsComponent>;
  let list: jasmine.Spy;

  async function settle(): Promise<void> {
    for (let i = 0; i < 4; i++) {
      fixture.detectChanges();
      await fixture.whenStable();
    }
  }

  beforeEach(async () => {
    list = jasmine
      .createSpy('list')
      .and.returnValue(of({ content: [], totalElements: 60, totalPages: 3 }));
    TestBed.configureTestingModule({
      imports: [AuditLogsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: AuditLogService, useValue: { list, getEventTypeStatus: () => of([]) } },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']),
        },
      ],
    });
    fixture = TestBed.createComponent(AuditLogsComponent);
    await settle();
  });

  it('follow-up to #1674: a date filter applied or cleared reads from the first page', async () => {
    const c = fixture.componentInstance;
    c.currentPage.set(2);
    c.fromDate = '2026-02-01T08:00';
    c.toDate = '2026-02-10T18:00';
    await settle();
    c.applyDateFilter();
    expect(c.currentPage()).toBe(0);
    expect(list.calls.mostRecent().args[0]).toEqual(jasmine.objectContaining({ page: 0 }));
    c.currentPage.set(2);
    c.clearDateFilter();
    expect(c.currentPage()).toBe(0);
    expect(list.calls.mostRecent().args[0]).toEqual(jasmine.objectContaining({ page: 0 }));
  });

  it('Apply and the pager never read while a time on screen is one the field refuses', async () => {
    const el = fixture.nativeElement as HTMLElement;
    const time = el.querySelector<HTMLInputElement>(
      '.filter-bar app-date-time-field input[data-time-field]',
    )!;
    time.value = '25:00';
    time.dispatchEvent(new Event('input'));
    await settle();
    const before = list.calls.count();
    const c = fixture.componentInstance;
    c.applyDateFilter();
    c.nextPage();
    await settle();
    expect(list.calls.count()).toBe(before);
    expect(time.getAttribute('aria-invalid')).toBe('true');
    expect(c.currentPage()).toBe(0);
    // Review of #1674: a refused event-type change leaves the page on the one shown.
    c.currentPage.set(1);
    c.onEventTypeChange();
    expect(c.currentPage()).toBe(1);
    expect(list.calls.count()).toBe(before);
    // Review of #1674, round 2: so does a search typed while the time is refused.
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date());
    try {
      (c as unknown as { searchChanges: { next(v: string): void } }).searchChanges.next('fictif');
      jasmine.clock().tick(1000);
    } finally {
      jasmine.clock().uninstall();
    }
    expect(c.currentPage()).toBe(1);
    expect(list.calls.count()).toBe(before);
  });
});
