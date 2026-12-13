import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  input,
  signal,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { Subscription } from 'rxjs';

import { actionRoles } from '../../core/action-permissions';
import { RoleContextService } from '../../core/role-context.service';
import { EncounterResponse, isClosedEncounterStatus } from '../../services/encounter.service';
import { VitalSignResponse, VitalSignService } from '../../services/vital-sign.service';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { MeasurePipe } from '../../shared/pipes/measure.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';

type VitalsState = 'loading' | 'ready' | 'error';

/** The order screens the visit's detail opens, each on this visit and this patient. */
export interface EncounterOrderLink {
  testId: string;
  path: string;
  labelKey: string;
  icon: string;
}

/**
 * QA r97 (R97-05): the triage of a visit and the vital signs taken during it, in the visit's detail, with the
 * links that open a prescription, a lab order or an imaging order already on this visit and this patient.
 * The detail showed the visit's administrative fields only, so the doctor opening a triaged patient had to
 * leave for the nurse station to read the triage level and for the chart to read the vital signs.
 *
 * <p>A vital sign carries no visit: the ones shown are those recorded between the visit's arrival and its
 * checkout. Nobody records who triaged, so each set of vital signs names who recorded it.
 */
@Component({
  selector: 'app-encounter-triage-summary',
  standalone: true,
  imports: [RouterLink, TranslateModule, DateTimePipe, MeasurePipe, ServerTimePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './encounter-triage-summary.component.html',
  styleUrl: './encounter-triage-summary.component.scss',
})
export class EncounterTriageSummaryComponent {
  /** The most recent sets shown; a long stay has many more on the chart. */
  static readonly SHOWN = 5;
  private static readonly PAGE = 50;

  readonly encounter = input.required<EncounterResponse>();

  private readonly vitalService = inject(VitalSignService);
  private readonly roleContext = inject(RoleContextService);
  private readonly destroyRef = inject(DestroyRef);
  private pending?: Subscription;

  protected readonly state = signal<VitalsState>('loading');
  protected readonly vitals = signal<VitalSignResponse[]>([]);
  protected readonly shown = computed(() =>
    this.vitals().slice(0, EncounterTriageSummaryComponent.SHOWN),
  );
  protected readonly hidden = computed(() => this.vitals().length - this.shown().length);

  /** Only the roles `GET /patients/:id/vitals` admits read them; the others see the triage alone. */
  protected readonly readsVitals = computed(() =>
    this.roleContext.hasAnyActiveRole([...VitalSignService.READER_ROLES]),
  );

  protected readonly triaged = computed(() => {
    const e = this.encounter();
    return e.esiScore != null || !!e.triageTimestamp;
  });

  /** A closed visit takes no new order (the server refuses it), so none is offered. */
  protected readonly orderLinks = computed<EncounterOrderLink[]>(() => {
    if (isClosedEncounterStatus(this.encounter().status)) return [];
    const links: EncounterOrderLink[] = [];
    if (this.roleContext.hasAnyActiveRole(actionRoles('prescriptionCreate'))) {
      links.push({
        testId: 'encounter-order-prescription',
        path: '/prescriptions',
        labelKey: 'R97.ENCOUNTER.PRESCRIBE',
        icon: 'medication',
      });
    }
    if (this.roleContext.hasAnyActiveRole(actionRoles('labOrderCreate'))) {
      links.push({
        testId: 'encounter-order-lab',
        path: '/lab',
        labelKey: 'R97.ENCOUNTER.ORDER_LAB',
        icon: 'science',
      });
    }
    if (this.roleContext.hasAnyActiveRole(actionRoles('imagingOrderCreate'))) {
      links.push({
        testId: 'encounter-order-imaging',
        path: '/imaging',
        labelKey: 'R97.ENCOUNTER.ORDER_IMAGING',
        icon: 'radiology',
      });
    }
    return links;
  });

  /** What every order screen reads: open the form on this patient, linked to this visit. */
  protected readonly orderQuery = computed(() => {
    const e = this.encounter();
    return { new: '1', patientId: e.patientId, encounterId: e.id, hospitalId: e.hospitalId };
  });

  constructor() {
    effect(() => {
      const e = this.encounter();
      const reads = this.readsVitals();
      this.load(e, reads);
    });
    this.destroyRef.onDestroy(() => this.pending?.unsubscribe());
  }

  private load(e: EncounterResponse, reads: boolean): void {
    this.pending?.unsubscribe();
    this.vitals.set([]);
    const from = EncounterTriageSummaryComponent.startOf(e);
    const to = EncounterTriageSummaryComponent.endOf(e);
    if (!reads || !e.patientId || !from || to === null) {
      this.state.set('ready');
      return;
    }
    this.state.set('loading');
    this.pending = this.vitalService
      .list(e.patientId, {
        from,
        to,
        size: EncounterTriageSummaryComponent.PAGE,
      })
      .subscribe({
        next: (list) => {
          this.vitals.set(
            [...(list ?? [])].sort((a, b) =>
              (b.recordedAt ?? '').localeCompare(a.recordedAt ?? ''),
            ),
          );
          this.state.set('ready');
        },
        error: () => this.state.set('error'),
      });
  }

  /** The earliest moment of the visit the server knows: its arrival, else its date. */
  private static startOf(e: EncounterResponse): string | null {
    const candidates = [e.arrivalTimestamp, e.encounterDate].filter((v): v is string => !!v);
    return candidates.length ? candidates.sort((a, b) => a.localeCompare(b))[0] : null;
  }

  /**
   * Where the visit's window ends: its checkout; nothing yet for an open visit (`undefined`). A visit closed
   * with no checkout (left without being seen, cancelled) ends when it was last written; with neither, there is
   * no window to read (`null`), or a later visit's vital signs would be shown as this one's.
   */
  private static endOf(e: EncounterResponse): string | undefined | null {
    if (e.checkoutTimestamp) return e.checkoutTimestamp;
    if (!isClosedEncounterStatus(e.status)) return undefined;
    return e.updatedAt || null;
  }

  protected present(value: number | null | undefined): boolean {
    return value !== null && value !== undefined;
  }
}
