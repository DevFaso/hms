import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  catchError,
  exhaustMap,
  filter,
  finalize,
  of,
  startWith,
  Subject,
  switchMap,
  timer,
} from 'rxjs';

import { ToastService } from '../../core/toast.service';
import {
  WatchAgentName,
  WatchFinding,
  WatchFindingStatus,
  WatchFunctionName,
  WatchFunctionState,
  WatchOverview,
  WatchSeverity,
  WatchState,
} from '../../services/watch.model';
import { WatchService } from '../../services/watch.service';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { saveResponse } from '../../shared/download-file';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';

export const WATCH_REFRESH_MS = 5000;

const SEVERITIES: readonly WatchSeverity[] = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'];
const STATES: readonly WatchState[] = ['WORKING', 'CHECKING', 'ISSUE', 'NOT_USED'];
/** How many findings of a function its panel holds. */
const SHOWN = 3;
const PLACES: Readonly<Record<WatchFindingStatus, number>> = {
  CONFIRMED: 0,
  CHECKING: 1,
  REPORTED: 1,
  RESOLVED: 2,
  DISMISSED: 2,
};
const MARKS: Readonly<Record<WatchState, string>> = {
  WORKING: '✓',
  CHECKING: '?',
  ISSUE: '!',
  NOT_USED: '–',
};

interface Knot extends WatchFunctionState {
  mark: string;
  x: number;
  y: number;
  left: boolean;
  first: boolean;
}

interface AgentNode {
  name: WatchAgentName;
  x: number;
  state: WatchState;
}

interface Step {
  speaker: 'WATCH' | 'MAIN';
  textKey: string;
}

/**
 * The live watch: the main agent in the middle, a watch agent on each side with its functions, and the confirmed
 * findings by severity. Green is only said of a function somebody used today.
 */
