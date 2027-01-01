import { ComponentFixture, TestBed } from '@angular/core/testing';

import { SourceHospitalChipComponent } from './source-hospital-chip.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** QA R116-P5-02: a chart-review row recorded at another hospital names it. */
describe('SourceHospitalChipComponent', () => {
  let fixture: ComponentFixture<SourceHospitalChipComponent>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [SourceHospitalChipComponent, TranslateTestingModule.forRoot()],
    }).compileComponents();
    fixture = TestBed.createComponent(SourceHospitalChipComponent);
  });

  function chip(hospitalId: string | null, hospitalName: string | null, reader: string | null) {
    fixture.componentRef.setInput('hospitalId', hospitalId);
    fixture.componentRef.setInput('hospitalName', hospitalName);
    fixture.componentRef.setInput('readerHospitalId', reader);
    fixture.detectChanges();
    return (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="source-hospital-chip"]',
    );
  }

  it('names the hospital of a row recorded elsewhere', () => {
    const el = chip('h-tnm', 'Clinique Test Nongr-Maasem', 'h-tkg');
    expect(el?.textContent).toContain('Clinique Test Nongr-Maasem');
    expect(el?.getAttribute('title')).toBe('CHART_REVIEW.RECORDED_AT');
  });

  it('shows nothing on the reader’s own rows', () => {
    expect(chip('h-tkg', 'Centre Test Koulgo', 'h-tkg')).toBeNull();
  });

  it('shows nothing when the hospital is unknown', () => {
    expect(chip(null, null, 'h-tkg')).toBeNull();
    expect(chip(null, null, null)).toBeNull();
    expect(chip('h-tnm', null, null)).toBeNull();
  });

  it('QA r125: says « another hospital » when the other hospital has no name on file', () => {
    const el = chip('h-tnm', null, 'h-tkg');
    expect(el?.textContent).toContain('CHART_REVIEW.RECORDED_ELSEWHERE');
  });

  it('QA r125: names every hospital when the reader acts at no single hospital', () => {
    expect(chip('h-tnm', 'Clinique Test Nongr-Maasem', null)?.textContent).toContain(
      'Clinique Test Nongr-Maasem',
    );
  });

  it('QA r125: names the reader’s own hospital in a list that mixes hospitals', () => {
    expect(chip('h-tkg', 'Centre Test Koulgo', 'h-tkg')).toBeNull();
    fixture.componentRef.setInput('mixed', true);
    fixture.detectChanges();
    expect(chip('h-tkg', 'Centre Test Koulgo', 'h-tkg')?.textContent).toContain(
      'Centre Test Koulgo',
    );
  });
});
