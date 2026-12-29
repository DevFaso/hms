import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { DoctorPatientFlowComponent } from './doctor-patient-flow';
import { PatientFlowItem } from '../../services/dashboard.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('DoctorPatientFlowComponent — card source label (QA D994)', () => {
  let component: DoctorPatientFlowComponent;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DoctorPatientFlowComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    component = TestBed.createComponent(DoctorPatientFlowComponent).componentInstance;
  });

  const card = (over: Partial<PatientFlowItem>): PatientFlowItem =>
    ({
      patientId: 'p',
      patientName: 'X',
      elapsedMinutes: 0,
      urgency: 'ROUTINE',
      state: 'ARRIVED',
      flowSource: 'ENCOUNTER',
      ...over,
    }) as PatientFlowItem;

  it('labels an urgences visit Emergency, not Outpatient', () => {
    expect(component.getSourceLabel(card({ encounterType: 'EMERGENCY' }))).toBe(
      'DASHBOARD.PATIENT_FLOW_EMERGENCY',
    );
  });

  it('labels a consultation as a consultation', () => {
    expect(component.getSourceLabel(card({ encounterType: 'CONSULTATION' }))).toBe(
      'PORTAL.ENUM.ENCOUNTER_TYPE.CONSULTATION',
    );
  });

  it('labels admissions and inpatient visits Inpatient, the rest Outpatient', () => {
    expect(component.getSourceLabel(card({ flowSource: 'ADMISSION' }))).toBe(
      'DASHBOARD.PATIENT_FLOW_INPATIENT',
    );
    expect(component.getSourceLabel(card({ encounterType: 'INPATIENT' }))).toBe(
      'DASHBOARD.PATIENT_FLOW_INPATIENT',
    );
    expect(component.getSourceLabel(card({ encounterType: 'OUTPATIENT' }))).toBe(
      'DASHBOARD.PATIENT_FLOW_OUTPATIENT',
    );
  });
});

describe('DoctorPatientFlowComponent — empty columns (QA D2267)', () => {
  it('shows the stage name of an empty column on screen, not only in a tooltip', async () => {
    await TestBed.configureTestingModule({
      imports: [DoctorPatientFlowComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    const fixture = TestBed.createComponent(DoctorPatientFlowComponent);
    document.body.appendChild(fixture.nativeElement as HTMLElement);
    fixture.componentRef.setInput('flowData', {});
    fixture.detectChanges();
    const labels = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLElement>(
        '.flow-col-empty .flow-col-label',
      ),
    );
    expect(labels.length).toBeGreaterThan(0);
    for (const label of labels) {
      expect(getComputedStyle(label).position).not.toBe('absolute');
      expect(label.getBoundingClientRect().width).toBeGreaterThan(1);
    }
    (fixture.nativeElement as HTMLElement).remove();
  });
});

describe('r94 completed patient flow', () => {
  it('keeps completed cards visible without a running waiting-time alert', async () => {
    await TestBed.configureTestingModule({
      imports: [DoctorPatientFlowComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    const fixture = TestBed.createComponent(DoctorPatientFlowComponent);
    const item = {
      patientId: 'p',
      patientName: 'Démo',
      elapsedMinutes: 16000,
      urgency: 'ROUTINE',
      state: 'COMPLETED',
      flowSource: 'ENCOUNTER',
    };
    fixture.componentRef.setInput('flowData', {
      COMPLETED: [item],
      ARRIVED: [{ ...item, patientId: 'q', state: 'ARRIVED' }],
    });
    fixture.detectChanges();
    const cards = fixture.nativeElement.querySelectorAll('.flow-card');
    expect(cards.length).toBe(2);
    const complete = Array.from(cards as NodeListOf<HTMLElement>).find(
      (el) => el.textContent?.includes('Démo') && !el.querySelector('.flow-elapsed'),
    );
    expect(complete).toBeDefined();
    expect(fixture.nativeElement.querySelectorAll('.flow-elapsed').length).toBe(1);
  });
});

describe('flow card recorded starts', () => {
  it('distinguishes repeated patients without deduplicating visits or inventing dates', async () => {
    await TestBed.configureTestingModule({
      imports: [DoctorPatientFlowComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    const fixture = TestBed.createComponent(DoctorPatientFlowComponent);
    const card: PatientFlowItem = {
      patientId: 'p',
      patientName: 'Patient Test',
      elapsedMinutes: 10,
      urgency: 'ROUTINE',
      state: 'ARRIVED',
      flowSource: 'ENCOUNTER',
      encounterType: 'OUTPATIENT',
    };
    fixture.componentRef.setInput('flowData', {
      ARRIVED: [
        { ...card, encounterId: 'e1', startedAt: '2026-12-06T08:00:00Z' },
        { ...card, encounterId: 'e2', startedAt: '2026-12-05T10:00:00Z' },
        { ...card, encounterId: 'e3' },
      ],
    });
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('.flow-card').length).toBe(3);
    const dates = Array.from(
      el.querySelectorAll('[data-testid="flow-start"]'),
      (x) => x.textContent,
    );
    expect(dates.length).toBe(2);
    expect(dates[0]).not.toEqual(dates[1]);
  });
});

describe('DoctorPatientFlowComponent: a board that could not be read (Rex F5 on #1940)', () => {
  it('says so and shows no count of zero; a board that was read shows its count', async () => {
    await TestBed.configureTestingModule({
      imports: [DoctorPatientFlowComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    const fixture = TestBed.createComponent(DoctorPatientFlowComponent);
    const el = fixture.nativeElement as HTMLElement;
    let asked = 0;
    fixture.componentInstance.readAgain.subscribe(() => asked++);
    fixture.componentRef.setInput('flowData', {});
    fixture.detectChanges();
    expect(el.querySelector('.count-badge')?.textContent?.trim()).toBe('0');
    expect(el.querySelector('[data-testid="patient-flow-unread"]')).toBeNull();

    fixture.componentRef.setInput('unavailable', true);
    fixture.detectChanges();
    expect(el.querySelector('.count-badge')).toBeNull();
    // No stage counts either, on screen or in the accessible names.
    expect(el.querySelector('.flow-col-count')).toBeNull();
    for (const header of Array.from(el.querySelectorAll('.flow-col-header'))) {
      expect(header.getAttribute('aria-label')).not.toMatch(/\(\d+\)/);
    }
    const notice = el.querySelector('[data-testid="patient-flow-unread"]');
    expect(notice?.textContent).toContain('COMMON.LIST_LOAD_FAILED');
    // One line inside the card (the build types the input: a bare attribute is not `true`).
    expect(notice?.querySelector('.notice.compact')).not.toBeNull();
    notice?.querySelector('button')?.click();
    expect(asked).toBe(1);
  });
});
