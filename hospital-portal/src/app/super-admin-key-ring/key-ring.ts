import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { refusalReason } from '../shared/refusal-reason';
import {
  FamilyUsage,
  KEY_RING_MAX_ROWS_DEFAULT,
  KEY_RING_MAX_ROWS_LIMIT,
  KeyRingFamily,
  KeyRingService,
  KeyUsageReport,
  ReEncryptionReport,
} from './key-ring.service';
import { injectUnreadableNumberCheck } from '../shared/forms/number-entry';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';

interface RingView {
  family: KeyRingFamily;
  titleKey: string;
  usage: FamilyUsage;
}

const RINGS: readonly { family: KeyRingFamily; titleKey: string }[] = [
  { family: 'FIELD', titleKey: 'KEY_RING.RING_FIELD' },
  { family: 'TOTP', titleKey: 'KEY_RING.RING_TOTP' },
];

/**
 * Super-admin key ring screen (docs/runbooks/key-rotation.md steps 2, 4 and 5): scan which key
 * ids the stored data names, and move values to the active key in bounded runs. Only key ids,
 * table and column names and counts are ever shown.
 */
@Component({
  selector: 'app-key-ring',
  standalone: true,
  imports: [NumberEntryDirective, DateTimePipe, FormsModule, ServerTimePipe, TranslatePipe],
  templateUrl: './key-ring.html',
  styleUrl: './key-ring.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class KeyRingComponent {
  /** Refuses a number field holding text the browser cannot read (shared/forms/number-entry.ts). */
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly service = inject(KeyRingService);
  private readonly confirmService = inject(ConfirmService);

  readonly maxLimit = KEY_RING_MAX_ROWS_LIMIT;

  readonly report = signal<KeyUsageReport | null>(null);
  readonly scanning = signal(false);
  readonly scanError = signal<string | null>(null);

  readonly maxRows = signal<number | null>(KEY_RING_MAX_ROWS_DEFAULT);
  readonly running = signal(false);
  readonly result = signal<ReEncryptionReport | null>(null);
  readonly runError = signal<string | null>(null);

  readonly rings = computed<RingView[]>(() => {
    const families = this.report()?.families ?? {};
    return RINGS.flatMap((ring) => {
      const usage = families[ring.family];
      return usage ? [{ ...ring, usage }] : [];
    });
  });

  readonly unsupportedMappings = computed(() => this.report()?.unsupportedMappings ?? []);

  readonly maxRowsValid = computed(() => {
    const value = this.maxRows();
    return (
      typeof value === 'number' &&
      Number.isInteger(value) &&
      value >= 1 &&
      value <= KEY_RING_MAX_ROWS_LIMIT
    );
  });

  scan(): void {
    if (this.scanning()) return;
    this.scanning.set(true);
    this.scanError.set(null);
    this.service.usage().subscribe({
      next: (report) => {
        this.report.set(report);
        this.scanning.set(false);
      },
      error: (err: unknown) => {
        this.scanError.set(refusalReason(err) ?? 'KEY_RING.SCAN_FAILED');
        this.scanning.set(false);
      },
    });
  }

  async reEncrypt(): Promise<void> {
    const rows = this.maxRows();
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers()) return;
    if (this.running() || !this.maxRowsValid() || rows === null) return;
    const confirmed = await this.confirmService.ask({
      titleKey: rows === 1 ? 'KEY_RING.CONFIRM_TITLE_ONE' : 'KEY_RING.CONFIRM_TITLE',
      messageKey: 'KEY_RING.CONFIRM_MESSAGE',
      params: { rows },
      confirmKey: 'KEY_RING.REENCRYPT',
    });
    if (!confirmed) return;
    this.running.set(true);
    this.runError.set(null);
    this.result.set(null);
    this.service.reEncrypt(rows).subscribe({
      next: (report) => {
        this.result.set(report);
        this.running.set(false);
      },
      error: (err: unknown) => {
        this.runError.set(refusalReason(err) ?? 'KEY_RING.RUN_FAILED');
        this.running.set(false);
      },
    });
  }

  /** The server's own refusal text is already words; otherwise the value is a translation key. */
  isKey(message: string): boolean {
    return message.startsWith('KEY_RING.');
  }

  outcomeKey(outcome: ReEncryptionReport['outcome']): string {
    return `KEY_RING.OUTCOME_${outcome}`;
  }
}
