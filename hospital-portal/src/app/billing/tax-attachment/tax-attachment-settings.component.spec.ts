import { provideRouter } from '@angular/router';
import { throwError } from 'rxjs';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { ToastService } from '../../core/toast.service';
import {
  BillingDeferralService,
  HospitalBillingPolicy,
} from '../../services/billing-deferral.service';
import { TaxAttachmentSettingsComponent } from './tax-attachment-settings.component';
import { routes } from '../../app.routes';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function policy(overrides: Partial<HospitalBillingPolicy> = {}): HospitalBillingPolicy {
  return {
    autoConsultationOnPlannedAdmission: false,
    pharmacistExceptionalRenewal: false,
    taxAttachment: 'UNKNOWN',
    canEditTaxAttachment: true,
    canEdit: false,
    ...overrides,
  };
}

describe('TaxAttachmentSettingsComponent (scorecard M6)', () => {
  let fixture: ComponentFixture<TaxAttachmentSettingsComponent>;
  let api: jasmine.SpyObj<BillingDeferralService>;

  function render(p: HospitalBillingPolicy): HTMLElement {
    api = jasmine.createSpyObj('BillingDeferralService', ['policy', 'updatePolicy']);
    api.policy.and.returnValue(of({ data: p }) as never);
    TestBed.configureTestingModule({
      imports: [TaxAttachmentSettingsComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: BillingDeferralService, useValue: api },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
      ],
    });
    fixture = TestBed.createComponent(TaxAttachmentSettingsComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('a super-admin acting at a hospital (not its admin) can set the attachment and sends it alone', () => {
    // canEdit (the other policy fields) is false for a super-admin; canEditTaxAttachment is true.
    const host = render(policy({ canEdit: false, canEditTaxAttachment: true }));
    api.updatePolicy.and.returnValue(of({ data: policy({ taxAttachment: 'DGE' }) }) as never);
    const select = host.querySelector<HTMLSelectElement>('[data-testid="policy-tax-attachment"]')!;
    expect(select.disabled).toBeFalse();
    select.value = 'DGE';
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(api.updatePolicy).toHaveBeenCalledOnceWith({ taxAttachment: 'DGE' });
    expect(fixture.componentInstance.policy()?.taxAttachment).toBe('DGE');
    expect(host.querySelector('[data-testid="tax-attachment-saved"]')).not.toBeNull();
    expect(host.querySelector('a[href="/billing"]')).not.toBeNull();
  });

  it('r94: a refused save restores the value and never announces success', () => {
    const host = render(policy({ canEditTaxAttachment: true, taxAttachment: 'UNKNOWN' }));
    api.updatePolicy.and.returnValue(throwError(() => new Error('refused')));
    fixture.componentInstance.set('DGE');
    fixture.detectChanges();
    expect(fixture.componentInstance.saved()).toBeFalse();
    expect(host.querySelector('[data-testid="tax-attachment-saved"]')).toBeNull();
    expect(fixture.componentInstance.policy()?.taxAttachment).toBe('UNKNOWN');
  });

  it('is read-only without the right to set it', () => {
    const host = render(policy({ canEditTaxAttachment: false }));
    expect(
      host.querySelector<HTMLSelectElement>('[data-testid="policy-tax-attachment"]')!.disabled,
    ).toBeTrue();
    fixture.componentInstance.set('DME');
    expect(api.updatePolicy).not.toHaveBeenCalled();
  });

  it('the route admits a super-admin and a hospital admin', () => {
    const route = routes
      .flatMap((r) => [r, ...(r.children ?? [])])
      .find((r) => r.path === 'billing/tax-attachment');
    expect(route?.data?.['roles']).toEqual(['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN']);
  });
});
