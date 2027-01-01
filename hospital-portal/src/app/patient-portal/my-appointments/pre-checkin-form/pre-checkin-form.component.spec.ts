import { ComponentFixture, TestBed } from '@angular/core/testing';
import { typeKeys } from '../../../shared/forms/number-entry.testing';
import { of, throwError } from 'rxjs';
import { PreCheckinFormComponent } from './pre-checkin-form.component';
import {
  PatientPortalService,
  PortalAppointment,
  PreCheckInResponse,
  QuestionnaireDTO,
  PatientProfileDTO,
} from '../../../services/patient-portal.service';
import { FormsModule } from '@angular/forms';
import { TranslateTestingModule } from '../../../testing/translate-testing.module';

describe('PreCheckinFormComponent', () => {
  let component: PreCheckinFormComponent;
  let fixture: ComponentFixture<PreCheckinFormComponent>;
  let portalSpy: jasmine.SpyObj<PatientPortalService>;

  const mockAppointment: PortalAppointment = {
    id: 'appt-1',
    date: '2025-08-15',
    startTime: '09:00',
    endTime: '09:30',
    rawStartTime: '09:00',
    rawEndTime: '09:30',
    providerName: 'Dr. Smith',
    department: 'Cardiology',
    reason: 'Checkup',
    status: 'SCHEDULED',
    location: 'Room 101',
    preCheckedIn: false,
  };

  const mockQuestionnaires: QuestionnaireDTO[] = [
    {
      id: 'q1',
      title: 'Health Screening',
      description: 'Pre-visit health questions',
      questions: JSON.stringify([
        { id: 'q1-1', text: 'Do you have allergies?', type: 'YES_NO' },
        { id: 'q1-2', text: 'Any current medications?', type: 'TEXT' },
      ]),
      version: 1,
      departmentId: 'dept-1',
      departmentName: 'Cardiology',
    },
  ];

  beforeEach(async () => {
    portalSpy = jasmine.createSpyObj('PatientPortalService', [
      'getQuestionnairesForAppointment',
      'submitPreCheckIn',
      'getMyProfile',
    ]);
    portalSpy.getQuestionnairesForAppointment.and.returnValue(of(mockQuestionnaires));
    portalSpy.getMyProfile.and.returnValue(
      of({
        phoneNumberPrimary: '+22670000000',
        email: 'patient@example.test',
        addressLine1: 'cdx-Street',
        addressLine2: 'cdx-Door 2',
        city: 'Ouagadougou',
        state: 'Centre',
        zipCode: 'CDX',
        country: 'Burkina Faso',
      } as PatientProfileDTO),
    );

    await TestBed.configureTestingModule({
      imports: [PreCheckinFormComponent, TranslateTestingModule.forRoot(), FormsModule],
      providers: [{ provide: PatientPortalService, useValue: portalSpy }],
    }).compileComponents();

    fixture = TestBed.createComponent(PreCheckinFormComponent);
    component = fixture.componentInstance;
    component.appointment = mockAppointment;
    fixture.detectChanges();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('D3455: displays saved contact details while keeping update fields empty', () => {
    const saved = fixture.nativeElement.querySelector('[data-testid="precheckin-current-contact"]');
    expect(saved.textContent).toContain('+22670000000');
    expect(saved.textContent).toContain('patient@example.test');
    expect(saved.textContent).toContain(
      'cdx-Street, cdx-Door 2, Ouagadougou, Centre, CDX, Burkina Faso',
    );
    expect(component.phoneNumber).toBe('');
    expect(component.email).toBe('');
    expect(component.addressLine1).toBe('');
  });

  it('should load questionnaires on init', () => {
    expect(portalSpy.getQuestionnairesForAppointment).toHaveBeenCalledWith('appt-1');
    expect(component.questionnaires().length).toBe(1);
  });

  it('should parse questionnaire questions', () => {
    const questions = component.parsedQuestions().get('q1');
    expect(questions?.length).toBe(2);
    expect(questions?.[0].text).toBe('Do you have allergies?');
  });

  it('should initialise answers map', () => {
    const answers = component.answers().get('q1');
    expect(answers).toBeDefined();
    expect(answers?.['q1-1']).toBe(false);
    expect(answers?.['q1-2']).toBe('');
  });

  it('should navigate between steps', () => {
    expect(component.step()).toBe('demographics');
    component.goToStep('questionnaires');
    expect(component.step()).toBe('questionnaires');
    component.goToStep('review');
    expect(component.step()).toBe('review');
  });

  it('QA R110: a numeric answer that is not a number is never kept as 0, and the step is not left with it', () => {
    const el = fixture.nativeElement as HTMLElement;
    document.body.appendChild(el);
    try {
      portalSpy.getQuestionnairesForAppointment.and.returnValue(
        of([
          {
            ...mockQuestionnaires[0],
            questions: JSON.stringify([{ id: 'q1-3', text: 'Poids (kg)', type: 'NUMBER' }]),
          },
        ]),
      );
      component.ngOnChanges();
      component.goToStep('questionnaires');
      fixture.detectChanges();
      const field = el.querySelector<HTMLInputElement>('#q1-num-q1-3')!;
      typeKeys(field, ['7', '0'], () => fixture.detectChanges());
      expect(component.answers().get('q1')?.['q1-3']).toBe(70);
      typeKeys(field, ['7', 'e'], () => fixture.detectChanges());
      expect(field.validity.badInput).toBeTrue();
      expect(component.answers().get('q1')?.['q1-3']).not.toBe(0);

      component.goToStep('review');
      fixture.detectChanges();
      expect(component.step()).toBe('questionnaires');
      expect(el.querySelector('#q1-num-q1-3-invalid-msg')?.textContent).toBe(
        'COMMON.NUMBER_INVALID',
      );

      // Emptied: unanswered, as the form starts, never 0.
      field.select();
      document.execCommand('delete');
      fixture.detectChanges();
      expect(component.answers().get('q1')?.['q1-3']).toBe('');
      component.goToStep('review');
      expect(component.step()).toBe('review');
    } finally {
      el.remove();
    }
  });

  it('should update answer on change', () => {
    component.onAnswerChange('q1', 'q1-1', true);
    expect(component.answers().get('q1')?.['q1-1']).toBe(true);
  });

  it('should not allow submit without consent', () => {
    component.consentAcknowledged = false;
    expect(component.canSubmit).toBeFalse();
  });

  it('should allow submit with consent', () => {
    component.consentAcknowledged = true;
    expect(component.canSubmit).toBeTrue();
  });

  it('should emit dismissed on close', () => {
    spyOn(component.dismissed, 'emit');
    component.close();
    expect(component.dismissed.emit).toHaveBeenCalled();
  });

  it('should submit pre-check-in successfully', (done) => {
    portalSpy.submitPreCheckIn.and.returnValue(
      of({
        appointmentId: 'appt-1',
        appointmentStatus: 'SCHEDULED',
        preCheckedIn: true,
        preCheckinTimestamp: '2025-08-08T10:00:00',
        questionnaireResponsesSubmitted: 1,
        demographicsUpdated: false,
      }),
    );

    spyOn(component.preCheckinCompleted, 'emit');
    component.consentAcknowledged = true;
    component.submit();

    // of() is synchronous, so the subscribe callback has already run
    expect(component.saving()).toBeFalse();
    expect(component.successMessage()).toBeTruthy();

    // preCheckinCompleted emits after a 1500ms setTimeout inside submit()
    setTimeout(() => {
      expect(component.preCheckinCompleted.emit).toHaveBeenCalled();
      done();
    }, 1600);
  });

  it('should show error on submit failure', () => {
    portalSpy.submitPreCheckIn.and.returnValue(
      throwError(() => ({ status: 400, error: { message: 'Too early' } })),
    );

    component.consentAcknowledged = true;
    component.submit();

    expect(component.saving()).toBeFalse();
    expect(component.errorMessage()).toBe('Too early');
  });

  // QA D1179 class (round 21): a malformed address is refused on its field, never sent.
  it('refuses a malformed e-mail on its field and sends nothing; an empty one is allowed', () => {
    fixture.detectChanges();
    component.consentAcknowledged = true;
    component.email = 'pas-un-email';
    component.submit();
    expect(portalSpy.submitPreCheckIn).not.toHaveBeenCalled();
    expect(component.saving()).toBeFalse();
    const field = (fixture.nativeElement as HTMLElement).querySelector('#email');
    expect(field?.getAttribute('aria-invalid')).toBe('true');

    portalSpy.submitPreCheckIn.and.returnValue(
      of({ appointmentId: 'appt-1', preCheckedIn: true } as PreCheckInResponse),
    );
    component.email = '  ';
    component.submit();
    expect(portalSpy.submitPreCheckIn).toHaveBeenCalledTimes(1);
    expect(portalSpy.submitPreCheckIn.calls.mostRecent().args[1].email).toBeUndefined();
    expect(field?.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('should not submit when already saving', () => {
    component.saving.set(true);
    component.submit();
    expect(portalSpy.submitPreCheckIn).not.toHaveBeenCalled();
  });

  it('should not submit without appointment', () => {
    component.appointment = null;
    component.consentAcknowledged = true;
    component.submit();
    expect(portalSpy.submitPreCheckIn).not.toHaveBeenCalled();
  });
});
