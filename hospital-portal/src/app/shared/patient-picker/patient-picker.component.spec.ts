import { fakeAsync, TestBed, tick } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';

import { PatientPickerComponent } from './patient-picker.component';
import { PatientService, PatientResponse } from '../../services/patient.service';
import fr from '../../../assets/i18n/fr.json';
import en from '../../../assets/i18n/en.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function mockPatient(id: string, firstName: string): PatientResponse {
  return { id, firstName, lastName: 'Doe', active: true } as PatientResponse;
}

describe('PatientPickerComponent', () => {
  let component: PatientPickerComponent;
  let patientSpy: jasmine.SpyObj<PatientService>;

  beforeEach(async () => {
    patientSpy = jasmine.createSpyObj('PatientService', [
      'search',
      'lookup',
      'searchNationalUniqueId',
      'bloodGroupCandidates',
    ]);
    patientSpy.search.and.returnValue(of([]));
    patientSpy.lookup.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [PatientPickerComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: PatientService, useValue: patientSpy }],
    }).compileComponents();

    component = TestBed.createComponent(PatientPickerComponent).componentInstance;
  });

  it('uses only the scoped projection for the transfusion dialog', fakeAsync(() => {
    component.bloodGroupOnly = true;
    patientSpy.bloodGroupCandidates.and.returnValue(
      of([{ id: 'test', bloodType: 'A+' } as PatientResponse]),
    );
    component.ngOnInit();
    component.onQueryChange('TEST');
    tick(240);
    expect(patientSpy.bloodGroupCandidates).toHaveBeenCalledWith('TEST');
    expect(patientSpy.search).not.toHaveBeenCalled();
    expect(patientSpy.lookup).not.toHaveBeenCalled();
    expect(component.suggestions()[0].bloodType).toBe('A+');
    component.ngOnDestroy();
  }));

  it('four MRN digits search within the selected hospital and leave ambiguous candidates for confirmation', (done) => {
    component.hospitalId = 'h2';
    const patients = [
      { ...mockPatient('p1', 'Awa'), mrn: 'CHW5624' },
      { ...mockPatient('p2', 'Ben'), mrn: 'CHW15624' },
    ];
    patientSpy.search.and.returnValue(of(patients));
    component.ngOnInit();
    component.onQueryChange('5624');
    setTimeout(() => {
      expect(patientSpy.search).toHaveBeenCalledWith(
        jasmine.objectContaining({ name: '5624', hospitalId: 'h2' }),
      );
      expect(patientSpy.lookup).not.toHaveBeenCalled();
      expect(component.suggestions().length).toBe(2);
      expect(component.selectedPatient()).toBeNull();
      component.ngOnDestroy();
      done();
    }, 400);
  });

  it('ignores an exact identifier response as soon as a new term is typed, before debounce', fakeAsync(() => {
    const delayed = new Subject<PatientResponse[]>();
    patientSpy.searchNationalUniqueId.and.returnValue(delayed);
    component.ngOnInit();
    component.setNationalUniqueIdMode(true);
    component.onQueryChange('001234567890');
    tick(220);
    expect(patientSpy.searchNationalUniqueId).toHaveBeenCalledOnceWith('001234567890');
    component.onQueryChange('009876543210');
    delayed.next([mockPatient('old', 'Old')]);
    delayed.complete();
    expect(component.suggestions()).toEqual([]);
    expect(component.dropdownOpen()).toBeFalse();
    component.ngOnDestroy();
  }));

  it('ignores an old identifier when switching mode and never searches an empty query', fakeAsync(() => {
    const delayed = new Subject<PatientResponse[]>();
    patientSpy.searchNationalUniqueId.and.returnValue(delayed);
    component.ngOnInit();
    component.setNationalUniqueIdMode(true);
    component.onQueryChange('001234567890');
    tick(220);
    component.setNationalUniqueIdMode(false);
    delayed.next([mockPatient('old', 'Old')]);
    delayed.complete();
    tick(220);
    expect(component.suggestions()).toEqual([]);
    expect(component.dropdownOpen()).toBeFalse();
    expect(component.noMatch()).toBeFalse();
    expect(patientSpy.search).not.toHaveBeenCalled();
    expect(patientSpy.lookup).not.toHaveBeenCalled();
    component.ngOnDestroy();
  }));

  for (const action of ['clear', 'select', 'external selection'] as const) {
    it(`never reopens an old search after ${action}`, fakeAsync(() => {
      const delayed = new Subject<PatientResponse[]>();
      patientSpy.search.and.returnValue(delayed);
      component.ngOnInit();
      component.onQueryChange('Awa');
      tick(220);
      if (action === 'clear') component.clear();
      else if (action === 'select') component.select(mockPatient('picked', 'Picked'));
      else component.selected = mockPatient('picked', 'Picked');
      delayed.next([mockPatient('old', 'Old')]);
      delayed.complete();
      expect(component.suggestions()).toEqual([]);
      expect(component.dropdownOpen()).toBeFalse();
      component.ngOnDestroy();
    }));
  }

  it('still shows the current exact identifier result without a name or general identifier search', fakeAsync(() => {
    patientSpy.searchNationalUniqueId.and.returnValue(of([mockPatient('current', 'Current')]));
    component.ngOnInit();
    component.setNationalUniqueIdMode(true);
    component.onQueryChange('001234567890');
    tick(220);
    expect(component.suggestions().map((patient) => patient.id)).toEqual(['current']);
    expect(component.searchLoading()).toBeFalse();
    expect(patientSpy.search).not.toHaveBeenCalled();
    expect(patientSpy.lookup).not.toHaveBeenCalled();
    component.ngOnDestroy();
  }));
  it('QA D3753: switching the search mode clears the box and asks the server nothing', (done) => {
    component.ngOnInit();
    component.setNationalUniqueIdMode(false);
    component.onQueryChange('   ');
    setTimeout(() => {
      expect(patientSpy.search).not.toHaveBeenCalled();
      expect(patientSpy.lookup).not.toHaveBeenCalled();
      expect(component.noMatch()).toBeFalse();
      expect(component.searchLoading()).toBeFalse();
      component.ngOnDestroy();
      done();
    }, 400);
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('uses only the hospital-scoped search for free-text name queries', (done) => {
    component.hospitalId = 'h1';
    patientSpy.search.and.returnValue(of([mockPatient('p1', 'Anna'), mockPatient('p2', 'Ben')]));
    component.ngOnInit();
    component.onQueryChange('do');
    setTimeout(() => {
      expect(patientSpy.search).toHaveBeenCalledWith({
        name: 'do',
        hospitalId: 'h1',
        size: 20,
        includeInactive: true,
      });
      expect(patientSpy.lookup).not.toHaveBeenCalled();
      expect(component.suggestions().map((p) => p.id)).toEqual(['p1', 'p2']);
      expect(component.dropdownOpen()).toBeTrue();
      done();
    }, 400);
  });

  it('QA r81 D4116: a maternity picker does not offer the newborn as the mother', (done) => {
    component.maternalOnly = true;
    const baby = {
      ...mockPatient('baby', 'Bébé TestTravail'),
      dateOfBirth: new Date().toISOString().slice(0, 10),
    };
    const mother = {
      ...mockPatient('mother', 'Awa TestTravail'),
      gender: 'FEMALE',
      dateOfBirth: '1996-04-02',
    };
    patientSpy.search.and.returnValue(of([baby, mother]));
    component.ngOnInit();
    component.onQueryChange('TestTravail');
    setTimeout(() => {
      expect(component.suggestions().map((p) => p.id)).toEqual(['mother']);
      done();
    }, 400);
  });

  it('review of #1378 F5: without maternalOnly a patient recorded male is still offered', (done) => {
    const recordedMale = {
      ...mockPatient('m', 'Awa TestEcho'),
      gender: 'M',
      dateOfBirth: '1996-04-02',
    };
    patientSpy.search.and.returnValue(of([recordedMale]));
    component.ngOnInit();
    component.onQueryChange('TestEcho');
    setTimeout(() => {
      expect(component.suggestions().map((p) => p.id)).toEqual(['m']);
      done();
    }, 400);
  });

  // QA D1274 (D1253 sibling, round 27): a birth date found nobody, in any format.
  it('QA D1274: a typed birth date is searched by birth date, never as a name or a phone', (done) => {
    component.hospitalId = 'h1';
    patientSpy.search.and.returnValue(of([mockPatient('p1', 'Awa')]));
    component.ngOnInit();
    component.onQueryChange('15/03/2020');
    setTimeout(() => {
      expect(patientSpy.search).toHaveBeenCalledOnceWith({
        hospitalId: 'h1',
        size: 20,
        includeInactive: true,
        dob: '2020-03-15',
        email: undefined,
      });
      expect(patientSpy.lookup).not.toHaveBeenCalled();
      expect(component.suggestions().map((p) => p.id)).toEqual(['p1']);
      done();
    }, 400);
  });

  it('QA D1274: a piece of an e-mail is searched by e-mail within the hospital', (done) => {
    component.hospitalId = 'h1';
    component.ngOnInit();
    component.onQueryChange('awa.kabore');
    setTimeout(() => {
      expect(patientSpy.search).toHaveBeenCalledWith(
        jasmine.objectContaining({ email: 'awa.kabore', hospitalId: 'h1' }),
      );
      done();
    }, 400);
  });

  it('adds the exact cross-hospital lookup for identifier queries, exact hits first', (done) => {
    component.hospitalId = 'h1';
    patientSpy.search.and.returnValue(of([mockPatient('p1', 'Anna'), mockPatient('p2', 'Ben')]));
    patientSpy.lookup.and.returnValue(of([mockPatient('p2', 'Ben'), mockPatient('p3', 'Cara')]));
    component.ngOnInit();
    component.onQueryChange('jane@example.com');
    setTimeout(() => {
      expect(patientSpy.lookup).toHaveBeenCalledWith({
        identifier: 'jane@example.com',
        hospitalId: 'h1',
      });
      expect(component.suggestions().map((p) => p.id)).toEqual(['p2', 'p3', 'p1']);
      done();
    }, 400);
  });

  it('treats phone-like input as an identifier', (done) => {
    patientSpy.lookup.and.returnValue(of([mockPatient('p3', 'Cara')]));
    component.ngOnInit();
    component.onQueryChange('+22670707070');
    setTimeout(() => {
      expect(patientSpy.lookup).toHaveBeenCalled();
      expect(component.suggestions().map((p) => p.id)).toEqual(['p3']);
      done();
    }, 400);
  });

  it('looks a bare server-issued MRN up across hospitals (QA D129)', (done) => {
    patientSpy.lookup.and.returnValue(of([mockPatient('p9', 'Dana')]));
    component.ngOnInit();
    component.onQueryChange('CHU0421');
    setTimeout(() => {
      expect(patientSpy.lookup).toHaveBeenCalled();
      expect(component.suggestions().map((p) => p.id)).toContain('p9');
      done();
    }, 400);
  });

  it('keeps the stream alive when one source errors', (done) => {
    patientSpy.search.and.returnValue(throwError(() => new Error('boom')));
    patientSpy.lookup.and.returnValue(of([mockPatient('p3', 'Cara')]));
    component.ngOnInit();
    component.onQueryChange('mrn-X4K9Q2A');
    setTimeout(() => {
      expect(component.suggestions().map((p) => p.id)).toEqual(['p3']);
      done();
    }, 400);
  });

  it('says no patient matches when a finished search finds nothing (QA D68)', (done) => {
    const fixture = TestBed.createComponent(PatientPickerComponent);
    const picker = fixture.componentInstance;
    picker.ngOnInit();
    picker.onQueryChange('zz');
    setTimeout(() => {
      fixture.detectChanges();
      expect(picker.noMatch()).toBeTrue();
      const el: HTMLElement = fixture.nativeElement;
      expect(el.querySelector('.picker-no-match')).not.toBeNull();
      picker.onQueryChange('z');
      fixture.detectChanges();
      expect(picker.noMatch()).toBeFalse();
      expect(el.querySelector('.picker-no-match')).toBeNull();
      done();
    }, 400);
  });

  it('shows no "no match" message while a search has results', (done) => {
    patientSpy.search.and.returnValue(of([mockPatient('p1', 'Anna')]));
    component.ngOnInit();
    component.onQueryChange('an');
    setTimeout(() => {
      expect(component.noMatch()).toBeFalse();
      done();
    }, 400);
  });

  // QA D903: the re-test typed 'CHW5448' on /pharmacy/mtm and the option read
  // 'FZ Fatimata Zongo 70001003' — the phone, not the MRN the server returned.
  function zongo(extra: Partial<PatientResponse> = {}): PatientResponse {
    return {
      id: 'pz',
      firstName: 'Fatimata',
      lastName: 'Zongo',
      phoneNumberPrimary: '70001003',
      email: 'fz@example.test',
      active: true,
      ...extra,
    } as PatientResponse;
  }

  it('shows the hospital MRN, not the phone or email, under each option (QA D903)', (done) => {
    const fixture = TestBed.createComponent(PatientPickerComponent);
    const picker = fixture.componentInstance;
    picker.hospitalId = 'h1';
    patientSpy.search.and.returnValue(of([zongo({ mrn: 'CHW5448' })]));
    patientSpy.lookup.and.returnValue(of([zongo({ mrn: 'CHW5448' })]));
    picker.ngOnInit();
    picker.onQueryChange('CHW5448');
    setTimeout(() => {
      fixture.detectChanges();
      const el: HTMLElement = fixture.nativeElement;
      const option = el.querySelector('.picker-option') as HTMLElement;
      expect(option.querySelector('.opt-name')?.textContent?.trim()).toBe('Fatimata Zongo');
      expect(option.querySelector('.opt-meta')?.textContent?.trim()).toBe('CHW5448');
      expect(option.textContent).not.toContain('70001003');
      expect(option.textContent).not.toContain('fz@example.test');
      done();
    }, 400);
  });

  it('shows the MRN on the chip once a patient is picked (QA D903)', () => {
    const fixture = TestBed.createComponent(PatientPickerComponent);
    fixture.componentInstance.select(zongo({ mrn: 'CHW5448' }));
    fixture.detectChanges();
    const chip = (fixture.nativeElement as HTMLElement).querySelector(
      '.picker-chip',
    ) as HTMLElement;
    expect(chip.querySelector('.chip-sub')?.textContent?.trim()).toBe('CHW5448');
    expect(chip.textContent).not.toContain('70001003');
  });

  it('takes the scoped search MRN when the exact hit came back without one (QA D903)', (done) => {
    component.hospitalId = 'h1';
    patientSpy.lookup.and.returnValue(of([zongo()]));
    patientSpy.search.and.returnValue(of([zongo({ mrn: 'CHW5448' })]));
    component.ngOnInit();
    component.onQueryChange('CHW5448');
    setTimeout(() => {
      expect(component.suggestions().length).toBe(1);
      expect(component.subline(component.suggestions()[0])).toBe('CHW5448');
      done();
    }, 400);
  });

  it('falls back to the email, then the phone, only when no MRN is known (QA D903)', () => {
    expect(component.subline(zongo({ mrn: '  ' }))).toBe('fz@example.test');
    expect(component.subline(zongo({ email: '' }))).toBe('70001003');
    expect(component.subline(zongo({ email: undefined, phoneNumberPrimary: undefined }))).toBe('');
  });

  it('renders no empty second line for a patient with nothing to show (QA D903)', () => {
    const fixture = TestBed.createComponent(PatientPickerComponent);
    fixture.componentInstance.select({
      id: 'p0',
      firstName: 'Awa',
      lastName: '',
      active: true,
    } as PatientResponse);
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('.chip-sub')).toBeNull();
  });

  it('does not search for queries shorter than two characters', () => {
    component.ngOnInit();
    component.onQueryChange('a');
    expect(component.suggestions()).toEqual([]);
    expect(component.dropdownOpen()).toBeFalse();
  });
  it('ranks a name that starts with the query before eight that only contain it (QA D1239)', (done) => {
    const sawadogos = Array.from({ length: 12 }, (_, i) => ({
      id: `s${i}`,
      firstName: `Prénom${i}`,
      lastName: 'Sawadogo',
      active: true,
    })) as PatientResponse[];
    const awa = {
      id: 'awa',
      firstName: 'Awa',
      lastName: 'Kaboré',
      active: true,
    } as PatientResponse;
    patientSpy.search.and.returnValue(of([...sawadogos, awa]));
    component.ngOnInit();
    component.onQueryChange('Awa');
    setTimeout(() => {
      expect(component.suggestions().length).toBe(8);
      expect(component.suggestions()[0].id).toBe('awa');
      done();
    }, 400);
  });

  it('keeps a long selected patient name readable in a narrow picker', () => {
    const fixture = TestBed.createComponent(PatientPickerComponent);
    fixture.componentRef.setInput('selected', mockPatient('p1', 'Pengdwendé-LongueIdentité'));
    const host = fixture.nativeElement as HTMLElement;
    host.style.width = '180px';
    fixture.detectChanges();
    const name = host.querySelector('.chip-name') as HTMLElement;
    expect(name.textContent).toContain('Pengdwendé-LongueIdentité');
    expect(name.scrollWidth).toBeLessThanOrEqual(name.clientWidth + 1);
    expect(name.getBoundingClientRect().height).toBeGreaterThan(20);
  });

  it('a required picker marks its input required and blank while no patient is picked (QA D1245)', () => {
    const fixture = TestBed.createComponent(PatientPickerComponent);
    fixture.componentRef.setInput('required', true);
    fixture.componentRef.setInput('inputId', 'rx-patient');
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector(
      '#rx-patient',
    ) as HTMLInputElement;
    expect(input.required).toBeTrue();
    expect(input.getAttribute('aria-required')).toBe('true');
    expect(input.getAttribute('data-submit-blank')).toBe('true');
    fixture.componentRef.setInput('selected', mockPatient('p1', 'Anna'));
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('#rx-patient')).toBeNull();
  });

  it('D2595 / D3868: the exact-identifier option names no digit count until it is chosen', () => {
    const fixture = TestBed.createComponent(PatientPickerComponent);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const toggle = host.querySelector('.picker-exact-toggle span')!.textContent!.trim();
    // A record number (7 characters) and a name work in the box: the option beside it is not its instruction.
    expect(toggle).toBe('NATIONAL_IU.SEARCH_EXACT_TOGGLE');
    for (const bundle of [fr, en]) {
      expect(bundle.NATIONAL_IU.SEARCH_EXACT_TOGGLE).not.toMatch(/\d/);
    }
    // Once chosen, the box itself says what it takes.
    fixture.componentInstance.setNationalUniqueIdMode(true);
    fixture.detectChanges();
    expect(host.querySelector('input.picker-input')!.getAttribute('placeholder')).toBe(
      'NATIONAL_IU.SEARCH_EXACT',
    );
  });
});
