import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { DoctorWorklistComponent } from './doctor-worklist';
import { DoctorWorklistItem } from '../../services/dashboard.service';
import { ComponentRef } from '@angular/core';
import { clearTypeThenLeaveEmpty } from '../../testing/day-picker-clear';
import { crossMidnight } from '../../testing/local-day-clock';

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
import { LocalDayService } from '../../shared/local-day.service';

describe('DoctorWorklistComponent', () => {
  let fixture: ComponentFixture<DoctorWorklistComponent>;
  let component: DoctorWorklistComponent;
  let componentRef: ComponentRef<DoctorWorklistComponent>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DoctorWorklistComponent, TranslateModule.forRoot()],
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

  it('review of #1687: a failed read says so with a retry, never "no patients"; the retry asks for the day shown', () => {
    const asked: string[] = [];
    component.dateChanged.subscribe((date) => asked.push(date));
    componentRef.setInput('failed', true);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const failed = el.querySelector('[data-testid="worklist-load-failed"]');
    expect(failed).not.toBeNull();
    expect(el.querySelector('.wl-empty:not([data-testid])')).toBeNull();
    failed!.querySelector<HTMLButtonElement>('button')!.click();
    expect(asked).toEqual([component.dateFilter()]);
  });

  it('review of #1687: the midnight move is told as followed, not as a pick', () => {
    jasmine.clock().install();
    try {
      fixture.detectChanges();
      const followed: string[] = [];
      const picked: string[] = [];
      component.dayFollowed.subscribe((d) => followed.push(d));
      component.dateChanged.subscribe((d) => picked.push(d));
      const tomorrow = crossMidnight();
      TestBed.inject(LocalDayService).refresh();
      // The application renders (the page is told once it shows the new day).
      TestBed.tick();
      expect(followed).toEqual([tomorrow]);
      expect(picked).toEqual([]);
    } finally {
      jasmine.clock().uninstall();
    }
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
    // With TranslateModule.forRoot() and no loader, instant() returns the key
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
  });
});
