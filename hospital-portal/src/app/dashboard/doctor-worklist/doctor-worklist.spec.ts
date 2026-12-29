import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { provideRouter } from '@angular/router';
import { DoctorWorklistComponent } from './doctor-worklist';
import { DoctorWorklistItem } from '../../services/dashboard.service';
import { ComponentRef } from '@angular/core';
import { clearTypeThenLeaveEmpty } from '../../testing/day-picker-clear';
import { crossMidnight } from '../../testing/local-day-clock';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function makeItem(overrides: Partial<DoctorWorklistItem> = {}): DoctorWorklistItem {
  return {
    patientId: 'p1',
    encounterId: 'e1',
    patientName: 'John Doe',
    mrn: 'MRN001',
    age: 30,
    sex: 'M',
    urgency: 'ROUTINE',
    encounterStatus: 'CHECKED_IN',
    updatedAt: '2026-04-14T10:00:00',
    ...overrides,
  };
}

describe('DoctorWorklistComponent', () => {
  let fixture: ComponentFixture<DoctorWorklistComponent>;
  let component: DoctorWorklistComponent;
  let componentRef: ComponentRef<DoctorWorklistComponent>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DoctorWorklistComponent, TranslateTestingModule.forRoot()],
      providers: [provideRouter([])],
    }).compileComponents();

    fixture = TestBed.createComponent(DoctorWorklistComponent);
    component = fixture.componentInstance;
    componentRef = fixture.componentRef;
  });

  it('r101 review: a worklist opened just after midnight, the clock built before it, filters on the new day', () => {
    fixture.detectChanges();
    jasmine.clock().install();
    try {
      const tomorrow = crossMidnight();
      const late = TestBed.createComponent(DoctorWorklistComponent);
      late.detectChanges();
      expect(late.componentInstance.dateFilter()).toBe(tomorrow);
      expect(late.componentInstance.hasActiveFilters()).toBeFalse();
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('a worklist that could not be read says so and asks again; it is never « no patients » (Rex F5 on #1940)', () => {
    const el = fixture.nativeElement as HTMLElement;
    let asked = 0;
    component.readAgain.subscribe(() => asked++);
    fixture.detectChanges();
    expect(el.querySelector('.wl-empty')).not.toBeNull();
    expect(el.querySelector('[data-testid="worklist-unread"]')).toBeNull();

    componentRef.setInput('unavailable', true);
    fixture.detectChanges();
    // No « 0 » beside the title for a list that was not read.
    expect(el.querySelector('.count-badge')).toBeNull();
    expect(el.querySelector('.wl-empty')).toBeNull();
    const notice = el.querySelector('[data-testid="worklist-unread"]');
    expect(notice?.textContent).toContain('COMMON.LIST_LOAD_FAILED');
    notice?.querySelector('button')?.click();
    expect(asked).toBe(1);

    // Over the rows of the last answer: they stay, under the word that they may be out of date.
    componentRef.setInput('items', [
      { encounterId: 'e1', patientId: 'p1', patientName: 'Awa', encounterStatus: 'ARRIVED' },
    ]);
    fixture.detectChanges();
    expect(el.querySelectorAll('.wl-row').length).toBe(1);
    expect(el.querySelector('[data-testid="worklist-unread"]')?.textContent).toContain(
      'COMMON.LIST_STALE',
    );
  });

  it('review of #1687: re-created by a dashboard refresh, it opens on the day the page reads, not today', async () => {
    const asked: string[] = [];
    component.dateChanged.subscribe((date) => asked.push(date));
    componentRef.setInput('shownDay', '2026-01-10');
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      'input[data-date-field]',
    )!;
    expect(component.dateFilter()).toBe('2026-01-10');
    expect(input.value).toBe('10/01/2026');
    // The page already reads that day: nothing more is asked for.
    expect(asked).toEqual([]);
  });

  it('review of #1687: with no day given by the page, it opens on today', () => {
    fixture.detectChanges();
    expect(component.dateFilter()).toBe(component.today);
  });

  it('QA R101-18: emptying the day then typing another asks for the worklist once, never without a date', async () => {
    const asked: string[] = [];
    component.dateChanged.subscribe((date) => asked.push(date));
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      'input[data-date-field]',
    )!;
    const day = await clearTypeThenLeaveEmpty(fixture, input, () => asked.length);
    expect(asked).toEqual([day, component.today]);
  });

  describe('Tab Filters', () => {
    const items: DoctorWorklistItem[] = [
      makeItem({ encounterStatus: 'CHECKED_IN', patientId: 'p1' }),
      makeItem({ encounterStatus: 'TRIAGE', patientId: 'p2' }),
      makeItem({ encounterStatus: 'WAITING', patientId: 'p3', encounterId: 'e3' }),
      makeItem({ encounterStatus: 'IN_PROGRESS', patientId: 'p4' }),
      makeItem({ encounterStatus: 'CONSULTATION', patientId: 'p5' }),
      makeItem({ encounterStatus: 'COMPLETED', patientId: 'p6' }),
      makeItem({ encounterStatus: 'SCHEDULED', patientId: 'p7' }),
    ];

    beforeEach(() => {
      componentRef.setInput('items', items);
      fixture.detectChanges();
    });

    it('ALL tab should show all items', () => {
      component.setTab('ALL');
      expect(component.filteredItems().length).toBe(7);
    });

    it('WAITING tab should include CHECKED_IN, TRIAGE, WAITING, SCHEDULED', () => {
      component.setTab('WAITING');
      const statuses = component.filteredItems().map((i) => i.encounterStatus);
      expect(statuses).toContain('CHECKED_IN');
      expect(statuses).toContain('TRIAGE');
      expect(statuses).toContain('WAITING');
      expect(statuses).toContain('SCHEDULED');
      expect(statuses).not.toContain('IN_PROGRESS');
      expect(statuses).not.toContain('COMPLETED');
    });

    it('IN_PROGRESS tab should only include IN_PROGRESS', () => {
      component.setTab('IN_PROGRESS');
      expect(component.filteredItems().length).toBe(1);
      expect(component.filteredItems()[0].encounterStatus).toBe('IN_PROGRESS');
    });

    it('CONSULTS tab should only include CONSULTATION', () => {
      component.setTab('CONSULTS');
      expect(component.filteredItems().length).toBe(1);
      expect(component.filteredItems()[0].encounterStatus).toBe('CONSULTATION');
    });

    it('COMPLETED tab should only include COMPLETED', () => {
      component.setTab('COMPLETED');
      expect(component.filteredItems().length).toBe(1);
      expect(component.filteredItems()[0].encounterStatus).toBe('COMPLETED');
    });

    it('names every filter control and nests no control inside another (D120)', () => {
      const el: HTMLElement = fixture.nativeElement;
      for (const ctl of Array.from(el.querySelectorAll('.wl-filters input, .wl-filters select'))) {
        expect(ctl.getAttribute('aria-label')).withContext(ctl.outerHTML).toBeTruthy();
      }
      expect(el.querySelectorAll('[role="button"]').length).toBe(0);
      for (const row of Array.from(el.querySelectorAll('.wl-row'))) {
        expect(row.hasAttribute('tabindex')).toBeFalse();
        for (const ctl of Array.from(row.querySelectorAll('a, button'))) {
          expect(ctl.querySelector('a, button')).toBeNull();
          if (!ctl.classList.contains('wl-select')) {
            expect(ctl.getAttribute('aria-label')).withContext(ctl.outerHTML).toBeTruthy();
          }
        }
      }
    });

    it('selects the patient from the row button', () => {
      const spy = spyOn(component, 'selectPatient');
      const el: HTMLElement = fixture.nativeElement;
      (el.querySelector('.wl-select') as HTMLButtonElement).click();
      expect(spy).toHaveBeenCalledWith('p1');
    });

    it('tab counts should be correct', () => {
      const counts = component.tabCounts();
      expect(counts['ALL']).toBe(7);
      expect(counts['WAITING']).toBe(4);
      expect(counts['IN_PROGRESS']).toBe(1);
      expect(counts['CONSULTS']).toBe(1);
      expect(counts['COMPLETED']).toBe(1);
    });
  });

  describe('Status Labels', () => {
    // With TranslateTestingModule.forRoot() and no loader, instant() returns the key
    // string, which is exactly what we want to assert here — the mapping from
    // domain status to translation key is what this test owns.
    it('should map CHECKED_IN to its translation key', () => {
      expect(component.getStatusLabel('CHECKED_IN')).toBe('DASHBOARD.WL_STATUS.CHECKED_IN');
    });
    it('should map TRIAGE to its translation key', () => {
      expect(component.getStatusLabel('TRIAGE')).toBe('DASHBOARD.WL_STATUS.TRIAGE');
    });
    it('should map WAITING to its translation key', () => {
      expect(component.getStatusLabel('WAITING')).toBe('DASHBOARD.WL_STATUS.WAITING');
    });
    it('should return raw value for unknown status', () => {
      expect(component.getStatusLabel('UNKNOWN')).toBe('UNKNOWN');
    });
  });

  describe('Start Encounter', () => {
    it('should emit encounterStarted when requestStartEncounter is called', () => {
      const spy = spyOn(component.encounterStarted, 'emit');
      component.requestStartEncounter('enc-123');
      expect(spy).toHaveBeenCalledWith('enc-123');
    });

    it('QA r118 (M-4): offers the start from arrival on, triaged or not, and never once the patient is seen', () => {
      expect(component.canStart('CHECKED_IN')).toBeTrue();
      expect(component.canStart('TRIAGE')).toBeTrue();
      expect(component.canStart('WAITING')).toBeTrue();
      expect(component.canStart('IN_PROGRESS')).toBeFalse();
      expect(component.canStart('SCHEDULED')).toBeFalse();
      expect(component.canStart('COMPLETED')).toBeFalse();
    });

    it('QA r118 (M-4), rendered: the Start button is on the row of an arrived, a triaged-in and a waiting patient only, and its click asks before an untriaged start', async () => {
      componentRef.setInput('items', [
        makeItem({ encounterId: 'e-arrived', patientName: 'A', encounterStatus: 'CHECKED_IN' }),
        makeItem({ encounterId: 'e-triage', patientName: 'B', encounterStatus: 'TRIAGE' }),
        makeItem({ encounterId: 'e-waiting', patientName: 'C', encounterStatus: 'WAITING' }),
        makeItem({ encounterId: 'e-seen', patientName: 'D', encounterStatus: 'IN_PROGRESS' }),
        makeItem({ encounterId: 'e-done', patientName: 'E', encounterStatus: 'COMPLETED' }),
      ]);
      fixture.detectChanges();
      const buttons = (): HTMLButtonElement[] =>
        Array.from(
          (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLButtonElement>(
            '[data-testid="worklist-start"]',
          ),
        );
      // Before the fix the template offered it on WAITING only: one button.
      expect(buttons().length).toBe(3);

      const emitted = spyOn(component.encounterStarted, 'emit');
      const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
      buttons()[0].click();
      expect(ask).toHaveBeenCalledTimes(1);
      expect(emitted).not.toHaveBeenCalled();
      await Promise.resolve();
      await Promise.resolve();
      expect(emitted).toHaveBeenCalledOnceWith('e-arrived');

      // A triaged patient starts at once, with no question.
      buttons()[2].click();
      expect(emitted).toHaveBeenCalledWith('e-waiting');
      expect(ask).toHaveBeenCalledTimes(1);
    });

    it('QA r118 (M-4): a start that skips the triage is emitted only once the doctor confirms', async () => {
      const emitted = spyOn(component.encounterStarted, 'emit');
      const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);

      component.requestStartEncounter('enc-1', 'CHECKED_IN');
      expect(emitted).not.toHaveBeenCalled();
      await Promise.resolve();
      await Promise.resolve();
      expect(emitted).toHaveBeenCalledOnceWith('enc-1');

      component.requestStartEncounter('enc-2', 'WAITING');
      expect(emitted).toHaveBeenCalledWith('enc-2');
      expect(ask).toHaveBeenCalledTimes(1);
    });
  });
});
