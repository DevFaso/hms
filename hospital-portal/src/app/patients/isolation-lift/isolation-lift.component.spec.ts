import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import { IsolationLiftComponent } from './isolation-lift.component';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { ToastService } from '../../core/toast.service';
import { IsolationPrecautionResponse, IsolationService } from '../../services/isolation.service';
import { answerReasonDialog, reasonDialog } from '../../shared/reason-dialog/reason-dialog.testing';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('IsolationLiftComponent (QA r126 A-04)', () => {
  let fixture: ComponentFixture<IsolationLiftComponent>;
  let isolation: jasmine.SpyObj<IsolationService>;
  let toast: jasmine.SpyObj<ToastService>;
  let canWrite: boolean;

  function row(id: string, extra: Partial<IsolationPrecautionResponse> = {}) {
    return {
      id,
      precautionType: 'DROPLET',
      reason: 'Toux',
      active: true,
      endableHere: true,
      ...extra,
    } as IsolationPrecautionResponse;
  }

  function el(testId: string): HTMLElement | null {
    return (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testId}"]`);
  }

  function open(): void {
    (el('isolation-lift-open') as HTMLButtonElement).click();
    fixture.detectChanges();
  }

  beforeEach(async () => {
    canWrite = true;
    isolation = jasmine.createSpyObj<IsolationService>('IsolationService', [
      'getActiveForPatient',
      'discontinuePrecaution',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    await TestBed.configureTestingModule({
      imports: [IsolationLiftComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: IsolationService, useValue: isolation },
        { provide: ToastService, useValue: toast },
        { provide: ActingCapabilitiesService, useValue: { canWrite: () => canWrite } },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(IsolationLiftComponent);
    fixture.componentRef.setInput('patientId', 'pat-1');
  });

  it('is not offered without the clinical write capability', () => {
    canWrite = false;
    fixture.detectChanges();
    expect(el('isolation-lift-open')).toBeNull();
  });

  it('one precaution raised here: asks why, lifts it and tells the host', () => {
    isolation.getActiveForPatient.and.returnValue(of([row('iso-1')]));
    isolation.discontinuePrecaution.and.returnValue(of(row('iso-1', { active: false })));
    let lifted = 0;
    fixture.componentInstance.lifted.subscribe(() => lifted++);
    fixture.detectChanges();
    expect(isolation.getActiveForPatient).not.toHaveBeenCalled();

    open();
    expect(reasonDialog(fixture)).not.toBeNull();
    answerReasonDialog(fixture, 'Sortie du patient');
    fixture.detectChanges();

    expect(isolation.discontinuePrecaution).toHaveBeenCalledWith('iso-1', {
      discontinuationReason: 'Sortie du patient',
    });
    expect(toast.success).toHaveBeenCalled();
    expect(lifted).toBe(1);
    expect(reasonDialog(fixture)).toBeNull();
  });

  it("several precautions: each is listed with its own action; another hospital's is never offered", () => {
    isolation.getActiveForPatient.and.returnValue(
      of([
        row('iso-1'),
        row('iso-2', { precautionType: 'CONTACT' }),
        row('iso-elsewhere', { endableHere: false }),
      ]),
    );
    fixture.detectChanges();
    open();
    expect(reasonDialog(fixture)).toBeNull();
    expect(el('isolation-lift-iso-1')).not.toBeNull();
    expect(el('isolation-lift-iso-2')).not.toBeNull();
    expect(el('isolation-lift-iso-elsewhere')).toBeNull();
  });

  it('nothing raised here: says so instead of offering a lift the server refuses', () => {
    isolation.getActiveForPatient.and.returnValue(
      of([row('iso-elsewhere', { endableHere: false })]),
    );
    fixture.detectChanges();
    open();
    expect(el('isolation-lift-none')).not.toBeNull();
    expect(reasonDialog(fixture)).toBeNull();
  });

  it("a refusal keeps the dialog open and shows the server's reason", () => {
    isolation.getActiveForPatient.and.returnValue(of([row('iso-1')]));
    isolation.discontinuePrecaution.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 409, error: { message: 'Déjà levée.' } })),
    );
    fixture.detectChanges();
    open();
    answerReasonDialog(fixture, 'Sortie du patient');
    fixture.detectChanges();
    expect(toast.error).toHaveBeenCalledWith('Déjà levée.');
    expect(reasonDialog(fixture)).not.toBeNull();
  });
});
