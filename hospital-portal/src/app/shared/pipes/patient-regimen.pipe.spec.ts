import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { PatientRegimenPipe } from './patient-regimen.pipe';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('PatientRegimenPipe', () => {
  it('keeps the server dose, translates picker frequencies and omits missing parts', () => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    const translate = TestBed.inject(TranslateService);
    spyOn(translate, 'instant').and.returnValue('3 fois par jour');
    const pipe = TestBed.runInInjectionContext(() => new PatientRegimenPipe());
    const dosage = '1 comprimé de 500 mg';
    expect(pipe.transform({ dosage, frequency: '3 times a day' })).toBe(
      dosage + ' · 3 fois par jour',
    );
    expect(pipe.transform({ dosage })).toBe(dosage);
    expect(pipe.transform({ frequency: 'as directed' })).toBe('as directed');
    expect(pipe.transform({})).toBe('');
  });
});
