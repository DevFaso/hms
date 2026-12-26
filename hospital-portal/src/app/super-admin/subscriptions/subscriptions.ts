import {
  Component,
  ElementRef,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { LiveRequiredMessage } from '../../shared/required-fields';
import { catchError, of } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';

import { SubscriptionService } from '../../services/subscription.service';
import { SubscriptionPlan, SubscriptionPlanRequest } from '../../services/subscription.model';
import { currentLocale, formatCfa } from '../../shared/i18n/app-locale';
import { refusalReason } from '../../shared/refusal-reason';
import { InlineSubFormDirective } from '../../shared/a11y/inline-sub-form.directive';
import { InlineDiscardAskComponent } from '../../shared/a11y/inline-discard-ask.component';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { ToastService } from '../../core/toast.service';
import { PlanAssignmentsComponent } from './plan-assignments.component';
import { PlanUsageComponent } from './plan-usage.component';
import { featureKeyTitleKey, splitFeatureKeys } from '../../shared/feature-key-labels';
import { PluralPipe } from '../../shared/i18n/plural';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';

/** QA D4310: which plans the list shows. */
export type PlanStatusFilter = 'ACTIVE' | 'INACTIVE' | 'ALL';

/**
 * QA D865: the currencies a plan can be priced in, as ISO 4217 codes. The
 * franc CFA first: it is the deployment's currency. A plan saved earlier in
 * another code keeps it as an extra option, so editing it does not change it.
 */
export const PLAN_CURRENCIES: readonly string[] = ['XOF', 'XAF', 'EUR', 'USD', 'GHS', 'NGN', 'GNF'];

/** Prices are stored in hundredths of the currency unit, whatever the currency. */
const HUNDREDTHS = 100;

const FRESH_REQUEST: SubscriptionPlanRequest = {
  name: '',
  tierCode: '',
  description: '',
  monthlyPriceCents: 0,
  currency: 'XOF',
  includedSeats: 1,
  featureKeys: '',
  active: true,
};

@Component({
  selector: 'app-super-admin-subscriptions',
  standalone: true,
  imports: [
    NumberEntryDirective,
    FormsModule,
    RouterLink,
    TranslateModule,
    InlineSubFormDirective,
    InlineDiscardAskComponent,
    SubmitGuardDirective,
    PlanAssignmentsComponent,
    PlanUsageComponent,
    PluralPipe,
  ],
  templateUrl: './subscriptions.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './subscriptions.scss',
})
export class SubscriptionsComponent implements OnInit {
  private readonly service = inject(SubscriptionService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private readonly toast = inject(ToastService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly loading = signal(true);
  readonly errored = signal(false);
  readonly plans = signal<SubscriptionPlan[]>([]);

  /** QA D4310: active plans by default; inactive ones can be listed and reactivated. */
  readonly statusFilter = signal<PlanStatusFilter>('ACTIVE');
  readonly visiblePlans = computed(() => {
    const filter = this.statusFilter();
    return this.plans().filter((plan) => filter === 'ALL' || plan.active === (filter === 'ACTIVE'));
  });
  /** QA D4070: the feature keys the server accepts, for the picker. */
  readonly featureCatalogue = signal<string[]>([]);
  /** The keys ticked in the form, plus any stored key the catalogue no longer has. */
  readonly selectedFeatureKeys = computed(() => splitFeatureKeys(this.form().featureKeys));
  readonly unknownFeatureKeys = computed(() => {
    const known = new Set(this.featureCatalogue().map((key) => key.toLowerCase()));
    return this.selectedFeatureKeys().filter((key) => !known.has(key.toLowerCase()));
  });
  readonly editing = signal<SubscriptionPlan | null>(null);
  readonly form = signal<SubscriptionPlanRequest>({ ...FRESH_REQUEST });
  readonly formError = signal<string | null>(null);
  private readonly formMissing = new LiveRequiredMessage(
    this.translate,
    () => [
      { labelKey: 'SUBSCRIPTIONS.FORM.NAME', value: this.form().name },
      { labelKey: 'SUBSCRIPTIONS.FORM.TIER_CODE', value: this.form().tierCode },
    ],
    this.formError,
  );
  readonly formBusy = signal(false);
  // Explicit visibility flag — the form reset on "New plan" leaves every
  // field empty, so a derived "is form populated?" predicate would hide
  // the panel exactly when the user just asked to open it.
  readonly formOpen = signal(false);
  /** A refused deactivation, shown above the plans (the edit form may be closed). */
  readonly deactivateError = signal<string | null>(null);

  readonly hasPlans = computed(() => this.visiblePlans().length > 0);

  /**
   * QA D865: the price is typed in the currency's own unit (francs, euros),
   * not in hundredths, and a currency with no subunit takes whole amounts.
   */
  readonly priceStep = computed(() => (this.fractionDigits(this.form().currency) === 0 ? 1 : 0.01));

  /** The currency picker: the known codes, plus the plan's own when it is another one. */
  readonly currencyOptions = computed<string[]>(() => {
    const current = (this.form().currency ?? '').toUpperCase();
    return current && !PLAN_CURRENCIES.includes(current)
      ? [...PLAN_CURRENCIES, current]
      : [...PLAN_CURRENCIES];
  });

  /** The price the form shows, in the currency's unit. */
  readonly priceAmount = computed(() => this.form().monthlyPriceCents / HUNDREDTHS);

  ngOnInit(): void {
    this.refresh();
    this.service
      .listFeatureKeys()
      .pipe(catchError(() => of([] as string[])))
      .subscribe((keys) => this.featureCatalogue.set(keys ?? []));
  }

  refresh(): void {
    this.loading.set(true);
    this.errored.set(false);
    this.service
      .listPlans(this.statusFilter() === 'ACTIVE')
      .pipe(
        catchError(() => {
          this.errored.set(true);
          return of([] as SubscriptionPlan[]);
        }),
      )
      .subscribe((plans) => {
        this.plans.set(plans);
        this.loading.set(false);
      });
  }

  setStatusFilter(value: PlanStatusFilter): void {
    this.statusFilter.set(value);
    this.refresh();
  }

  /** QA D4071: a feature key's name when the platform has one, else the key itself. */
  featureLabel(key: string): string {
    const titleKey = featureKeyTitleKey(key);
    return titleKey ? this.translate.instant(titleKey) : key;
  }

  planFeatureKeys(plan: SubscriptionPlan): string[] {
    return splitFeatureKeys(plan.featureKeys);
  }

  isFeatureSelected(key: string): boolean {
    return this.selectedFeatureKeys().some((k) => k.toLowerCase() === key.toLowerCase());
  }

  /** QA D4070: the picker ticks or unticks one key; the form keeps the comma-separated list. */
  toggleFeatureKey(key: string, checked: boolean): void {
    const others = this.selectedFeatureKeys().filter((k) => k.toLowerCase() !== key.toLowerCase());
    this.updateForm('featureKeys', (checked ? [...others, key] : others).join(','));
  }

  /** QA D4310: a deactivated plan goes back in the catalogue. */
  async reactivate(plan: SubscriptionPlan): Promise<void> {
    if (plan.active) return;
    this.deactivateError.set(null);
    const confirmed = await this.confirm.ask({
      titleKey: 'SUBSCRIPTIONS.REACTIVATE_CONFIRM',
      messageKey: 'SUBSCRIPTIONS.REACTIVATE_CONFIRM_BODY',
      params: { name: plan.name },
      confirmKey: 'SUBSCRIPTIONS.REACTIVATE',
    });
    if (!confirmed) return;
    this.service.reactivatePlan(plan.id).subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant('SUBSCRIPTIONS.REACTIVATED', { name: plan.name }),
        );
        this.refresh();
      },
      error: (err: HttpErrorResponse) =>
        this.deactivateError.set(refusalReason(err) ?? 'SUBSCRIPTIONS.ERROR.REACTIVATE_FAILED'),
    });
  }

  startCreate(): void {
    this.editing.set(null);
    this.form.set({ ...FRESH_REQUEST });
    this.formError.set(null);
    this.formOpen.set(true);
  }

  startEdit(plan: SubscriptionPlan): void {
    this.editing.set(plan);
    this.form.set({
      name: plan.name,
      tierCode: plan.tierCode,
      description: plan.description ?? '',
      monthlyPriceCents: plan.monthlyPriceCents,
      currency: plan.currency,
      includedSeats: plan.includedSeats,
      featureKeys: plan.featureKeys,
      active: plan.active,
    });
    this.formError.set(null);
    this.formOpen.set(true);
  }

  cancelEdit(): void {
    this.editing.set(null);
    this.form.set({ ...FRESH_REQUEST });
    this.formError.set(null);
    this.formOpen.set(false);
  }

  submit(): void {
    const body = this.form();
    // QA D1358: name the blank fields, not a fixed list (the text passes the
    // template's translate pipe unchanged).
    // QA D1940: the banner names only the fields still blank, as they are filled.
    if (this.formMissing.check(this.host.nativeElement)) {
      return;
    }
    if (!body.currency?.trim()) return this.formError.set('PLATFORM_QA.CURRENCY');
    if (body.monthlyPriceCents < 0) return this.formError.set('PLATFORM_QA.PRICE');
    if (!Number.isInteger(body.includedSeats) || body.includedSeats < 1)
      return this.formError.set('PLATFORM_QA.SEATS');
    if (this.fractionDigits(body.currency) === 0 && body.monthlyPriceCents % HUNDREDTHS !== 0) {
      this.formError.set('SUBSCRIPTIONS.ERROR.WHOLE_UNITS');
      return;
    }
    this.formBusy.set(true);
    const target = this.editing();
    const obs = target ? this.service.updatePlan(target.id, body) : this.service.createPlan(body);
    obs
      .pipe(
        catchError((err: HttpErrorResponse) => {
          // The server's own reason (an unknown currency, a plan in use)
          // says what to fix; the generic text is the fallback.
          this.formError.set(refusalReason(err) ?? 'SUBSCRIPTIONS.ERROR.SAVE_FAILED');
          return of(null);
        }),
      )
      .subscribe((saved) => {
        this.formBusy.set(false);
        if (saved) {
          // QA CX-007: the form closes on a save, so the reader is told it worked.
          this.toast.success(
            this.translate.instant(target ? 'SUBSCRIPTIONS.UPDATED' : 'SUBSCRIPTIONS.CREATED', {
              name: body.name,
            }),
          );
          this.cancelEdit();
          this.refresh();
        }
      });
  }

  async deactivate(plan: SubscriptionPlan): Promise<void> {
    if (!plan.active) return;
    this.deactivateError.set(null);
    // QA CX-010: one click deactivated the plan.
    const confirmed = await this.confirm.ask({
      titleKey: 'SUBSCRIPTIONS.DEACTIVATE_CONFIRM',
      messageKey: 'SUBSCRIPTIONS.DEACTIVATE_CONFIRM_BODY',
      params: { name: plan.name },
      confirmKey: 'SUBSCRIPTIONS.DEACTIVATE',
    });
    if (!confirmed) return;
    this.service.deactivatePlan(plan.id).subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant('SUBSCRIPTIONS.DEACTIVATED', { name: plan.name }),
        );
        this.refresh();
      },
      // QA D850: a plan an organization still holds is refused (409) with
      // a reason naming how many; show it rather than a generic failure.
      error: (err: HttpErrorResponse) =>
        this.deactivateError.set(refusalReason(err) ?? 'SUBSCRIPTIONS.ERROR.DEACTIVATE_FAILED'),
    });
  }

  formatPrice(cents: number, currency: string): string {
    // QA D621: francs CFA read "F CFA" in every language.
    if ((currency || '').toUpperCase() === 'XOF') return formatCfa(cents / 100);
    try {
      return new Intl.NumberFormat(currentLocale(), { style: 'currency', currency }).format(
        cents / 100,
      );
    } catch {
      // An unknown ISO code would throw: keep the amount readable.
      return `${new Intl.NumberFormat(currentLocale(), { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(cents / 100)} ${currency}`;
    }
  }

  /** QA D865: the typed amount, in the currency's unit, stored in hundredths. */
  updatePrice(amount: number | string | null): void {
    const value = Number(amount);
    const hundredths = Number.isFinite(value)
      ? value < 0
        ? Math.min(-1, Math.round(value * HUNDREDTHS))
        : Math.round(value * HUNDREDTHS)
      : 0;
    this.updateForm('monthlyPriceCents', hundredths);
  }

  /** QA D621: the unit beside a typed amount — francs CFA read "F CFA", not "XOF". */
  currencyUnit(code: string | null | undefined): string {
    const upper = (code || '').toUpperCase();
    return upper === 'XOF' ? 'F CFA' : upper;
  }

  /** The currency's name in the reader's language ("franc CFA (BCEAO)"), or the code. */
  currencyLabel(code: string): string {
    try {
      const name = new Intl.DisplayNames([currentLocale()], { type: 'currency' }).of(code);
      return name && name !== code ? `${code} — ${name}` : code;
    } catch {
      return code;
    }
  }

  private fractionDigits(currency: string | undefined): number {
    try {
      return (
        new Intl.NumberFormat('en', {
          style: 'currency',
          currency: currency || 'XOF',
        }).resolvedOptions().maximumFractionDigits ?? 2
      );
    } catch {
      return 2;
    }
  }

  updateForm<K extends keyof SubscriptionPlanRequest>(
    key: K,
    value: SubscriptionPlanRequest[K],
  ): void {
    this.form.update((current) => ({ ...current, [key]: value }));
  }
}
