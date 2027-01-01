import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { of } from 'rxjs';

import { TransfusionComponent } from './transfusion';
import { TransfusionService } from '../services/transfusion.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { roleContextStub } from '../testing/role-context.stub';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * The blood stock alert of the in-basket opens /transfusions?tab=units: the screen lands on the stock, through
 * the router, as the in-basket navigates.
 */
describe('TransfusionComponent — the stock alert opens the stock', () => {
  let tx: jasmine.SpyObj<TransfusionService>;

  beforeEach(() => {
    tx = jasmine.createSpyObj('TransfusionService', [
      'listRequests',
      'stockLevels',
      'listUnits',
      'listAssignableUnits',
      'listVerifierCandidates',
    ]);
    tx.listRequests.and.returnValue(of([]));
    tx.stockLevels.and.returnValue(
      of([
        {
          product: 'PACKED_RED_CELLS',
          abo: 'O',
          rh: 'NEGATIVE',
          available: 1,
          expiring: 0,
          lowStock: true,
          nearExpiry: false,
          minimumUnits: 2,
          expiryWarningDays: 7,
        },
      ]),
    );
    tx.listUnits.and.returnValue(of([]));
    tx.listAssignableUnits.and.returnValue(of([]));
    tx.listVerifierCandidates.and.returnValue(of([]));
    TestBed.configureTestingModule({
      imports: [TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([{ path: 'transfusions', component: TransfusionComponent }]),
        { provide: TransfusionService, useValue: tx },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: false,
            hospitalId: 'h1',
            roles: ['ROLE_LAB_TECHNICIAN'],
          }),
        },
      ],
    });
  });

  it('lands on the stock with its low-stock state when opened with tab=units', async () => {
    const harness = await RouterTestingHarness.create();
    const component = await harness.navigateByUrl('/transfusions?tab=units', TransfusionComponent);
    harness.detectChanges();

    expect(component.tab()).toBe('units');
    expect(tx.stockLevels).toHaveBeenCalledTimes(1);
    const host = harness.routeNativeElement as HTMLElement;
    const row = host.querySelector('[data-testid="blood-stock-PACKED_RED_CELLS-O-NEGATIVE"]');
    expect(row).withContext('the stock row of the alert').not.toBeNull();
    expect(row?.querySelector('[data-testid="stock-low"]')).not.toBeNull();
  });

  it('opens on the requests without the parameter', async () => {
    const harness = await RouterTestingHarness.create();
    const component = await harness.navigateByUrl('/transfusions', TransfusionComponent);

    expect(component.tab()).toBe('requests');
    expect(tx.listRequests).toHaveBeenCalled();
    expect(tx.stockLevels).not.toHaveBeenCalled();
  });
});
