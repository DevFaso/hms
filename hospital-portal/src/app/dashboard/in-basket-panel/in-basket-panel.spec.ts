import { displayTimeZone, hospitalNow } from '../../shared/hospital-clock';
import { registerLocaleData } from '@angular/common';
import localeFr from '@angular/common/locales/fr';

import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { of, throwError, Subject } from 'rxjs';
import { InBasketPanelComponent } from './in-basket-panel';
import {
  InBasketService,
  InBasketPage,
  InBasketSummary,
  InBasketItem,
} from '../../services/in-basket.service';
import { TranslateService } from '@ngx-translate/core';
import { RoleContextService } from '../../core/role-context.service';
import { Router, provideRouter } from '@angular/router';

import { resetStoredLangForTests } from '../../shared/i18n/app-locale';
import { ToastService } from '../../core/toast.service';
import { HttpErrorResponse } from '@angular/common/http';
function mockItem(overrides: Partial<InBasketItem> = {}): InBasketItem {
  return {
    id: 'ib-1',
    itemType: 'RESULT',
    priority: 'CRITICAL',
    status: 'UNREAD',
    title: 'CRITICAL: Troponin I > 2.0',
    body: 'Value: 2.5 ng/mL',
    referenceId: 'ref-1',
    referenceType: 'LAB_RESULT',
    encounterId: 'enc-1',
    patientId: 'pat-1',
    patientName: 'John Doe',
    orderingProviderName: 'Dr. Smith',
    createdAt: '2025-07-15T10:00:00',
    readAt: null,
    acknowledgedAt: null,
    ...overrides,
  };
}

function mockSummary(): InBasketSummary {
  return { totalUnread: 3, resultUnread: 2, orderUnread: 1, messageUnread: 0, taskUnread: 0 };
}

function mockPage(items: InBasketItem[] = [mockItem()]): InBasketPage {
  return { content: items, totalElements: items.length, totalPages: 1, number: 0, size: 20 };
}

import { UrgentAlertsService } from '../../services/urgent-alerts.service';
import { UrgentAlertsStub, urgentAlertsStub } from '../../testing/urgent-alerts.stub';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

registerLocaleData(localeFr);

