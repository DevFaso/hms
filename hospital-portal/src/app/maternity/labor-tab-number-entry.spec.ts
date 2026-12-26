import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';

import { LaborTabComponent } from './labor-tab';
import {
  LaborEpisodeResponse,
  LaborService,
  PartographEntryResponse,
} from '../services/labor.service';
import { ToastService } from '../core/toast.service';
import { PatientResponse, PatientService } from '../services/patient.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * PR #1714 review (round 2): an unreadable fetal heart rate beside a valid
 * dilation was sent as an entry without the heart rate (the range check skips
 * a missing value). The partograph entry refuses any unreadable number first.
 */
describe('LaborTabComponent: an unreadable partograph number', () => {
  let laborSpy: jasmine.SpyObj<LaborService>;

  beforeEach(async () => {
    laborSpy = jasmine.createSpyObj('LaborService', [
      'startEpisode',
      'episodes',
      'addEntry',
      'entries',
      'recordDelivery',
      'delivery',
      'activeEpisodes',
    ]);
    laborSpy.episodes.and.returnValue(of([]));
    laborSpy.activeEpisodes.and.returnValue(of([]));
    laborSpy.entries.and.returnValue(of([]));
    const patientSpy = jasmine.createSpyObj('PatientService', ['search', 'lookup', 'getById']);
    patientSpy.search.and.returnValue(of([]));
    patientSpy.lookup.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [LaborTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: LaborService, useValue: laborSpy },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info']),
        },
        { provide: PatientService, useValue: patientSpy },
      ],
    }).compileComponents();
  });

  it('is refused and marked beside a valid dilation; nothing is sent until it is corrected', () => {
    const fixture = TestBed.createComponent(LaborTabComponent);
    const component = fixture.componentInstance;
    document.body.appendChild(fixture.nativeElement);
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([{ id: 'e1', status: 'ACTIVE' } as LaborEpisodeResponse]);
    component.openEntryForm();
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const fhr = root.querySelector<HTMLInputElement>('#pe-fhr')!;
    expect(fhr).withContext('the entry form is rendered').not.toBeNull();
    fhr.focus();
    document.execCommand('insertText', false, '1e');
    expect(fhr.validity.badInput).toBeTrue();
    component.entryForm = { ...component.entryForm, cervicalDilationCm: 5 };

    component.submitEntry();

    expect(laborSpy.addEntry).not.toHaveBeenCalled();
    expect(fhr.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector('#pe-fhr-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');
    expect(root.querySelector('#pe-dilation')?.getAttribute('aria-invalid')).toBeNull();

    laborSpy.addEntry.and.returnValue(
      of({ id: 'pe1', alerts: [] } as unknown as PartographEntryResponse),
    );
    fhr.focus();
    fhr.select();
    document.execCommand('insertText', false, '140');
    component.entryForm = { ...component.entryForm, fetalHeartRateBpm: 140 };
    component.submitEntry();
    expect(laborSpy.addEntry).toHaveBeenCalledWith(
      'p1',
      'e1',
      jasmine.objectContaining({ fetalHeartRateBpm: 140, cervicalDilationCm: 5 }),
    );
    fixture.nativeElement.remove();
  });
});
