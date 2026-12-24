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
import { FocusOnRenderDirective } from '../../shared/a11y/focus-on-render.directive';
import { ConfirmDialogComponent } from '../../shared/confirm-dialog/confirm-dialog.component';
import { saveResponse } from '../../shared/download-file';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { WatchDataChecksComponent, countOf } from './watch-data-checks';

export const WATCH_REFRESH_MS = 5000;
/** How long one sentence of the agents stays on the graph. */
export const WATCH_BEAT_MS = 2600;

const SEVERITIES: readonly WatchSeverity[] = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'];
const STATES: readonly WatchState[] = ['WORKING', 'CHECKING', 'ISSUE', 'NOT_USED'];
/** How many findings of a function its panel holds. */
const SHOWN = 3;
/**
 * Nothing at all, or one whole number of seven digits at most, alone or after « PR » or « # ». A « PR # » with no number
 * is neither: it is the start of one being typed, or a paste that lost its number.
 */
const PULL_REQUEST = /^\s*(?:(?:PR)?\s*#?\s*(\d{1,7})\s*)?$/i;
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

/** A place on the graph, in hundredths of its width and height. */
interface Point {
  x: number;
  y: number;
}

interface Knot extends WatchFunctionState, Point {
  mark: string;
  /** Its agent, where its line ends. */
  to: Point;
}

interface AgentNode extends Point {
  name: WatchAgentName;
  state: WatchState;
  /** Some of its functions were used today and work; nobody used the others. */
  partlyUsed: boolean;
}

const MAIN: Point = { x: 50, y: 50 };
/** The agents stand on both sides of the main agent, in turn, and their functions at the edges. */
const AGENT_X = [31, 69] as const;
const KNOT_X = [10, 90] as const;
/** The graph from its first row to its last, leaving room for the name under the last function. */
const FIRST_ROW = 6;
const ROWS_SPAN = 88;
/** A speaker this near the top has its sentence under it. */
const BUBBLE_BELOW = 40;

/** One sentence on the graph: who says it, and between which two places it travels. */
interface Line {
  speaker: WatchAgentName | 'MAIN';
  from: Point;
  to: Point;
  below: boolean;
  state: WatchState;
  function?: WatchFunctionName;
  textKey: string;
  params?: Record<string, unknown>;
}

/** Confirmed first, then the ones being checked; the most serious, then the latest. */
const byUrgency = (a: WatchFinding, b: WatchFinding): number =>
  PLACES[a.status] - PLACES[b.status] ||
  SEVERITIES.indexOf(a.severity) - SEVERITIES.indexOf(b.severity) ||
  b.lastSeenAt.localeCompare(a.lastSeenAt);

interface Step {
  speaker: 'WATCH' | 'MAIN';
  textKey: string;
  params?: Record<string, unknown>;
}

/**
 * The live watch: the main agent in the middle, the watch agents on both sides with their functions, and the confirmed
 * findings by severity. Green is only said of a function somebody used today.
 */
@Component({
  selector: 'app-super-admin-watch',
  standalone: true,
  imports: [
    ConfirmDialogComponent,
    FocusOnRenderDirective,
    TranslateModule,
    DateTimePipe,
    KeyLabelPipe,
    ServerTimePipe,
    WatchDataChecksComponent,
  ],
  templateUrl: './watch.html',
  styleUrl: './watch.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WatchComponent {
  private readonly service = inject(WatchService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);

  readonly overview = signal<WatchOverview | null>(null);
  readonly failed = signal(false);
  readonly busy = signal(false);
  /** The issue about to be marked as fixed, and the pull request typed for it. */
  readonly fixing = signal<WatchFinding | null>(null);
  readonly pullRequest = signal('');
  readonly sheet = signal<WatchSeverity | 'ALL'>('ALL');
  /** Whether the graph moves; someone who asked their device for less motion starts with it paused. */
  readonly moving = signal(!globalThis.matchMedia?.('(prefers-reduced-motion: reduce)').matches);
  private readonly beat = signal(0);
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

  /** The agents that have a function, in the order the server lists them. */
  private readonly names = computed<WatchAgentName[]>(() => [
    ...new Set((this.overview()?.functions ?? []).map((entry) => entry.agent)),
  ]);

  /**
   * Where everything stands: the agents on the two sides in turn, each side cut into one band per agent, and an
   * agent's functions spread over its band.
   */
  private readonly layout = computed(() => {
    const functions = this.overview()?.functions ?? [];
    const names = this.names();
    const agents: AgentNode[] = [];
    const knots: Knot[] = [];
    names.forEach((name, index) => {
      const side = index % 2;
      const onSide = Math.ceil((names.length - side) / 2);
      const band = ROWS_SPAN / onSide;
      const start = FIRST_ROW + Math.floor(index / 2) * band;
      const own = functions.filter((entry) => entry.agent === name);
      const states = own.map((entry) => entry.state);
      const agent: AgentNode = {
        name,
        x: AGENT_X[side],
        y: start + band / 2,
        state:
          (['ISSUE', 'CHECKING', 'WORKING'] as const).find((s) => states.includes(s)) ?? 'NOT_USED',
        partlyUsed: states.includes('WORKING') && states.includes('NOT_USED'),
      };
      agents.push(agent);
      own.forEach((entry, place) =>
        knots.push({
          ...entry,
          mark: MARKS[entry.state],
          x: KNOT_X[side],
          y: start + (band * (place + 0.5)) / own.length,
          to: agent,
        }),
      );
    });
    return { agents, knots };
  });

  /** What an agent with no issue says: only an agent whose every function was used says that all of it works. */
  private quietKey(agent: AgentNode): string {
    if (agent.state !== 'WORKING') {
      return 'WATCH.STEP.NOTHING_SEEN';
    }
    return agent.partlyUsed ? 'WATCH.STEP.PART_USED' : 'WATCH.STEP.ALL_GOOD';
  }

  /** How many records the agent's data checks found: « 50+ » when a check has more than it lists; null for none. */
  private dataFound(agent: WatchAgentName): string | null {
    const found = (this.overview()?.dataChecks ?? []).filter(
      (check) => check.agent === agent && check.state === 'FOUND',
    );
    const listed = found.reduce((sum, check) => sum + check.found, 0);
    return listed
      ? countOf(
          listed,
          found.some((check) => check.more),
        )
      : null;
  }

  /** In the order the server lists the functions. */
  readonly knots = computed<Knot[]>(() => {
    const functions = (this.overview()?.functions ?? []).map((entry) => entry.function);
    return [...this.layout().knots].sort(
      (a, b) => functions.indexOf(a.function) - functions.indexOf(b.function),
    );
  });

  readonly agents = computed<AgentNode[]>(() => this.layout().agents);

  /** The most functions on one side: what the height of the graph has to hold. */
  readonly graphRows = computed(() =>
    Math.max(
      ...[0, 1].map((side) => this.knots().filter((knot) => knot.x === KNOT_X[side]).length),
    ),
  );

  /** One line per state, so each colour is drawn once: function to agent, agent to main agent. */
  readonly edges = computed(() => {
    const agents = this.agents();
    return STATES.map((state) => ({
      state,
      path: [
        ...this.knots()
          .filter((knot) => knot.state === state)
          .map((knot) => `M${knot.x} ${knot.y}L${knot.to.x} ${knot.to.y}`),
        ...agents
          .filter((agent) => agent.state === state)
          .map((agent) => `M${agent.x} ${agent.y}L${MAIN.x} ${MAIN.y}`),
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
      .sort(byUrgency),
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

  /**
   * What the agents say to each other, in turn: each watch agent about its most pressing issue, with the main
   * agent's answers; an agent with no issue says so and the main agent takes note.
   */
  readonly script = computed<Line[]>(() => {
    const findings = (this.overview()?.findings ?? []).filter(
      (finding) => finding.status !== 'DISMISSED' && finding.status !== 'RESOLVED',
    );
    return this.agents().flatMap((agent) => {
      const line = (speaker: Line['speaker'], textKey: string, more: Partial<Line> = {}): Line => ({
        speaker,
        from: speaker === 'MAIN' ? MAIN : agent,
        to: speaker === 'MAIN' ? agent : MAIN,
        below: speaker !== 'MAIN' && agent.y < BUBBLE_BELOW,
        state: agent.state,
        textKey,
        ...more,
      });
      const top = findings.filter((finding) => finding.agent === agent.name).sort(byUrgency)[0];
      if (!top) {
        // Requests that all succeed do not make the records right: an agent whose data check found some says so. Only
        // an agent whose functions were used today can add that its requests succeed.
        const found = this.dataFound(agent.name);
        return [
          found
            ? line(
                agent.name,
                agent.state === 'WORKING' ? 'WATCH.STEP.DATA_FOUND' : 'WATCH.STEP.DATA_FOUND_ONLY',
                { params: { count: found } },
              )
            : line(agent.name, this.quietKey(agent)),
          line('MAIN', 'WATCH.STEP.NOTED'),
        ];
      }
      return this.steps(top).map((step) =>
        line(step.speaker === 'MAIN' ? 'MAIN' : agent.name, step.textKey, {
          params: step.params,
          function: top.function,
        }),
      );
    });
  });

  /** The sentence on the graph now. */
  readonly said = computed(() => {
    const script = this.script();
    return script.length ? { ...script[this.beat() % script.length], beat: this.beat() } : null;
  });

  constructor() {
    timer(WATCH_BEAT_MS, WATCH_BEAT_MS)
      .pipe(
        filter(() => this.moving() && !document.hidden),
        takeUntilDestroyed(),
      )
      .subscribe(() => this.beat.update((beat) => beat + 1));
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
    const once = finding.severity === 'HIGH' && finding.occurrences === 1;
    const failedOnce =
      once && (finding.rule === 'SERVER_ERROR' || finding.rule === 'DATABASE_REFUSAL');
    const brokeOnce = once && finding.rule === 'CHECK_FAILED';
    const burst = finding.rule === 'LOCKOUT_BURST';
    return [
      ...steps,
      {
        speaker: 'WATCH',
        textKey: this.checkedKey(failedOnce, brokeOnce, burst),
      },
      finding.fixedInPullRequest
        ? {
            speaker: 'MAIN',
            textKey: 'WATCH.STEP.RESOLVED_IN',
            params: { number: finding.fixedInPullRequest },
          }
        : { speaker: 'MAIN', textKey: `WATCH.STEP.${finding.status}` },
    ];
  }

  /** What the watch agent answers when a finding is confirmed. */
  private checkedKey(failedOnce: boolean, brokeOnce: boolean, burst: boolean): string {
    if (burst) return 'WATCH.STEP.BURST_SEEN';
    if (failedOnce) return 'WATCH.STEP.FAILED_ACTION';
    return brokeOnce ? 'WATCH.STEP.BROKE_ONCE' : 'WATCH.STEP.REPEATED';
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

  askFixed(finding: WatchFinding): void {
    this.pullRequest.set('');
    this.fixing.set(finding);
  }

  /**
   * A number only: nothing else can be typed there, so no name can. The field takes a whole number of seven digits at
   * most, alone or written « PR #1790 » or « #1790 »; anything else is refused and the field keeps what it held, so no
   * number is ever read out of a longer text, cut or rounded. No limit on the field itself: it would cut a pasted text
   * before it was read.
   */
  keepDigits(typed: string): string {
    const whole = PULL_REQUEST.exec(typed);
    if (whole) {
      this.pullRequest.set(whole[1] ?? '');
    }
    return this.pullRequest();
  }

  resolve(finding: WatchFinding): void {
    if (this.busy()) return;
    this.busy.set(true);
    this.service
      .resolve(finding.id, Number(this.pullRequest()) || null)
      .pipe(
        finalize(() => {
          this.busy.set(false);
          this.fixing.set(null);
        }),
      )
      .subscribe({
        next: () => this.reload.next(),
        error: () => this.refused(),
      });
  }

  private refused(): void {
    this.toast.error(this.translate.instant('WATCH.ACTION_ERROR'));
  }
}
