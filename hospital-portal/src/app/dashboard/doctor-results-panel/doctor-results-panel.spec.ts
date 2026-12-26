import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';

import {
  DoctorResultsPanelComponent,
  awaitsReview,
  criticalAwaitingReview,
} from './doctor-results-panel';
import { DoctorResultQueueItem } from '../../services/dashboard.service';
import { DEFAULT_HOSPITAL_TIME_ZONE, displayTimeZone } from '../../shared/hospital-clock';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * `DashboardService.getResultReviewQueue` no longer turns a failure into an
 * empty array, because a 403 or an outage drawn as "all results reviewed" is
 * how a released result reaches nobody. This panel is the copy of that queue
 * most physicians actually look at, so it needs the explicit state too.
 */
describe('DoctorResultsPanelComponent', () => {
  let fixture: ComponentFixture<DoctorResultsPanelComponent>;

  function item(): DoctorResultQueueItem {
    return {
      id: 'r-1',
      patientName: 'Awa Traoré',
      patientId: 'p-1',
      testName: 'Hémoglobine',
      resultValue: '9.2 g/dL',
      abnormalFlag: 'CRITICAL',
      resultedAt: '2026-09-20T09:30:00Z',
    };
  }

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DoctorResultsPanelComponent, TranslateTestingModule.forRoot()],
      providers: [provideRouter([])],
    }).compileComponents();

    fixture = TestBed.createComponent(DoctorResultsPanelComponent);
  });

  it('QA D6001: lists and counts only what still awaits review, by the rule the critical tile counts with', () => {
    const rows: DoctorResultQueueItem[] = [
      { ...item(), id: 'c1' },
      { ...item(), id: 'c2' },
      { ...item(), id: 'c3', acknowledged: true },
      { ...item(), id: 'a1', abnormalFlag: 'ABNORMAL' },
      { ...item(), id: 'n1', abnormalFlag: 'NORMAL', acknowledged: true },
    ];
    fixture.componentRef.setInput('results', rows);
    fixture.detectChanges();
    const component = fixture.componentInstance;

    expect(component.criticalResults().map((r) => r.id)).toEqual(['c1', 'c2']);
    expect(rows.filter(criticalAwaitingReview).map((r) => r.id)).toEqual(['c1', 'c2']);
    expect(component.toReview().map((r) => r.id)).toEqual(['c1', 'c2', 'a1']);
    expect(rows.filter(awaitsReview).length).toBe(3);
    expect(fixture.nativeElement.querySelector('.count-badge').textContent.trim()).toBe('3');
    expect(component.normalResults().length).toBe(0);
  });

  it('QA D6001: a result paged as critical that the queue grades ABNORMAL is listed and counted as critical', () => {
    const rows: DoctorResultQueueItem[] = [
      { ...item(), id: 'p1', abnormalFlag: 'ABNORMAL', readBackRequired: true },
      { ...item(), id: 'a1', abnormalFlag: 'ABNORMAL' },
    ];
    fixture.componentRef.setInput('results', rows);
    fixture.detectChanges();
    const component = fixture.componentInstance;

    expect(component.criticalResults().map((r) => r.id)).toEqual(['p1']);
    expect(rows.filter(criticalAwaitingReview).map((r) => r.id)).toEqual(['p1']);
    expect(component.abnormalResults().map((r) => r.id)).toEqual(['a1']);
  });

  it('QA D6001: a queue of acknowledged rows only is all reviewed', () => {
    fixture.componentRef.setInput('results', [{ ...item(), acknowledged: true }]);
    fixture.componentRef.setInput('loadError', false);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.rp-empty')).not.toBeNull();
  });

  it('QA D731 sibling: reads the zone-less server time as UTC', () => {
    const component = fixture.componentInstance;
    expect(component.formatDate('2026-10-24T04:39:00')).toBe(
      component.formatDate('2026-10-24T04:39:00Z'),
    );
  });

  it('QA Low 2026-12-16: a time reads « 02:04 » in French, with its leading zero', () => {
    displayTimeZone.set('UTC');
    try {
      const translate = TestBed.inject(TranslateService);
      const component = fixture.componentInstance;
      translate.use('fr');
      expect(component.formatDate('2026-10-24T02:04:00')).toBe('02:04');
      translate.use('es');
      expect(component.formatDate('2026-10-24T02:04:00')).toBe('02:04');
      translate.use('en');
      expect(component.formatDate('2026-10-24T02:04:00')).toBe('2:04 AM');
    } finally {
      displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE);
    }
  });

  it('QA Low 2026-12-16: the patient name is shown whole, wrapped, not cut with an ellipsis', () => {
    const long = {
      ...item(),
      patientName: 'Test Patientlongname-Composite Exemple Deuxième Prénom',
    };
    fixture.componentRef.setInput('results', [long]);
    fixture.detectChanges();
    const name = fixture.nativeElement.querySelector('.rp-patient-name') as HTMLElement;
    expect(name.textContent?.trim()).toBe(long.patientName);
    const style = getComputedStyle(name);
    expect(style.textOverflow).not.toBe('ellipsis');
    expect(style.whiteSpace).not.toBe('nowrap');
  });

  it('renders the empty state when the queue is genuinely empty', () => {
    fixture.componentRef.setInput('results', []);
    fixture.componentRef.setInput('loadError', false);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.rp-empty')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.rp-error')).toBeNull();
  });

  it('renders an error state instead of "all reviewed" when the read failed', () => {
    fixture.componentRef.setInput('results', []);
    fixture.componentRef.setInput('loadError', true);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.rp-error')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.rp-empty')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('DASHBOARD.RESULTS_LOAD_ERROR');
    expect(fixture.nativeElement.textContent).not.toContain('DASHBOARD.ALL_RESULTS_REVIEWED');
  });

  it('asks the host to re-read from the error state', () => {
    fixture.componentRef.setInput('results', []);
    fixture.componentRef.setInput('loadError', true);
    fixture.detectChanges();

    const emitted = jasmine.createSpy('reloadRequested');
    fixture.componentInstance.reloadRequested.subscribe(emitted);
    (fixture.nativeElement.querySelector('.rp-retry') as HTMLButtonElement).click();

    expect(emitted).toHaveBeenCalled();
  });

  it('shows a spinner rather than "all reviewed" while a read is in flight', () => {
    // Retry clears the error while `results` is still empty, so without this
    // the panel flipped to the green empty card for the whole request window.
    fixture.componentRef.setInput('results', []);
    fixture.componentRef.setInput('loadError', false);
    fixture.componentRef.setInput('loading', true);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.rp-loading')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.rp-empty')).toBeNull();
    expect(fixture.nativeElement.querySelector('.rp-error')).toBeNull();
  });

  it('never lets an unrecognised grade fall out of every section', () => {
    // Three exact matches meant such a row counted towards the header badge
    // while every section stayed empty — a count above nothing at all. It is
    // bucketed with ABNORMAL, never with NORMAL: a grade the panel cannot
    // read must not be shown to the ordering physician as normal.
    fixture.componentRef.setInput('results', [{ ...item(), abnormalFlag: 'INDETERMINATE' }]);
    fixture.componentRef.setInput('loadError', false);
    fixture.detectChanges();

    const component = fixture.componentInstance;
    expect(component.criticalResults().length).toBe(0);
    expect(component.normalResults().length).toBe(0);
    expect(component.abnormalResults().length).toBe(1);
    expect(fixture.nativeElement.textContent).toContain('Hémoglobine');
  });

  it('keeps the rows and states the failure when a refresh over them fails', () => {
    fixture.componentRef.setInput('results', [item()]);
    fixture.componentRef.setInput('loadError', true);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.rp-error')).toBeNull();
    expect(fixture.nativeElement.querySelector('.rp-stale')).not.toBeNull();
    expect(fixture.nativeElement.textContent).toContain('Hémoglobine');
  });

  it('offers read-back, not a dismiss, on a critical row', () => {
    // LabResultServiceImpl.acknowledgeResult refuses a critical result that
    // was notified and not read back, and every critical result is notified
    // at creation — so a plain ✓ there is a guaranteed 400.
    fixture.componentRef.setInput('results', [item()]);
    fixture.componentRef.setInput('loadError', false);
    fixture.detectChanges();

    const section = fixture.nativeElement.querySelector('.rp-critical');
    expect(section).not.toBeNull();
    expect(section.querySelector('.rp-ack-btn')).toBeNull();
    // /lab-results, NOT /lab: the read-back ceremony lives in
    // LabResultsComponent; /lab is the orders bench and has no such control.
    expect(section.querySelector('a[href="/lab-results"]')).not.toBeNull();
  });

  it('disables the dismiss while its acknowledgement is in flight', () => {
    fixture.componentRef.setInput('results', [{ ...item(), abnormalFlag: 'ABNORMAL' }]);
    fixture.componentRef.setInput('loadError', false);
    fixture.componentRef.setInput('acknowledging', ['r-1']);
    fixture.detectChanges();

    const button = fixture.nativeElement.querySelector('.rp-ack-btn') as HTMLButtonElement;
    expect(button).not.toBeNull();
    expect(button.disabled).toBeTrue();
  });

  it('renders the rows when there is no error', () => {
    fixture.componentRef.setInput('results', [item()]);
    fixture.componentRef.setInput('loadError', false);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.rp-error')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('Hémoglobine');
  });
  /*
   * ── Scope (PR #742) ──
   * The queue is filtered to the hospital the caller is acting in and the
   * endpoint answers 404 when none resolves, so an unscoped caller never had
   * a queue read at all. The green "all results reviewed" card over that is a
   * false all-clear on a worklist that exists to stop a critical result
   * reaching nobody.
   */

  it('renders the scope hint, not "all reviewed", when no hospital is in scope', () => {
    fixture.componentRef.setInput('results', []);
    fixture.componentRef.setInput('loadError', false);
    fixture.componentRef.setInput('scoped', false);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="scope-hint"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.rp-empty')).toBeNull();
    expect(fixture.nativeElement.querySelector('.rp-error')).toBeNull();
    expect(fixture.nativeElement.textContent).not.toContain('DASHBOARD.ALL_RESULTS_REVIEWED');
  });

  it('prefers the scope hint over the error card, because the read never went out', () => {
    fixture.componentRef.setInput('results', []);
    fixture.componentRef.setInput('loadError', true);
    fixture.componentRef.setInput('scoped', false);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="scope-hint"]')).not.toBeNull();
    expect(fixture.nativeElement.textContent).not.toContain('DASHBOARD.RESULTS_LOAD_ERROR');
  });

  it('draws the rows normally once a hospital is in scope', () => {
    fixture.componentRef.setInput('results', [item()]);
    fixture.componentRef.setInput('scoped', true);
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="scope-hint"]')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('Hémoglobine');
  });
});
