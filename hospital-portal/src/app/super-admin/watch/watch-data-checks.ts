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

interface AgentCard {
  agent: WatchAgentName;
  summary: DataSummary;
  /** Whether the requests the agent follows show no problem: only then is « requests fine, but… » true. */
  requestsFine: boolean;
  /** Records found by all its checks. */
  found: number;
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
      const found = own
        .filter((check) => check.state === 'FOUND')
        .reduce((sum, check) => sum + check.found, 0);
      const unknown = own.some((check) => check.state === 'NOT_RUN' || check.state === 'FAILED');
      return {
        agent,
        summary: this.summaryOf(found, unknown),
        requestsFine: !this.functions().some(
          (entry) =>
            entry.agent === agent && (entry.state === 'ISSUE' || entry.state === 'CHECKING'),
        ),
        found,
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
    if (card.summary !== 'FOUND') return `WATCH.DATA.SUMMARY.${card.summary}`;
    return card.requestsFine ? 'WATCH.DATA.SUMMARY.FOUND' : 'WATCH.DATA.SUMMARY.FOUND_TOO';
  }
}
