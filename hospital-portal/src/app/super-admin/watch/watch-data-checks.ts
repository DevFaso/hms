import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';

import {
  WatchAgentName,
  WatchDataCheckState,
  WatchFunctionState,
} from '../../services/watch.model';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';

/**
 * How an agent's data stands. FOUND outranks NOT_RUN: records known to be wrong matter more than a check that did not
 * run. CLEAN is only said when every check of the agent ran and found nothing.
 */
export type DataSummary = 'FOUND' | 'NOT_RUN' | 'CLEAN';

/** A check lists 50 records at most: when it has more, the number shown is « 50+ », not a total it does not know. */
export function countOf(found: number, more: boolean): string {
  return more ? `${found}+` : `${found}`;
}

/**
 * How many records the checks of one agent found: a record that breaks two rules is one wrong record, not two.
 * « 50+ » when a check has more than it lists.
 */
export function recordsFound(checks: WatchDataCheckState[]): { count: number; shown: string } {
  const found = checks.filter((check) => check.state === 'FOUND');
  const ids = new Set(
    found.flatMap((check) => check.hospitals.flatMap((hospital) => hospital.recordIds)),
  );
  return {
    count: ids.size,
    shown: countOf(
      ids.size,
      found.some((check) => check.more),
    ),
  };
}

interface AgentCard {
  agent: WatchAgentName;
  summary: DataSummary;
  /**
   * Whether requests of the agent were seen to succeed today and none shows a problem: only then is « requests fine,
   * but… » true. An agent nobody used today, or one that follows no request, cannot say it.
   */
  requestsFine: boolean;
  /** Whether a check of the agent lists records for information: they are not wrong, and not counted in `found`. */
  noted: boolean;
  /** Distinct records found by all its checks: « 50+ » when a check has more than it lists, never a bare 50. */
  found: string;
  checks: WatchDataCheckState[];
}

/**
 * One card per agent: what it checks in the saved records, and what the last round found. A request can succeed and
 * leave a wrong record, so a card says three different things: nothing found, records found (with their ids, by
 * hospital), or not checked. Ids only: never a name.
 */
@Component({
  selector: 'app-watch-data-checks',
  standalone: true,
  imports: [TranslateModule, DateTimePipe, KeyLabelPipe, ServerTimePipe],
  templateUrl: './watch-data-checks.html',
  styleUrl: './watch-data-checks.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WatchDataChecksComponent {
  readonly checks = input.required<WatchDataCheckState[]>();
  readonly functions = input<WatchFunctionState[]>([]);

  /** The agents in the order the server lists their checks. */
  readonly cards = computed<AgentCard[]>(() => {
    const checks = this.checks();
    return [...new Set(checks.map((check) => check.agent))].map((agent) => {
      const own = checks.filter((check) => check.agent === agent);
      const found = recordsFound(own);
      const unknown = own.some(
        (check) => check.state === 'NOT_RUN' || check.state === 'FAILED' || check.state === 'OFF',
      );
      const followed = this.functions().filter((entry) => entry.agent === agent);
      return {
        agent,
        summary: this.summaryOf(found.count, unknown),
        requestsFine:
          followed.some((entry) => entry.state === 'WORKING') &&
          !followed.some((entry) => entry.state === 'ISSUE' || entry.state === 'CHECKING'),
        found: found.shown,
        noted: own.some((check) => check.state === 'NOTED'),
        checks: own,
      };
    });
  });

  private summaryOf(found: number, unknown: boolean): DataSummary {
    if (found > 0) return 'FOUND';
    return unknown ? 'NOT_RUN' : 'CLEAN';
  }

  /** What the card says first. */
  summaryKey(card: AgentCard): string {
    if (card.summary === 'CLEAN' && card.noted) return 'WATCH.DATA.SUMMARY.CLEAN_NOTED';
    if (card.summary !== 'FOUND') return `WATCH.DATA.SUMMARY.${card.summary}`;
    return card.requestsFine ? 'WATCH.DATA.SUMMARY.FOUND' : 'WATCH.DATA.SUMMARY.FOUND_TOO';
  }

  /** A check that names records: wrong ones, or ones listed for information. */
  lists(check: WatchDataCheckState): boolean {
    return check.state === 'FOUND' || check.state === 'NOTED';
  }

  countOf(check: WatchDataCheckState): string {
    return countOf(check.found, check.more);
  }
}
