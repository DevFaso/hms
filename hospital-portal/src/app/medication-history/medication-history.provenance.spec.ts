import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { MedicationHistoryComponent } from './medication-history';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { roleContextStub } from '../testing/role-context.stub';
import { AuthService } from '../auth/auth.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * E9 #61 — provenance on the medication-timeline row. The backend has put
 * hospitalId/hospitalName on every entry since #605; the row must say which
 * hospital, and a foreign one must be marked by its id, never by its name.
 */
describe('MedicationHistoryComponent — row provenance', () => {
  let fixture: ComponentFixture<MedicationHistoryComponent>;
  let component: MedicationHistoryComponent;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MedicationHistoryComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h-1',
            roles: ['ROLE_DOCTOR'],
          }),
        },
        {
          provide: AuthService,
          useValue: {
            isAuthenticated: () => true,
            getRoles: () => ['ROLE_DOCTOR'],
            getHospitalId: () => 'h-1',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    fixture = TestBed.createComponent(MedicationHistoryComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('r101 follow-up: Apply and Retry never read the timeline while a range field shows a day it refuses; a new patient reads', () => {
    const httpMock = TestBed.inject(HttpTestingController);
    const drain = (): number => {
      const pending = httpMock.match(() => true);
      pending.forEach((req) => req.flush(req.request.url.includes('fills') ? [] : null));
      return pending.length;
    };
    component.onPatientPicked({ id: 'p-1', firstName: 'A', lastName: 'B' } as never);
    fixture.detectChanges();
    expect(drain()).toBeGreaterThan(0);
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '.range-picker input[data-date-field]',
    )!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    component.load();
    expect(drain()).toBe(0);
    expect(input.getAttribute('aria-invalid')).toBe('true');
    // Another patient picked: their timeline is read for the period held, the draft never applied.
    component.onPatientPicked({ id: 'p-2', firstName: 'C', lastName: 'D' } as never);
    fixture.detectChanges();
    expect(drain()).toBeGreaterThan(0);
    type(input, '01/02/2026');
    component.load();
    expect(drain()).toBeGreaterThan(0);
  });

  it('marks an entry from another hospital as foreign, by id', () => {
    expect(component.isForeignRow({ hospitalId: 'h-2' })).toBeTrue();
  });

  it('treats an entry from the active hospital as local', () => {
    expect(component.isForeignRow({ hospitalId: 'h-1' })).toBeFalse();
  });

  it('treats an entry with no hospital id as local rather than foreign', () => {
    expect(component.isForeignRow({})).toBeFalse();
  });

  for (const [language, bundle, singular, plural] of [
    ['en', en, '1 day', '30 days'],
    ['fr', fr, '1 jour', '30 jours'],
    ['es', es, '1 día', '30 días'],
  ] as const) {
    it(`X1b: ${language} renders both duration sites and each server warning once`, () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(language, bundle);
      translate.use(language);
      component.patient.set({ id: 'p-1' } as never);
      component.timeline.set({
        timeline: [1, 30].map((daysSupply) => ({
          entryId: `e-${daysSupply}`,
          daysSupply,
          entryType: 'PHARMACY_FILL',
        })),
        polypharmacyDetected: true,
        concurrentMedicationsCount: 10,
        warnings: ['Server polypharmacy warning', 'Another warning remains verbatim'],
        totalMedications: 10,
        activeMedications: 10,
        controlledSubstances: 0,
        medicationsWithOverlaps: 0,
        detectedInteractions: [],
      } as never);
      component.fills.set(
        [1, 30].map((daysSupply) => ({ id: `f-${daysSupply}`, daysSupply })) as never,
      );
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const durations = Array.from(el.querySelectorAll('span.muted')).map((node) =>
        node.textContent?.trim(),
      );
      expect(durations.filter((text) => text === `(${singular})`).length).toBe(2);
      expect(durations.filter((text) => text === `(${plural})`).length).toBe(2);
      const warnings = Array.from(el.querySelectorAll('.warning-banner')).map(
        (node) => node.textContent ?? '',
      );
      expect(warnings.length).toBe(2);
      expect(warnings.filter((text) => text.includes('Server polypharmacy warning')).length).toBe(
        1,
      );
      expect(warnings.some((text) => text.includes('Another warning remains verbatim'))).toBeTrue();
      expect(el.textContent).not.toContain('(1d)');
    });
  }

  // D1573: a foreign prescription row names its prescriber, signing date and read-only mark.
  it('shows prescriber, signing date and a read-only mark on a foreign prescription row', () => {
    component.patient.set({ id: 'p-1' } as never);
    component.timeline.set({
      timeline: [
        {
          entryId: 'RX-1',
          entryType: 'PRESCRIPTION',
          hospitalId: 'h-2',
          hospitalName: 'Hôpital A',
          prescriberName: 'Dr A',
          signedAt: '2026-11-01T10:00:00',
          status: 'SIGNED',
        },
        { entryId: 'RX-2', entryType: 'PRESCRIPTION', hospitalId: 'h-1', status: 'SIGNED' },
      ],
      totalMedications: 2,
      activeMedications: 0,
      controlledSubstances: 0,
      medicationsWithOverlaps: 0,
    } as never);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="mh-prescriber-RX-1"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="mh-signed-RX-1"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="mh-readonly-RX-1"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="mh-readonly-RX-2"]')).toBeNull();
  });
});