@Component({
  selector: 'app-super-admin-watch',
  standalone: true,
  imports: [TranslateModule, DateTimePipe, KeyLabelPipe, ServerTimePipe],
  templateUrl: './watch.html',
  styleUrl: './watch.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WatchComponent {
  private readonly service = inject(WatchService);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);
  private readonly translate = inject(TranslateService);

  readonly overview = signal<WatchOverview | null>(null);
  readonly failed = signal(false);
  readonly busy = signal(false);
  readonly sheet = signal<WatchSeverity | 'ALL'>('ALL');
  /** Asks again at once and drops the answer still on its way, which may predate the change. */
  private readonly reload = new Subject<void>();
  private readonly picked = signal<WatchFunctionName | null>(null);

  readonly totals = computed(() =>
    STATES.map((state) => ({
      state,
      mark: MARKS[state],
      count: (this.overview()?.functions ?? []).filter((entry) => entry.state === state).length,
    })),
  );

  readonly knots = computed<Knot[]>(() => {
    const functions = this.overview()?.functions ?? [];
    return functions.map((entry) => {
      const siblings = functions.filter((other) => other.agent === entry.agent);
      const place = siblings.indexOf(entry);
      const left = entry.agent === 'PHARMACY';
      return {
        ...entry,
        mark: MARKS[entry.state],
        left,
        first: place === 0,
        x: left ? 12 : 88,
        y: 18 + place * 32,
      };
    });
  });

  readonly agents = computed<AgentNode[]>(() =>
    (['PHARMACY', 'BILLING'] as const).map((name) => {
      const states = this.knots()
        .filter((knot) => knot.agent === name)
        .map((knot) => knot.state);
      const state =
        (['ISSUE', 'CHECKING', 'WORKING'] as const).find((s) => states.includes(s)) ?? 'NOT_USED';
      return { name, x: name === 'PHARMACY' ? 31 : 69, state };
    }),
  );

  /** One line per state, so each colour is drawn once: function to agent, agent to main agent. */
  readonly edges = computed(() => {
    const agents = this.agents();
    return STATES.map((state) => ({
      state,
      path: [
        ...this.knots()
          .filter((knot) => knot.state === state)
          .map((knot) => `M${knot.x} ${knot.y}L${knot.left ? 31 : 69} 50`),
        ...agents.filter((agent) => agent.state === state).map((agent) => `M${agent.x} 50L50 50`),
      ].join(''),
    }));
  });

  /** The function chosen, else the first that needs attention, else the first. */
  readonly selected = computed<WatchFunctionState | null>(() => {
    const functions = this.overview()?.functions ?? [];
    return (
      functions.find((entry) => entry.function === this.picked()) ??
      functions.find((entry) => entry.state === 'ISSUE') ??
      functions.find((entry) => entry.state === 'CHECKING') ??
      functions[0] ??
      null
    );
  });

  /** The chosen function's findings: confirmed first, then the ones being checked, the most serious first. */
  private readonly reported = computed(() =>
    (this.overview()?.findings ?? [])
      .filter((finding) => finding.function === this.selected()?.function)
      .sort(
        (a, b) =>
          PLACES[a.status] - PLACES[b.status] ||
          SEVERITIES.indexOf(a.severity) - SEVERITIES.indexOf(b.severity) ||
          b.lastSeenAt.localeCompare(a.lastSeenAt),
      ),
  );

  readonly selectedFindings = computed(() => this.reported().slice(0, SHOWN));
  readonly notShown = computed(() => Math.max(0, this.reported().length - SHOWN));

  readonly sheets = computed(() =>
    (['ALL', ...SEVERITIES] as const).map((name) => ({
      name,
      count: this.confirmed().filter((finding) => name === 'ALL' || finding.severity === name)
        .length,
    })),
  );

  readonly rows = computed(() =>
    this.confirmed().filter(
      (finding) => this.sheet() === 'ALL' || finding.severity === this.sheet(),
    ),
  );

  private readonly confirmed = computed(() =>
    (this.overview()?.findings ?? [])
      .filter((finding) => finding.status === 'CONFIRMED')
      .sort((a, b) => SEVERITIES.indexOf(a.severity) - SEVERITIES.indexOf(b.severity)),
  );

  constructor() {
    this.reload
      .pipe(
        startWith(undefined),
        switchMap(() =>
          timer(0, WATCH_REFRESH_MS).pipe(
            filter(() => !document.hidden && this.overview()?.enabled !== false),
            exhaustMap(() => this.service.overview().pipe(catchError(() => of(null)))),
          ),
        ),
        takeUntilDestroyed(),
      )
      .subscribe((overview) => {
        this.failed.set(overview === null);
        if (overview) this.overview.set(overview);
      });
  }

  pick(name: WatchFunctionName): void {
    this.picked.set(name);
  }

  number(finding: WatchFinding): string {
    return `F-${String(finding.findingNumber ?? 0).padStart(3, '0')}`;
  }

  /** The technical address a developer looks the problem up by. */
  address(finding: WatchFinding): string {
    return `${finding.httpMethod} ${finding.route}`;
  }

  /** What was said about a finding so far, in order. */
  steps(finding: WatchFinding): Step[] {
    const steps: Step[] = [
      { speaker: 'WATCH', textKey: `WATCH.RULE.${finding.rule}` },
      { speaker: 'MAIN', textKey: 'WATCH.STEP.ASK' },
    ];
    if (finding.status === 'REPORTED') return steps;
    if (finding.status === 'CHECKING') {
      return [...steps, { speaker: 'WATCH', textKey: 'WATCH.STEP.UNDECIDED' }];
    }
    if (finding.status === 'DISMISSED') {
      return [
        ...steps,
        { speaker: 'WATCH', textKey: 'WATCH.STEP.GONE' },
        { speaker: 'MAIN', textKey: 'WATCH.STEP.DISMISSED' },
      ];
    }
    const failedOnce =
      finding.rule === 'SERVER_ERROR' && finding.severity === 'HIGH' && finding.occurrences === 1;
    return [
      ...steps,
      {
        speaker: 'WATCH',
        textKey: failedOnce ? 'WATCH.STEP.FAILED_ACTION' : 'WATCH.STEP.REPEATED',
      },
      { speaker: 'MAIN', textKey: `WATCH.STEP.${finding.status}` },
    ];
  }

  download(): void {
    if (this.busy()) return;
    this.busy.set(true);
    this.service
      .workbook()
      .pipe(finalize(() => this.busy.set(false)))
      .subscribe({
        next: (response) => saveResponse(response, 'HMS-findings.xlsx'),
        error: () => this.refused(),
      });
  }

  async resolve(finding: WatchFinding): Promise<void> {
    const agreed = await this.confirm.ask({
      titleKey: 'WATCH.RESOLVE_TITLE',
      messageKey: finding.referenceId ? 'WATCH.RESOLVE_RECORD_MESSAGE' : 'WATCH.RESOLVE_MESSAGE',
      params: { number: this.number(finding) },
      confirmKey: 'WATCH.RESOLVE',
      tone: 'primary',
    });
    if (!agreed || this.busy()) return;
    this.busy.set(true);
    this.service
      .resolve(finding.id)
      .pipe(finalize(() => this.busy.set(false)))
      .subscribe({
        next: () => this.reload.next(),
        error: () => this.refused(),
      });
  }

  private refused(): void {
    this.toast.error(this.translate.instant('WATCH.ACTION_ERROR'));
  }
}
