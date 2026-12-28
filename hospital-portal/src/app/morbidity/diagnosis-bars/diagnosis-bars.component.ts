import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';

import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { DiagnosisSlice } from '../morbidity.service';

/**
 * QA D4087: the name a row shows. A listed disease (`diseaseKey`) is named in the reader's
 * language, whatever ICD-10 spelling it was recorded under; any other row keeps its display.
 */
export function diseaseLabel(translate: TranslateService, slice: DiagnosisSlice): string {
  if (slice.diseaseKey) {
    const key = `MORBIDITY.DISEASE.${slice.diseaseKey}`;
    const name = translate.instant(key);
    if (name && name !== key) return name;
  }
  return slice.display;
}

/**
 * Ranked horizontal bars for a set of diagnoses.
 *
 * <p>Deliberately NOT an SVG chart. The sparkline next door is SVG
 * because it shows a shape with no labels; this shows LABELLED, ordered
 * magnitudes, which an ordered list renders better — the diagnosis names
 * wrap naturally at narrow widths, and the counts are real text a screen
 * reader reads in order without any aria plumbing.
 *
 * <p>The bars themselves are `aria-hidden` decoration over that list:
 * the number beside each bar is the accessible value, so nothing has to
 * be announced through a translated aria-label built by concatenation
 * (the trap PR #357 hit on the sparkline).
 *
 * <p>Widths are relative to the LARGEST count in the set, not to the
 * total, so the ranking stays legible when one diagnosis dominates —
 * which for a malaria-endemic deployment is the normal case, not the
 * exception.
 */
@Component({
  selector: 'app-diagnosis-bars',
  standalone: true,
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './diagnosis-bars.component.html',
  styleUrl: './diagnosis-bars.component.scss',
})
export class DiagnosisBarsComponent {
  private readonly translate = inject(TranslateService);
  slices = input.required<DiagnosisSlice[]>();
  /** Bar fill colour, so the network chart and per-hospital cards can differ. */
  color = input<string>('var(--dx-bar, #0e7c6b)');
  /** Compact mode for the per-hospital cards. */
  compact = input<boolean>(false);

  /** Largest count in the set — the 100% reference for every bar. */
  private readonly max = computed<number>(() => {
    const counts = this.slices().map((s) => s.count);
    return counts.length > 0 ? Math.max(...counts) : 0;
  });

  /** Bar width as a percentage of the largest count. Zero-safe. */
  widthPercent(count: number): number {
    const max = this.max();
    // A count of zero is no bar at all: its « 0 » is the text beside it.
    if (max <= 0 || count <= 0) return 0;
    // Floor at a visible sliver so a count of 1 beside a count of 400
    // still reads as a bar rather than as nothing at all.
    return Math.max((count / max) * 100, 1.5);
  }

  /** Stable track key — a listed disease, else its ICD code, else the display text. */
  trackKey(slice: DiagnosisSlice): string {
    return slice.rowId ?? slice.diseaseKey ?? slice.code ?? slice.display;
  }

  /** QA D4087: the row's name (a listed disease in the reader's language). */
  label(slice: DiagnosisSlice): string {
    return diseaseLabel(this.translate, slice);
  }

  /** QA D4087: every code counted in the row; a row of one code shows that code. */
  codes(slice: DiagnosisSlice): string[] {
    if (slice.codes && slice.codes.length > 0) return slice.codes;
    return slice.code ? [slice.code] : [];
  }
}
