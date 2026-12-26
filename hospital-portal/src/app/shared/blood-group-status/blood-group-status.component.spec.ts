import { ComponentFixture, TestBed } from '@angular/core/testing';

import { BloodGroupStatusComponent } from './blood-group-status.component';
import { BloodGroupStatus, shownBloodGroup } from './blood-group-status';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** QA D3901 (r77, High): the one way a screen shows the patient's blood group. */
describe('BloodGroupStatusComponent', () => {
  let fixture: ComponentFixture<BloodGroupStatusComponent>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [BloodGroupStatusComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    fixture = TestBed.createComponent(BloodGroupStatusComponent);
  });

  function show(
    status: BloodGroupStatus | null,
    declared: string | null = null,
    extra: { compact?: boolean; showAntibodies?: boolean } = {},
  ): HTMLElement {
    fixture.componentRef.setInput('status', status);
    fixture.componentRef.setInput('declared', declared);
    if (extra.compact !== undefined) fixture.componentRef.setInput('compact', extra.compact);
    if (extra.showAntibodies !== undefined) {
      fixture.componentRef.setInput('showAntibodies', extra.showAntibodies);
    }
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  const byId = (el: HTMLElement, id: string) => el.querySelector(`[data-testid="${id}"]`);
  const text = (el: HTMLElement, id: string) => byId(el, id)?.textContent?.trim() ?? null;

  it('shows the laboratory group with its source, never as declared (P02: O-)', () => {
    const el = show({
      confirmed: 'O-',
      confirmedAt: '2026-11-25T09:30:00',
      confirmedHospitalName: 'Centre Médical Test',
    });
    expect(text(el, 'blood-group-confirmed')).toBe('O-');
    expect(text(el, 'blood-group-source')).toBe('BLOOD_GROUP.CONFIRMED_BY_LAB');
    expect(byId(el, 'blood-group-declared')).toBeNull();
    expect(byId(el, 'blood-group-discrepancy')).toBeNull();
  });

  it('shows a typed group alone as declared and not verified, never in the confirmed style', () => {
    const el = show({ declared: 'A+' });
    expect(text(el, 'blood-group-declared')).toBe('A+');
    expect(el.textContent).toContain('BLOOD_GROUP.DECLARED_UNVERIFIED');
    expect(byId(el, 'blood-group-confirmed')).toBeNull();
  });

  it('labels the typed group of a payload with no status as declared too', () => {
    const el = show(null, 'A+');
    expect(text(el, 'blood-group-declared')).toBe('A+');
    expect(el.textContent).toContain('BLOOD_GROUP.DECLARED_UNVERIFIED');
  });

  it('shows the laboratory group and a visible warning when the typed one differs (P03: B+ vs A+)', () => {
    const el = show({ declared: 'A+', confirmed: 'B+', discrepancy: true });
    expect(text(el, 'blood-group-confirmed')).toBe('B+');
    expect(text(el, 'blood-group-discrepancy')).toContain('BLOOD_GROUP.DIFFERS_FROM_DECLARED');
    expect(byId(el, 'blood-group-declared')).toBeNull();
  });

  it('keeps the warning in a list cell', () => {
    const el = show({ declared: 'A+', confirmed: 'B+', discrepancy: true }, null, {
      compact: true,
    });
    expect(text(el, 'blood-group-source')).toBe('BLOOD_GROUP.CONFIRMED_SHORT');
    expect(byId(el, 'blood-group-discrepancy')).not.toBeNull();
  });

  it('says « Non renseigné » when no group is recorded', () => {
    expect(text(show(null), 'blood-group-missing')).toBe('PATIENT_SAFETY.NOT_DOCUMENTED');
  });

  it('shows the allo-immunisation alert, with the antibody or as not identified', () => {
    let el = show({ confirmed: 'B+', alloImmunised: true, antibodySpecificities: 'anti-E' });
    // The text follows the aria-hidden icon's ligature.
    expect(text(el, 'blood-group-antibody')).toMatch(/BLOOD_GROUP\.ALLO_IMMUNISED$/);
    el = show({ confirmed: 'B+', alloImmunised: true });
    expect(text(el, 'blood-group-antibody')).toMatch(/BLOOD_GROUP\.ALLO_IMMUNISED_UNIDENTIFIED$/);
  });

  it('V380: shows the permanent RhD positive exposure flag, with or without a group on file', () => {
    let el = show({ rhdPositiveExposed: true, rhdPositiveExposureConfirmed: true });
    expect(text(el, 'blood-group-rhd-exposed')).toMatch(/BLOOD_GROUP\.RHD_EXPOSED$/);
    // Issued and never recorded as given: said to be unconfirmed, not stated as an exposure.
    el = show({ rhdPositiveExposed: true, rhdPositiveExposureConfirmed: false });
    expect(text(el, 'blood-group-rhd-exposed')).toMatch(/BLOOD_GROUP\.RHD_EXPOSED_UNCONFIRMED$/);
    el = show({ confirmed: 'O-', rhdPositiveExposed: false });
    expect(byId(el, 'blood-group-rhd-exposed')).toBeNull();
    el = show({ confirmed: 'O-', rhdPositiveExposed: true }, null, { showAntibodies: false });
    expect(byId(el, 'blood-group-rhd-exposed')).toBeNull();
  });

  it('D4151: shows a severe transfusion reaction on record, with or without a group on file', () => {
    let el = show({
      severeTransfusionReaction: true,
      severeTransfusionReactionType: 'ACUTE_HEMOLYTIC',
      severeTransfusionReactionAt: '2026-11-27T05:37:00',
    });
    expect(text(el, 'blood-group-severe-reaction')).toMatch(/BLOOD_GROUP\.SEVERE_REACTION$/);
    el = show({ confirmed: 'A+', severeTransfusionReaction: true });
    expect(text(el, 'blood-group-severe-reaction')).toMatch(
      /BLOOD_GROUP\.SEVERE_REACTION_UNTYPED$/,
    );
    el = show({ confirmed: 'A+', severeTransfusionReaction: false });
    expect(byId(el, 'blood-group-severe-reaction')).toBeNull();
    el = show({ confirmed: 'A+', severeTransfusionReaction: true }, null, {
      showAntibodies: false,
    });
    expect(byId(el, 'blood-group-severe-reaction')).toBeNull();
  });

  it('leaves the antibody alert out where the host asks it to', () => {
    const el = show({ confirmed: 'B+', alloImmunised: true }, null, { showAntibodies: false });
    expect(byId(el, 'blood-group-antibody')).toBeNull();
  });

  it('shownBloodGroup prefers the laboratory group', () => {
    expect(shownBloodGroup({ declared: 'A+', confirmed: 'B+' }, 'A+')).toBe('B+');
    expect(shownBloodGroup({ declared: 'A+' })).toBe('A+');
    expect(shownBloodGroup(null, 'O-')).toBe('O-');
    expect(shownBloodGroup(undefined)).toBeNull();
  });
  describe('QA R116-P5-04 / P5-06: across hospitals', () => {
    it("never says « not documented » when other hospitals' records are withheld", () => {
      fixture.componentRef.setInput('withheld', true);
      const el = show(null);
      expect(text(el, 'blood-group-missing')).toBe('BLOOD_GROUP.MISSING_MAY_BE_ELSEWHERE');
      expect(el.textContent).not.toContain('PATIENT_SAFETY.NOT_DOCUMENTED');
    });

    it('still says « not documented » when nothing is withheld', () => {
      const el = show(null);
      expect(text(el, 'blood-group-missing')).toBe('PATIENT_SAFETY.NOT_DOCUMENTED');
    });

    it('labels a group typed at another hospital as such', () => {
      const el = show({
        confirmed: 'O+',
        confirmedAt: '2026-12-17T09:30:00',
        confirmedHospitalName: 'Clinique Test Nongr-Maasem',
        confirmedElsewhere: true,
      });
      expect(text(el, 'blood-group-confirmed')).toBe('O+');
      expect(text(el, 'blood-group-typed-elsewhere')).toBe('BLOOD_GROUP.TYPED_ELSEWHERE');
    });

    // Security review of #1778: a borrowed group with no date never reads as confirmed here.
    for (const compact of [false, true]) {
      it(`labels an undated group typed elsewhere as such (${compact ? 'compact' : 'full'})`, () => {
        const el = show(
          {
            confirmed: 'O+',
            confirmedHospitalName: 'Clinique Test Nongr-Maasem',
            confirmedElsewhere: true,
          },
          null,
          { compact },
        );
        expect(text(el, 'blood-group-confirmed')).toBe('O+');
        expect(text(el, 'blood-group-typed-elsewhere')).toBe('BLOOD_GROUP.TYPED_ELSEWHERE_UNDATED');
        expect(el.textContent).not.toContain('BLOOD_GROUP.CONFIRMED_SHORT');
      });
    }
  });
});