describe('InBasketPanelComponent', () => {
  let component: InBasketPanelComponent;
  let fixture: ComponentFixture<InBasketPanelComponent>;
  let inBasketSpy: jasmine.SpyObj<InBasketService>;
  let urgentAlerts: UrgentAlertsStub;

  beforeEach(async () => {
    urgentAlerts = urgentAlertsStub();
    inBasketSpy = jasmine.createSpyObj('InBasketService', [
      'getItems',
      'getSummary',
      'markAsRead',
      'acknowledge',
    ]);

    inBasketSpy.getItems.and.returnValue(of(mockPage()));
    inBasketSpy.getSummary.and.returnValue(of(mockSummary()));

    await TestBed.configureTestingModule({
      imports: [InBasketPanelComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: InBasketService, useValue: inBasketSpy },
        { provide: UrgentAlertsService, useValue: urgentAlerts },
        provideRouter([]),
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(InBasketPanelComponent);
    component = fixture.componentInstance;
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('reloads items and the unread badge when the hospital scope changes, dropping the old rows first', () => {
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.activeHospitalId = 'hospital-a';
    fixture.detectChanges();
    expect(inBasketSpy.getItems).toHaveBeenCalledTimes(1);
    expect(component.items().length).toBe(1);

    // The next read, issued under hospital B, has not answered yet.
    inBasketSpy.getItems.and.returnValue(of(mockPage([])));
    inBasketSpy.getSummary.and.returnValue(of({ ...mockSummary(), totalUnread: 0 }));
    roleContext.activeHospitalId = 'hospital-b';
    fixture.detectChanges();

    expect(inBasketSpy.getItems).toHaveBeenCalledTimes(2);
    expect(inBasketSpy.getSummary).toHaveBeenCalledTimes(2);
    expect(component.items()).toEqual([]);
    expect(component.badgeCount()).toBe(0);
  });

  it('should load items and summary on init', () => {
    fixture.detectChanges();
    expect(inBasketSpy.getItems).toHaveBeenCalled();
    expect(inBasketSpy.getSummary).toHaveBeenCalled();
    expect(component.items().length).toBe(1);
    expect(component.summary().totalUnread).toBe(3);
  });

  it('should set loading to false after load', () => {
    fixture.detectChanges();
    expect(component.loading()).toBeFalse();
  });

  it('should handle load error gracefully', () => {
    inBasketSpy.getItems.and.returnValue(throwError(() => new Error('fail')));
    fixture.detectChanges();
    expect(component.loading()).toBeFalse();
    expect(component.items().length).toBe(0);
  });

  it('keeps a successful empty inbox visible when only counts fail, then clears the summary warning on retry', () => {
    inBasketSpy.getItems.and.returnValue(of(mockPage([])));
    inBasketSpy.getSummary.and.returnValue(throwError(() => new Error('counts offline')));
    fixture.detectChanges();
    expect(component.loadError()).toBeFalse();
    expect(component.summaryError()).toBeTrue();
    expect(component.lastUpdated()).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('.empty-state')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.summary-error').textContent).toContain(
      'inBasket.summaryLoadFailed',
    );
    // QA OFF-04 (round 2): counts that could not be read are not zeros.
    const counts = [...fixture.nativeElement.querySelectorAll('.tab-count:not([data-testid])')].map(
      (n: Element) => n.textContent?.trim(),
    );
    expect(counts.length).toBe(5);
    expect(counts.every((c) => c === '—')).toBeTrue();
    inBasketSpy.getSummary.and.returnValue(of(mockSummary()));
    component.refresh();
    fixture.detectChanges();
    expect(component.summaryError()).toBeFalse();
    expect(fixture.nativeElement.querySelector('.summary-error')).toBeNull();
  });

  it('keeps the inbox error when only the items call fails', () => {
    inBasketSpy.getItems.and.returnValue(throwError(() => new Error('items offline')));
    fixture.detectChanges();
    expect(component.loadError()).toBeTrue();
    expect(component.summaryError()).toBeFalse();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).not.toBeNull();
    // The urgent count is counted from the items: unknown when they could not be read.
    expect(
      fixture.nativeElement
        .querySelector('[data-testid="in-basket-critical-count"]')
        .textContent.trim(),
    ).toBe('—');
  });

  it('should filter items by type', () => {
    const items = [
      mockItem({ id: '1', itemType: 'RESULT' }),
      mockItem({ id: '2', itemType: 'ORDER' }),
      mockItem({ id: '3', itemType: 'RESULT' }),
    ];
    inBasketSpy.getItems.and.returnValue(of(mockPage(items)));
    fixture.detectChanges();

    component.setFilter('RESULT');
    expect(component.filteredItems().length).toBe(2);

    component.setFilter(null);
    expect(component.filteredItems().length).toBe(3);
  });

  it('should badge count reflect total unread', () => {
    fixture.detectChanges();
    expect(component.badgeCount()).toBe(3);
  });

  it('should mark item as read', () => {
    const updatedItem = mockItem({ status: 'READ', readAt: '2025-07-15T10:05:00' });
    inBasketSpy.markAsRead.and.returnValue(of(updatedItem));
    fixture.detectChanges();

    component.markRead(component.items()[0]);
    expect(inBasketSpy.markAsRead).toHaveBeenCalledWith('ib-1');
  });

  it('should not mark already-read item', () => {
    const readItem = mockItem({ status: 'READ' });
    inBasketSpy.getItems.and.returnValue(of(mockPage([readItem])));
    fixture.detectChanges();

    component.markRead(component.items()[0]);
    expect(inBasketSpy.markAsRead).not.toHaveBeenCalled();
  });

  it('QA D4100: the « Critique » filter shows the urgent items of every type, with the count still to acknowledge', () => {
    inBasketSpy.getItems.and.returnValue(
      of(
        mockPage([
          mockItem({ id: 'r', itemType: 'RESULT', priority: 'NORMAL' }),
          mockItem({ id: 'a', itemType: 'MESSAGE', priority: 'CRITICAL' }),
          mockItem({ id: 'b', itemType: 'TASK', priority: 'CRITICAL', status: 'ACKNOWLEDGED' }),
        ]),
      ),
    );
    fixture.detectChanges();

    const tab: HTMLButtonElement = fixture.nativeElement.querySelector(
      '[data-testid="in-basket-critical-filter"]',
    );
    expect(
      fixture.nativeElement.querySelector('[data-testid="in-basket-critical-count"]').textContent,
    ).toContain('1');
    tab.click();
    fixture.detectChanges();

    expect(component.filteredItems().map((i) => i.id)).toEqual(['a', 'b']);
    expect(tab.getAttribute('aria-pressed')).toBe('true');
  });

  it('QA D4104: a copy somebody else acknowledged says who, and has no active acknowledge button', () => {
    inBasketSpy.getItems.and.returnValue(
      of(
        mockPage([
          mockItem({
            id: 'copy',
            priority: 'CRITICAL',
            status: 'ACKNOWLEDGED',
            acknowledgedAt: '2026-11-27T06:33:00',
            acknowledgedByOther: true,
            acknowledgedByName: 'Test Infirmière A',
          }),
        ]),
      ),
    );
    fixture.detectChanges();

    const by = fixture.nativeElement.querySelector('[data-testid="in-basket-acknowledged-by"]');
    expect(by?.textContent).toContain('inBasket.acknowledgedBy');
    expect(fixture.nativeElement.querySelector('.btn-acknowledge')).toBeNull();
    expect(fixture.nativeElement.querySelector('.acknowledged-badge')).not.toBeNull();
  });

  it('QA D4101: an acknowledgement refreshes the count of urgent alerts and the patients marks', () => {
    inBasketSpy.acknowledge.and.returnValue(of(mockItem({ status: 'ACKNOWLEDGED' })));
    fixture.detectChanges();

    component.acknowledgeItem(component.items()[0]);

    expect(urgentAlerts.refreshMine).toHaveBeenCalled();
    expect(urgentAlerts.refreshMarks).toHaveBeenCalled();
  });

  it('should acknowledge item', () => {
    const ackItem = mockItem({ status: 'ACKNOWLEDGED', acknowledgedAt: '2025-07-15T10:10:00' });
    inBasketSpy.acknowledge.and.returnValue(of(ackItem));
    fixture.detectChanges();

    component.acknowledgeItem(component.items()[0]);
    expect(inBasketSpy.acknowledge).toHaveBeenCalledWith('ib-1');
  });

  it('K4: shows the server reason when an acknowledgement is refused (critical result needs its read-back)', () => {
    const toast = TestBed.inject(ToastService);
    spyOn(toast, 'error');
    const reason = 'Ceci est un résultat critique : utilisez l’action de relecture.';
    inBasketSpy.acknowledge.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 400, error: { message: reason } })),
    );
    fixture.detectChanges();

    component.acknowledgeItem(component.items()[0]);
    expect(toast.error).toHaveBeenCalledWith(reason);
  });

  it('QA Low 2026-12-16: an acknowledgement that fails without a reason reads the translation, in French', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      inBasket: { error: { acknowledge: 'Échec de l’accusé de réception' } },
    });
    translate.use('fr');
    const toast = TestBed.inject(ToastService);
    spyOn(toast, 'error');
    inBasketSpy.acknowledge.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500, error: { message: 'boom' } })),
    );
    fixture.detectChanges();

    component.acknowledgeItem(component.items()[0]);
    expect(toast.error).toHaveBeenCalledWith('Échec de l’accusé de réception');
  });

  it('QA Low 2026-12-16: a refused mark-as-read shows the server reason, not the generic text', () => {
    const toast = TestBed.inject(ToastService);
    spyOn(toast, 'error');
    const reason = 'Cet élément de la boîte de réception ne concerne pas votre compte.';
    inBasketSpy.markAsRead.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 400, error: { message: reason } })),
    );
    fixture.detectChanges();

    component.markRead(component.items()[0]);
    expect(toast.error).toHaveBeenCalledWith(reason);
  });

  it('should not acknowledge already-acknowledged item', () => {
    const ackItem = mockItem({ status: 'ACKNOWLEDGED' });
    inBasketSpy.getItems.and.returnValue(of(mockPage([ackItem])));
    fixture.detectChanges();

    component.acknowledgeItem(component.items()[0]);
    expect(inBasketSpy.acknowledge).not.toHaveBeenCalled();
  });

  it('should return correct priority class', () => {
    expect(component.priorityClass('CRITICAL')).toBe('priority-critical');
    expect(component.priorityClass('URGENT')).toBe('priority-urgent');
    expect(component.priorityClass('NORMAL')).toBe('priority-normal');
  });

  it('should return correct type icon', () => {
    expect(component.typeIcon('RESULT')).toBe('science');
    expect(component.typeIcon('ORDER')).toBe('prescriptions');
    expect(component.typeIcon('MESSAGE')).toBe('mail');
    expect(component.typeIcon('TASK')).toBe('task_alt');
    expect(component.typeIcon('UNKNOWN')).toBe('inbox');
  });

  it('formats dates in the product language by default — French, 24-hour', () => {
    localStorage.removeItem('lang');
    resetStoredLangForTests();
    expect(component.formatDate(null)).toBe('');
    const out = component.formatDate('2025-07-15T10:00:00');
    expect(out).toContain('juil.');
    // r100 (R100-1): the hospital's clock (Ouagadougou, UTC), not the PC's.
    expect(out).toContain('10:00');
    expect(out).not.toContain('AM');
  });

  it("QA D662 (D647), r100: the inbox shows the server's UTC time in the hospital's zone", () => {
    // The server sends a zone-less UTC wall time. Read raw, the browser took it for its own
    // local time; and since r96 the reader's PC zone must not matter either (R100-1).
    inBasketSpy.getItems.and.returnValue(
      of(mockPage([mockItem({ createdAt: '2026-10-23T18:03:00' })])),
    );
    fixture.detectChanges();

    const shown =
      (fixture.nativeElement as HTMLElement).querySelector('.meta-time')?.textContent ?? '';
    expect(shown).toContain('18:03');
  });

  it('follows the stored language when the user chose English', () => {
    localStorage.setItem('lang', 'en');
    resetStoredLangForTests();
    try {
      expect(component.formatDate('2025-07-15T10:00:00')).toContain('Jul');
    } finally {
      localStorage.removeItem('lang');
      resetStoredLangForTests();
    }
  });

  it('should trackById return item id', () => {
    const item = mockItem();
    expect(component.trackById(0, item)).toBe('ib-1');
  });

  it('should refresh reloads data', () => {
    fixture.detectChanges();
    inBasketSpy.getItems.calls.reset();
    inBasketSpy.getSummary.calls.reset();

    component.refresh();
    expect(inBasketSpy.getItems).toHaveBeenCalled();
    expect(inBasketSpy.getSummary).toHaveBeenCalled();
  });

  // Provisional platform rule: a closed visit's unsigned note opens the visit, where its author signs.
  it('offers the visit of a note to sign, and only for that item', () => {
    inBasketSpy.getItems.and.returnValue(
      of(
        mockPage([
          mockItem({
            id: 'sign-1',
            itemType: 'TASK',
            referenceType: 'ENCOUNTER_NOTE_SIGNATURE',
            encounterId: 'enc-42',
          }),
          mockItem({ id: 'lab-1' }),
        ]),
      ),
    );
    const router = TestBed.inject(Router);
    spyOn(router, 'navigate').and.resolveTo(true);
    fixture.detectChanges();

    const buttons = fixture.nativeElement.querySelectorAll('[data-testid="in-basket-open-visit"]');
    expect(buttons.length).toBe(1);
    (buttons[0] as HTMLButtonElement).click();
    expect(router.navigate).toHaveBeenCalledWith(['/encounters', 'enc-42']);
  });

  it("QA r129 A-01: a prescription to sign opens that patient's prescriptions, and only for that item", () => {
    inBasketSpy.getItems.and.returnValue(
      of(
        mockPage([
          mockItem({
            id: 'rx-1',
            itemType: 'TASK',
            referenceType: 'PRESCRIPTION_SIGNATURE',
            patientId: 'pat-7',
          }),
          mockItem({ id: 'lab-1' }),
        ]),
      ),
    );
    const router = TestBed.inject(Router);
    spyOn(router, 'navigate').and.resolveTo(true);
    fixture.detectChanges();

    const buttons = fixture.nativeElement.querySelectorAll(
      '[data-testid="in-basket-open-prescriptions"]',
    );
    expect(buttons.length).toBe(1);
    (buttons[0] as HTMLButtonElement).click();
    expect(router.navigate).toHaveBeenCalledWith(['/prescriptions'], {
      queryParams: { patientId: 'pat-7' },
    });
  });

  it('D4086: a chat item opens the conversation with its sender, and only that item', () => {
    inBasketSpy.getItems.and.returnValue(
      of(
        mockPage([
          mockItem({
            id: 'chat-1',
            itemType: 'MESSAGE',
            referenceType: 'CHAT_CONVERSATION',
            referenceId: 'user-7',
          }),
          mockItem({ id: 'lab-1' }),
        ]),
      ),
    );
    const router = TestBed.inject(Router);
    spyOn(router, 'navigate').and.resolveTo(true);
    fixture.detectChanges();

    const buttons = fixture.nativeElement.querySelectorAll('[data-testid="in-basket-open-chat"]');
    expect(buttons.length).toBe(1);
    (buttons[0] as HTMLButtonElement).click();
    expect(router.navigate).toHaveBeenCalledWith(['/chat'], { queryParams: { with: 'user-7' } });
  });

  it('QA D4953 (r82): an imaging request to authorise opens it; a blood bank task opens the blood bank', () => {
    inBasketSpy.getItems.and.returnValue(
      of(
        mockPage([
          mockItem({
            id: 'img-1',
            referenceType: 'IMAGING_AWAITING_PHYSICIAN',
            referenceId: 'order-7',
          }),
          mockItem({ id: 'bb-1', referenceType: 'BLOOD_UNIT_TO_RECOVER', referenceId: 'unit-3' }),
          mockItem({ id: 'bb-2', referenceType: 'BLOOD_STOCK_ALERT', referenceId: 'stock-1' }),
          mockItem({ id: 'lab-1' }),
        ]),
      ),
    );
    const router = TestBed.inject(Router);
    spyOn(router, 'navigate').and.resolveTo(true);
    fixture.detectChanges();

    const buttons = fixture.nativeElement.querySelectorAll('[data-testid="in-basket-open-work"]');
    expect(buttons.length).toBe(3);
    (buttons[0] as HTMLButtonElement).click();
    expect(router.navigate).toHaveBeenCalledWith(['/imaging'], {
      queryParams: { order: 'order-7' },
    });
    (buttons[1] as HTMLButtonElement).click();
    expect(router.navigate).toHaveBeenCalledWith(['/transfusions'], undefined);
    (buttons[2] as HTMLButtonElement).click();
    expect(router.navigate).toHaveBeenCalledWith(['/transfusions'], {
      queryParams: { tab: 'units' },
    });
  });

  it('QA R117-D-14: a signed imaging report opens from its notice, as a critical finding does', () => {
    const signed = mockItem({ referenceType: 'IMAGING_REPORT_SIGNED', referenceId: 'rep-12' });
    expect(component.workLink(signed)).toEqual({
      path: ['/imaging'],
      query: { report: 'rep-12' },
      labelKey: 'inBasket.openImagingReport',
    });
    // With no report to open there is no link.
    expect(
      component.workLink(
        mockItem({ referenceType: 'IMAGING_REPORT_SIGNED', referenceId: undefined }),
      ),
    ).toBeNull();
  });

  it('QA R117-D-03, I-08: a critical imaging finding opens its report; a handover opens the nurse station for a nurse', () => {
    const critical = mockItem({ referenceType: 'IMAGING_CRITICAL_RESULT', referenceId: 'rep-9' });
    expect(component.workLink(critical)).toEqual({
      path: ['/imaging'],
      query: { report: 'rep-9' },
      labelKey: 'inBasket.openImagingReport',
    });
    const handover = mockItem({ referenceType: 'NURSE_HANDOFF', referenceId: 'ho-1' });
    const roles = spyOn(TestBed.inject(RoleContextService), 'hasAnyActiveRoleExactly').and.callFake(
      (wanted) => wanted.includes('ROLE_NURSE'),
    );
    expect(component.workLink(handover)?.path).toEqual(['/nurse-station']);
    // The nurse station refuses a doctor: the notice is read without a dead link.
    roles.and.returnValue(false);
    expect(component.workLink(handover)).toBeNull();
  });

  it('a birth waiting for registration opens the desk tab that completes it, for who registers patients', () => {
    inBasketSpy.getItems.and.returnValue(
      of(
        mockPage([
          mockItem({
            id: 'nb-1',
            referenceType: 'NEWBORN_REGISTRATION',
            referenceId: 'delivery-1',
          }),
        ]),
      ),
    );
    const registers = spyOn(
      TestBed.inject(RoleContextService),
      'hasAnyActiveRoleExactly',
    ).and.callFake((roles) => roles.includes('ROLE_RECEPTIONIST'));
    const router = TestBed.inject(Router);
    spyOn(router, 'navigate').and.resolveTo(true);
    fixture.detectChanges();

    const button = fixture.nativeElement.querySelector('[data-testid="in-basket-open-work"]');
    expect(button.textContent).toContain('inBasket.openNewbornRegistration');
    button.click();
    expect(router.navigate).toHaveBeenCalledWith(['/reception'], {
      queryParams: { tab: 'newborns' },
    });
    registers.and.returnValue(false);
    expect(component.workLink(component.items()[0])).toBeNull();
  });

  it('r100 (R100-1): an alert time reads in the hospital zone whatever the browser zone is', () => {
    const before = displayTimeZone();
    try {
      displayTimeZone.set('Africa/Ouagadougou');
      expect(component.formatDate('2026-12-14T01:15:00')).toContain('01:15');
      expect(component.formatDate(hospitalNow().toISOString())).toMatch(/\d{2}:\d{2}/);
      displayTimeZone.set('America/New_York');
      expect(component.formatDate('2026-12-14T01:15:00')).toContain('20:15');
    } finally {
      displayTimeZone.set(before);
    }
  });

  it('QA D4161 (r82): an item date names the year, like every lane screen', () => {
    expect(component.formatDate('2026-11-27T05:34:00')).toContain('2026');
  });

  it('D3866 (r77/r81): every action of an item is a house button, never a bare browser one', () => {
    inBasketSpy.getItems.and.returnValue(
      of(
        mockPage([
          mockItem({
            id: 'note',
            itemType: 'TASK',
            priority: 'NORMAL',
            title: 'Note à signer : Salimata B77',
            referenceType: 'ENCOUNTER_NOTE_SIGNATURE',
            encounterId: 'enc-1',
          }),
          mockItem({
            id: 'platform',
            itemType: 'TASK',
            priority: 'NORMAL',
            referenceType: 'INTEGRATION_FAILING',
          }),
        ]),
      ),
    );
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const actions = Array.from(host.querySelectorAll<HTMLButtonElement>('.item-actions button'));
    // The note's « open the visit », the platform link and both acknowledge buttons.
    expect(actions.length).toBe(4);
    for (const button of actions) {
      const house = ['btn-primary', 'btn-secondary', 'btn-danger', 'btn-acknowledge'].some((c) =>
        button.classList.contains(c),
      );
      expect(house)
        .withContext(button.textContent?.trim() ?? '')
        .toBeTrue();
    }
  });
});
