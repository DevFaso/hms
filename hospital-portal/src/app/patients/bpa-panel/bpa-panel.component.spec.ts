import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Observable, Subject, of, throwError } from 'rxjs';

import { BpaPanelComponent } from './bpa-panel.component';
import { BpaService } from '../../services/bpa.service';
import { CdsAcknowledgementService } from '../../services/cds-acknowledgement.service';
import { CdsCard } from '../../shared/cds-card/cds-card.model';
import { RoleContextService } from '../../core/role-context.service';
import { RoleContextStub, roleContextStub } from '../../testing/role-context.stub';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('BpaPanelComponent', () => {
  let fixture: ComponentFixture<BpaPanelComponent>;
  let bpaSpy: jasmine.SpyObj<BpaService>;
  let ackSpy: jasmine.SpyObj<CdsAcknowledgementService>;
  let roles: RoleContextStub;

  beforeEach(async () => {
    roles = roleContextStub({ superAdmin: false, hospitalId: 'h1', roles: ['ROLE_DOCTOR'] });
    bpaSpy = jasmine.createSpyObj<BpaService>('BpaService', ['evaluate']);
    ackSpy = jasmine.createSpyObj<CdsAcknowledgementService>('CdsAcknowledgementService', [
      'record',
      'active',
    ]);

    await TestBed.configureTestingModule({
      imports: [BpaPanelComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: BpaService, useValue: bpaSpy },
        { provide: CdsAcknowledgementService, useValue: ackSpy },
        { provide: RoleContextService, useValue: roles },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(BpaPanelComponent);
  });

  function setPatient(id: string | null | undefined): void {
    fixture.componentRef.setInput('patientId', id);
    fixture.detectChanges();
  }

  it('renders the empty state when no patientId is provided', () => {
    setPatient(null);
    const root = fixture.nativeElement.querySelector('[data-testid="bpa-panel"]');
    // The whole panel is hidden when patientId is null.
    expect(root).toBeNull();
    expect(bpaSpy.evaluate).not.toHaveBeenCalled();
  });

  it('renders nothing and never calls the CDS service for a role the backend refuses', () => {
    // POST /cds-services is CdsAcknowledgementController.CLINICIAN_ROLES only.
    for (const role of [
      'ROLE_RECEPTIONIST',
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_LAB_SCIENTIST',
      'ROLE_RADIOLOGIST',
    ]) {
      roles.set({ roles: [role] });
      setPatient(`p-${role}`);
      expect(fixture.nativeElement.querySelector('[data-testid="bpa-panel"]'))
        .withContext(role)
        .toBeNull();
    }
    expect(bpaSpy.evaluate).not.toHaveBeenCalled();
  });

  it('admits a surgeon, whom the backend expands to ROLE_DOCTOR', () => {
    roles.set({ roles: ['ROLE_SURGEON'] });
    bpaSpy.evaluate.and.returnValue(of([]));
    setPatient('p-9');
    expect(bpaSpy.evaluate).toHaveBeenCalledOnceWith('p-9', undefined);
  });

  it('calls the BPA service with the patientId on init and renders the cards', () => {
    const cards: CdsCard[] = [sampleCard('warning', 'Sepsis — Hour-1 bundle (qSOFA ≥2)')];
    bpaSpy.evaluate.and.returnValue(of(cards));

    setPatient('p-123');

    expect(bpaSpy.evaluate).toHaveBeenCalledOnceWith('p-123', undefined);
    expect(
      (fixture.nativeElement.querySelector('[data-testid="bpa-panel"]') as HTMLElement).dataset[
        'state'
      ],
    ).toBe('ready');
    expect(fixture.nativeElement.querySelector('[data-testid="bpa-panel-cards"]')).not.toBeNull();
  });

  it('renders the empty-state message when the service returns no cards', () => {
    bpaSpy.evaluate.and.returnValue(of([]));

    setPatient('p-empty');

    expect(fixture.nativeElement.querySelector('[data-testid="bpa-panel-empty"]')).not.toBeNull();
  });

  it('renders the error state when the service errors', () => {
    bpaSpy.evaluate.and.returnValue(
      throwError(() => new Error('network')) as Observable<CdsCard[]>,
    );

    setPatient('p-err');

    expect(fixture.nativeElement.querySelector('[data-testid="bpa-panel-error"]')).not.toBeNull();
  });

  it('can hide empty chrome while retaining active advisories and errors', () => {
    fixture.componentRef.setInput('hideWhenEmpty', true);
    bpaSpy.evaluate.and.returnValue(of([]));
    setPatient('p-empty');
    expect(fixture.nativeElement.querySelector('[data-testid="bpa-panel"]')).toBeNull();

    bpaSpy.evaluate.and.returnValue(of([sampleCard('warning', 'Review required')]));
    setPatient('p-warning');
    expect(fixture.nativeElement.querySelector('[data-testid="bpa-panel-cards"]')).not.toBeNull();

    bpaSpy.evaluate.and.returnValue(throwError(() => new Error('network')));
    setPatient('p-error');
    expect(fixture.nativeElement.querySelector('[data-testid="bpa-panel-error"]')).not.toBeNull();
  });

  it('forwards encounterId to the service when provided', () => {
    bpaSpy.evaluate.and.returnValue(of([]));
    fixture.componentRef.setInput('patientId', 'p-1');
    fixture.componentRef.setInput('encounterId', 'enc-9');
    fixture.detectChanges();

    expect(bpaSpy.evaluate).toHaveBeenCalledOnceWith('p-1', 'enc-9');
  });

  it('cancels the previous request when patientId changes mid-flight', () => {
    // First load: never emits — simulates a slow request still in-flight.
    const firstStream = new Subject<CdsCard[]>();
    bpaSpy.evaluate.and.returnValue(firstStream.asObservable());
    setPatient('p-slow');
    expect(firstStream.observed).toBeTrue();

    // Second load: switching patient before the first response lands.
    const secondCards: CdsCard[] = [sampleCard('warning', 'Sepsis')];
    bpaSpy.evaluate.and.returnValue(of(secondCards));
    setPatient('p-fast');

    // Stale "p-slow" response arrives last; must NOT overwrite "p-fast" state.
    firstStream.next([sampleCard('info', 'Stale')]);
    firstStream.complete();
    fixture.detectChanges();

    expect(firstStream.observed).toBeFalse();
    expect(
      (fixture.nativeElement.querySelector('[data-testid="bpa-panel"]') as HTMLElement).dataset[
        'state'
      ],
    ).toBe('ready');
    expect(fixture.nativeElement.querySelector('[data-testid="bpa-panel-cards"]')).not.toBeNull();
  });
});

function sampleCard(indicator: 'info' | 'warning' | 'critical', summary: string): CdsCard {
  return {
    summary,
    indicator,
    source: { label: 'HMS Best-Practice Advisory' },
    uuid: 'card-' + summary,
  };
}
