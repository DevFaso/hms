import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of, throwError } from 'rxjs';

import { PlanUsageComponent } from './plan-usage.component';
import { OrganizationPlanUse } from '../../services/subscription.model';
import { SubscriptionService } from '../../services/subscription.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** R115-P4b-M1: the platform sees every organisation's overage without picking a hospital. */
describe('PlanUsageComponent (R115-P4b-M1)', () => {
  let subscriptions: jasmine.SpyObj<SubscriptionService>;

  const row = (over: Partial<OrganizationPlanUse> = {}): OrganizationPlanUse => ({
    organizationId: 'o-1',
    organizationName: 'Org Test D',
    organizationCode: 'OTD',
    planName: 'Essentiel',
    used: 2,
    allowed: 10,
    endsAt: null,
    hospitals: [],
    ...over,
  });

  function render(): ComponentFixture<PlanUsageComponent> {
    TestBed.configureTestingModule({
      imports: [PlanUsageComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: SubscriptionService, useValue: subscriptions }],
    });
    const fixture = TestBed.createComponent(PlanUsageComponent);
    fixture.detectChanges();
    return fixture;
  }

  const all = (fixture: ComponentFixture<PlanUsageComponent>, id: string): HTMLElement[] =>
    Array.from(fixture.nativeElement.querySelectorAll(`[data-testid="${id}"]`));

  beforeEach(() => {
    subscriptions = jasmine.createSpyObj<SubscriptionService>('SubscriptionService', ['usage']);
  });

  afterEach(() => TestBed.resetTestingModule());

  it('shows seats used and included for every organisation, with no hospital picked', () => {
    subscriptions.usage.and.returnValue(
      of([row(), row({ organizationId: 'o-2', organizationName: 'Autre', used: 7, allowed: 5 })]),
    );

    const fixture = render();

    const rows = all(fixture, 'plan-usage-row');
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('Org Test D');
    expect(rows[0].textContent).toContain('Essentiel');
    expect(rows[0].querySelector('[data-testid="plan-usage-within"]')).not.toBeNull();
    expect(rows[0].querySelector('[data-testid="plan-usage-flag"]')).toBeNull();
    expect(rows[1].querySelector('[data-testid="plan-usage-over-seats"]')).not.toBeNull();
    expect(rows[1].querySelector('[data-testid="plan-usage-flag"]')).not.toBeNull();
    expect(rows[1].querySelector('[data-testid="plan-usage-within"]')).toBeNull();
  });

  it('names each hospital and the modules it uses outside the plan', () => {
    subscriptions.usage.and.returnValue(
      of([
        row({
          hospitals: [
            {
              hospitalId: 'h-1',
              hospitalName: 'Clinique fictive',
              outOfPlan: [
                { module: 'pharmacy', uses: 4, lastUsedAt: '2026-12-20T10:00:00Z' },
                { module: 'imaging', uses: 0, lastUsedAt: null },
              ],
            },
          ],
        }),
      ]),
    );

    const fixture = render();

    const lines = all(fixture, 'plan-usage-out-of-plan');
    expect(lines.length).toBe(1);
    expect(lines[0].textContent).toContain('Clinique fictive');
    expect(lines[0].querySelectorAll('.pu-module').length).toBe(2);
    expect(lines[0].textContent).toContain('PLATFORM_SETUP.PLAN_USE.LAST_USE');
    const counts = all(fixture, 'module-uses');
    expect(counts[0].textContent?.trim()).toMatch(/4$/);
    expect(counts[1].textContent?.trim()).toMatch(/0$/);
    expect(all(fixture, 'plan-usage-flag').length).toBe(1);
    expect(all(fixture, 'plan-usage-within').length).toBe(0);
    // Seats are within the plan here: only the modules are flagged.
    expect(all(fixture, 'plan-usage-over-seats').length).toBe(0);
  });

  it('says so when no organisation has a plan, and when the read fails', () => {
    subscriptions.usage.and.returnValue(of([]));
    let fixture = render();
    expect(all(fixture, 'plan-usage-none').length).toBe(1);
    expect(all(fixture, 'plan-usage-failed').length).toBe(0);

    TestBed.resetTestingModule();
    subscriptions.usage.and.returnValue(throwError(() => new Error('refused')));
    fixture = render();
    expect(all(fixture, 'plan-usage-failed').length).toBe(1);
    expect(all(fixture, 'plan-usage-row').length).toBe(0);
    expect(all(fixture, 'plan-usage-none').length).toBe(0);
  });

  it('reloads on request, and a late answer to an earlier load changes nothing', () => {
    const first = new Subject<OrganizationPlanUse[]>();
    subscriptions.usage.and.returnValues(first, of([row({ used: 11 })]));
    const fixture = render();

    fixture.componentInstance.reload();
    first.next([row({ organizationId: 'stale' }), row({ organizationId: 'stale-2' })]);
    fixture.detectChanges();

    expect(subscriptions.usage).toHaveBeenCalledTimes(2);
    expect(all(fixture, 'plan-usage-row').length).toBe(1);
    expect(all(fixture, 'plan-usage-over-seats').length).toBe(1);
  });
});
