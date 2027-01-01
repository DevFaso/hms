import { provideRouter } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import { ReassignPanelComponent } from './reassign-panel.component';
import { AppointmentToReassign, AppointmentService } from '../../services/appointment.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** QA r111 P3-01: reception works through the visits of a deactivated practitioner, none cancelled. */
describe('ReassignPanelComponent (QA r111 P3-01)', () => {
  function render(toReassign: jasmine.Spy) {
    TestBed.configureTestingModule({
      imports: [ReassignPanelComponent, TranslateTestingModule.forRoot()],
      providers: [provideRouter([]), { provide: AppointmentService, useValue: { toReassign } }],
    });
    const fixture = TestBed.createComponent(ReassignPanelComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('lists each visit to reassign with a link to its appointment page', () => {
    const row = {
      id: 'appt-1',
      appointmentDate: '2026-12-20',
      startTime: '09:00:00',
      patientName: 'Rappel FICTIF',
      staffName: 'Essai FICTIF',
      departmentName: 'Consultation FICTIF',
      status: 'SCHEDULED',
      needsReassignment: true,
    } as unknown as AppointmentToReassign;
    const toReassign = jasmine
      .createSpy('toReassign')
      .and.returnValue(of({ content: [row], totalElements: 1 }));
    const root = render(toReassign);
    expect(toReassign).toHaveBeenCalledWith(0, 25);
    expect(root.querySelector('[data-test="reassign-pager"]')).toBeNull();
    expect(root.querySelectorAll('[data-test="reassign-row"]').length).toBe(1);
    expect(root.querySelector('[data-test="reassign-open"]')?.getAttribute('href')).toBe(
      '/appointments/appt-1',
    );
  });

  it('pages through a list longer than one page, so no visit is out of reach', () => {
    const rowOn = (page: number) =>
      ({
        id: `appt-${page}`,
        appointmentDate: '2026-12-20',
        status: 'SCHEDULED',
      }) as unknown as AppointmentToReassign;
    const toReassign = jasmine
      .createSpy('toReassign')
      .and.callFake((page: number) => of({ content: [rowOn(page)], totalElements: 60 }));
    TestBed.configureTestingModule({
      imports: [ReassignPanelComponent, TranslateTestingModule.forRoot()],
      providers: [provideRouter([]), { provide: AppointmentService, useValue: { toReassign } }],
    });
    const fixture = TestBed.createComponent(ReassignPanelComponent);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;

    expect(root.querySelector('[data-test="reassign-page"]')?.textContent).toContain('1 / 3');
    expect((root.querySelector('[data-test="reassign-prev"]') as HTMLButtonElement).disabled).toBe(
      true,
    );

    (root.querySelector('[data-test="reassign-next"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(toReassign).toHaveBeenCalledWith(1, 25);
    expect(root.querySelector('[data-test="reassign-open"]')?.getAttribute('href')).toBe(
      '/appointments/appt-1',
    );

    (root.querySelector('[data-test="reassign-next"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(toReassign).toHaveBeenCalledWith(2, 25);
    expect((root.querySelector('[data-test="reassign-next"]') as HTMLButtonElement).disabled).toBe(
      true,
    );
  });

  it('QA r112 R112-04: tells the desk its total each time it reads the list', () => {
    const toReassign = jasmine
      .createSpy('toReassign')
      .and.returnValue(of({ content: [], totalElements: 0 }));
    TestBed.configureTestingModule({
      imports: [ReassignPanelComponent, TranslateTestingModule.forRoot()],
      providers: [provideRouter([]), { provide: AppointmentService, useValue: { toReassign } }],
    });
    const fixture = TestBed.createComponent(ReassignPanelComponent);
    const totals: number[] = [];
    fixture.componentInstance.totalChange.subscribe((t) => totals.push(t));
    fixture.detectChanges();
    expect(totals).toEqual([0]);
  });

  it('says so when nothing is left to reassign', () => {
    const root = render(
      jasmine.createSpy('toReassign').and.returnValue(of({ content: [], totalElements: 0 })),
    );
    expect(root.querySelector('[data-test="reassign-empty"]')).not.toBeNull();
  });

  it('shows the failure instead of an empty list', () => {
    const root = render(
      jasmine.createSpy('toReassign').and.returnValue(throwError(() => new Error('down'))),
    );
    expect(root.querySelector('[data-test="reassign-empty"]')).toBeNull();
    expect(root.querySelector('[role="alert"]')).not.toBeNull();
  });
});
