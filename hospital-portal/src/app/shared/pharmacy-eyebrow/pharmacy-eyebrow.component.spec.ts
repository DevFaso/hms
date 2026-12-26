import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { PharmacyEyebrowComponent } from './pharmacy-eyebrow.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';
describe('shared pharmacy domain label', () => {
  it('shows the domain and a decorative icon in one consistent readable line', () => {
    TestBed.configureTestingModule({
      imports: [PharmacyEyebrowComponent, TranslateTestingModule.forRoot()],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', { PHARMACY_DASH: { WORKSPACE: 'Espace pharmacie' } });
    translate.use('fr');
    const fixture = TestBed.createComponent(PharmacyEyebrowComponent);
    fixture.detectChanges();
    const label: HTMLElement = fixture.nativeElement.querySelector('.workspace-eyebrow');
    expect(label.textContent).toContain('Espace pharmacie');
    expect(label.querySelector('[aria-hidden="true"]')).not.toBeNull();
    expect(getComputedStyle(label).fontSize).toBe('11px');
  });
});
