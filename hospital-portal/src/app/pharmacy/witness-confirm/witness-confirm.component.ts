import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  Injector,
  OnChanges,
  SimpleChanges,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Observable, map } from 'rxjs';

import {
  PharmacyService,
  StockWitnessCandidate,
  WitnessConfirmation,
} from '../../services/pharmacy.service';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { serverDateOrInstant } from '../../shared/date-utils';

/**
 * QA D2679 (r65 → r77): the witness of a controlled-drug movement was a name picked in a list, and never did
 * anything. Under every witness picker of the pharmacy, the witness now confirms THEMSELVES: their own password,
 * or the code of their authenticator when they have one, typed on the screen of the colleague recording the
 * movement. The server keeps the confirmation a few minutes and refuses a controlled movement that names a
 * witness who has not confirmed, so this component is where the second person acts, never the only gate.
 *
 * <p>`witness-confirm.test.mjs` keeps it under every witness picker.
 */
@Component({
  selector: 'app-witness-confirm',
  standalone: true,
  imports: [DateTimePipe, TranslatePipe, ServerTimePipe, SubmitGuardDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './witness-confirm.component.html',
  styles: `
    :host {
      display: block;
    }
    .witness-confirm-row {
      display: flex;
      flex-wrap: wrap;
      gap: 0.5rem;
      align-items: center;
    }
    .witness-confirm-row input {
      flex: 1 1 12rem;
      min-width: 0;
    }
    .witness-confirmed {
      display: inline-flex;
      align-items: center;
      gap: 0.25rem;
      margin: 0.25rem 0 0;
      color: var(--success-text, #166534);
      font-weight: 600;
    }
  `,
})
export class WitnessConfirmComponent implements OnChanges {
  private selection = 0;

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['witnessId']) {
      this.selection++;
      this.clearExpiry();
      this.lastConfirmation.set(null);
      this.secret.set('');
      this.confirming.set(false);
    }
  }

  /** The colleague picked as the witness, or nothing yet. */
  readonly witnessId = input<string | null | undefined>(null);
  readonly candidates = input<readonly StockWitnessCandidate[]>([]);
  /** Makes the field's id unique on a page that holds several witness pickers. */
  readonly fieldId = input.required<string>();
  /** Told when the witness has confirmed (the form may then record the movement). */
  readonly confirmed = output<WitnessConfirmation>();
  /** QA R97-28: told when a confirmation on screen has run out, so the form asks for it again. */
  readonly expired = output<void>();
  /**
   * QA R97-28: the call that confirms, when the witness is not the pharmacy's (the bedside witness of a
   * controlled dose). Left out, the pharmacy's own confirmation is called.
   */
  readonly confirmWith = input<
    ((witnessId: string, secret: string) => Observable<WitnessConfirmation | null>) | null
  >(null);
  /** At the bedside the sentence under the field says « the dose »; at the pharmacy « the movement ». */
  readonly bedside = input(false);
  readonly adjustment = input(false);

  /** Resolved only when the pharmacy's confirmation is the one called. */
  private readonly injector = inject(Injector);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  /** Ends the confirmation on screen when the server's does: `Date.now()` alone is read only once. */
  private expiryTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.clearExpiry());
  }

  /** What the witness is typing; a signal, so clearing it clears the field at once. */
  protected readonly secret = signal('');
  protected readonly confirming = signal(false);
  private readonly lastConfirmation = signal<WitnessConfirmation | null>(null);

  protected readonly candidate = computed(
    () => this.candidates().find((c) => c.userId === this.witnessId()) ?? null,
  );
  protected readonly usesCode = computed(() => this.candidate()?.confirmationMethod === 'TOTP');
  protected readonly unavailable = computed(
    () => this.candidate()?.confirmationMethod === 'UNAVAILABLE',
  );
  /** The confirmation that stands for the witness now picked; another witness confirms afresh. */
  protected readonly standing = computed(() => {
    const confirmation = this.lastConfirmation();
    if (!confirmation || confirmation.witnessedBy !== this.witnessId()) return null;
    return serverDateOrInstant(confirmation.expiresAt).getTime() > Date.now() ? confirmation : null;
  });

  /** The witness has confirmed and the confirmation is still good. */
  isConfirmed(): boolean {
    return this.standing() !== null;
  }

  confirm(): void {
    const witnessId = this.witnessId();
    if (!witnessId || this.confirming()) return;
    const ids = [this.fieldId()];
    // A blank field is refused by the button's submit guard, which names it; nothing is sent.
    if (!this.secret().trim()) return;
    refuseFields(this.host.nativeElement, [], ids, '');
    this.confirming.set(true);
    const call =
      this.confirmWith() ??
      ((id: string, secret: string) =>
        this.injector
          .get(PharmacyService)
          .confirmWitness(id, secret)
          .pipe(map((res) => res?.data ?? null)));
    const selection = this.selection;
    call(witnessId, this.secret()).subscribe({
      next: (confirmation) => {
        if (selection !== this.selection) return;
        this.confirming.set(false);
        this.secret.set('');
        this.lastConfirmation.set(confirmation);
        this.expireAt(confirmation);
        if (confirmation) this.confirmed.emit(confirmation);
      },
      error: (err: unknown) => {
        if (selection !== this.selection) return;
        this.confirming.set(false);
        // A refused secret is never kept on screen; the reason is said under the field.
        this.secret.set('');
        this.showServerRefusal(err);
      },
    });
  }

  /**
   * Review of #1369: a form left open past the confirmation's expiry kept saying « confirmed » and hid the field,
   * while the server refused the movement. At expiry the confirmation is dropped, so the field is asked again.
   */
  private expireAt(confirmation: WitnessConfirmation | null): void {
    this.clearExpiry();
    if (!confirmation) return;
    const left = serverDateOrInstant(confirmation.expiresAt).getTime() - Date.now();
    if (!(left > 0)) return;
    this.expiryTimer = setTimeout(() => {
      this.expiryTimer = null;
      if (this.lastConfirmation() === confirmation) {
        this.lastConfirmation.set(null);
        this.expired.emit();
      }
    }, left);
  }

  private clearExpiry(): void {
    if (this.expiryTimer !== null) {
      clearTimeout(this.expiryTimer);
      this.expiryTimer = null;
    }
  }

  /**
   * The server's own reason, under the field the witness is looking at: what it names for the secret or for
   * the choice of witness, else its message, else a translated fallback. Never a raw body.
   */
  private showServerRefusal(err: unknown): void {
    const fieldId = this.fieldId();
    const named = refusedFieldReasons(err, {
      secret: fieldId,
      witnessedBy: fieldId,
      witnessUserId: fieldId,
    });
    const reason =
      named[0]?.[1] ??
      refusalReason(err) ??
      this.translate.instant(
        this.adjustment() ? 'PHARMACY.SECOND_PERSON_FAILED' : 'PHARMACY.WITNESS_CONFIRM_FAILED',
      );
    refuseFields(this.host.nativeElement, [fieldId], [fieldId], reason);
  }
}
