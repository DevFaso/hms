import {
  ChangeDetectionStrategy,
  Component,
  OnDestroy,
  OnInit,
  ViewChild,
  ViewEncapsulation,
  inject,
  signal,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Subscription } from 'rxjs';

// FullCalendar 7: the plugins are entrypoints of the Angular wrapper (the
// separate @fullcalendar/daygrid|timegrid|interaction packages ended at 6.x),
// the types come from the wrapper (core was renamed `fullcalendar`), the
// callback arg types were renamed *Arg -> *Info, and the look is a theme
// plugin plus its stylesheet (see appointment-calendar.component.scss).
import {
  CalendarOptions,
  DateClickInfo,
  EventClickInfo,
  EventInput,
  EventSourceFuncInfo,
  FullCalendarComponent,
  FullCalendarModule,
  LocaleInput,
} from '@fullcalendar/angular';
import dayGridPlugin from '@fullcalendar/angular/daygrid';
import timeGridPlugin from '@fullcalendar/angular/timegrid';
import interactionPlugin from '@fullcalendar/angular/interaction';
import listPlugin from '@fullcalendar/angular/list';
import classicThemePlugin from '@fullcalendar/angular/themes/classic';

import {
  AppointmentCalendarEvent,
  AppointmentCalendarService,
} from '../../services/appointment-calendar.service';
import { StaffService, StaffResponse } from '../../services/staff.service';
import { RoleContextService } from '../../core/role-context.service';
import { EnumLabelService } from '../../core/enum-label.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { storedLang, SupportedLang } from '../../shared/i18n/app-locale';

type State = 'idle' | 'loading' | 'ready' | 'error';

/**
 * QA D4224 (round 81): which appointments the grid shows, by status. `ALL`
 * (the default) keeps the cancelled and absent ones on screen, drawn apart
 * from those that hold a slot; `ACTIVE` hides both.
 */
type StatusFilter = 'ALL' | 'ACTIVE' | 'CANCELLED' | 'NO_SHOW';

const STATUS_FILTERS: readonly StatusFilter[] = ['ALL', 'ACTIVE', 'CANCELLED', 'NO_SHOW'];

/** Where the status filter is remembered, per browser. */
const STATUS_FILTER_STORAGE_KEY = 'hms.appointmentCalendar.statusFilter';

/**
 * QA D4224 (round 81): the statuses drawn apart from an appointment that
 * holds its slot. Each gets a class (see the stylesheet), an event colour,
 * and its translated status in front of the title, so the difference never
 * rests on colour alone (WCAG 1.4.1). Every other status keeps the plain look.
 */
const DISTINCT_STATUS: Readonly<
  Record<string, { className: string; color: string; contrastColor: string }>
> = {
  CANCELLED: {
    className: 'cal-event cal-event--cancelled',
    color: 'var(--cal-event-cancelled)',
    contrastColor: 'var(--cal-event-muted-contrast)',
  },
  NO_SHOW: {
    className: 'cal-event cal-event--no-show',
    color: 'var(--cal-event-no-show)',
    contrastColor: 'var(--cal-event-muted-contrast)',
  },
  COMPLETED: {
    className: 'cal-event cal-event--completed',
    color: 'var(--cal-event-completed)',
    contrastColor: 'var(--cal-event-muted-contrast)',
  },
};

/**
 * FullCalendar's locale for each portal language, loaded on demand so only
 * the one in use is downloaded. English is built in. Imported from
 * `fullcalendar` itself: the wrapper's `@fullcalendar/angular/locales/*`
 * export is broken in 7.1.1 (it maps to locales/*.mjs files the package
 * does not ship).
 */
const FULLCALENDAR_LOCALES: Partial<Record<SupportedLang, () => Promise<LocaleInput>>> = {
  fr: () => import('fullcalendar/locales/fr').then((m) => m.default),
  es: () => import('fullcalendar/locales/es').then((m) => m.default),
};

/**
 * Cadence-style visual scheduling grid for appointments. Wraps
 * FullCalendar with a free-tier feature set (timeGrid + dayGrid +
 * interaction) and adds a provider-filter dropdown so a single-
 * provider view substitutes for the Premium "resource-timeline" plan.
 *
 * <p>Click an event → navigate to {@code /appointments/:id}.
 * Click an empty slot → navigate to {@code /appointments/new} with the
 * date (and, for a timed slot, the start time) in the query string. The
 * form does not read them yet (tasklist.md, Standing platform debt).
 */
@Component({
  selector: 'app-appointment-calendar',
  standalone: true,
  imports: [FormsModule, RouterLink, TranslateModule, FullCalendarModule, EnumLabelPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="cal-page" data-testid="appointment-calendar">
      <header class="cal-page__header">
        <div>
          <h1 class="page-title">{{ 'APPOINTMENT_CALENDAR.TITLE' | translate }}</h1>
          <p class="page-subtitle">{{ 'APPOINTMENT_CALENDAR.SUBTITLE' | translate }}</p>
        </div>
        <div class="cal-page__actions">
          <a class="btn-secondary" routerLink="/appointments">
            {{ 'APPOINTMENT_CALENDAR.BACK_TO_LIST' | translate }}
          </a>
        </div>
      </header>

      <div class="cal-page__filters">
        <div class="cal-page__filter">
          <label for="provider-filter">{{
            'APPOINTMENT_CALENDAR.FILTER_PROVIDER' | translate
          }}</label>
          <select
            id="provider-filter"
            class="filter-select"
            [ngModel]="selectedStaffId"
            (ngModelChange)="onProviderChange($event)"
            data-testid="appointment-calendar-provider"
          >
            <option [ngValue]="''">{{ 'APPOINTMENT_CALENDAR.ALL_PROVIDERS' | translate }}</option>
            @for (s of providers(); track s) {
              <option [ngValue]="s.id">
                {{ s.name }}
              </option>
            }
          </select>
        </div>

        <!-- QA D4224 (round 81): narrows the appointments already loaded, by
             status; nothing is fetched again. -->
        <div class="cal-page__filter">
          <label for="status-filter">{{ 'APPOINTMENT_CALENDAR.FILTER_STATUS' | translate }}</label>
          <select
            id="status-filter"
            class="filter-select"
            [ngModel]="statusFilter()"
            (ngModelChange)="onStatusFilterChange($event)"
            data-testid="appointment-calendar-status"
          >
            <option value="ALL">{{ 'APPOINTMENT_CALENDAR.STATUS_ALL' | translate }}</option>
            <option value="ACTIVE">{{ 'APPOINTMENT_CALENDAR.STATUS_ACTIVE' | translate }}</option>
            <option value="CANCELLED">
              {{ 'APPOINTMENT_CALENDAR.STATUS_CANCELLED_ONLY' | translate }}
            </option>
            <option value="NO_SHOW">
              {{ 'APPOINTMENT_CALENDAR.STATUS_NO_SHOW_ONLY' | translate }}
            </option>
          </select>
        </div>
      </div>

      <!-- Always present and of fixed height, so the grid never moves when
           a fetch starts or ends; role=status is a polite live region. -->
      <p class="cal-page__status" role="status">
        @if (state() === 'loading') {
          <span data-testid="appointment-calendar-loading">{{
            'APPOINTMENT_CALENDAR.LOADING' | translate
          }}</span>
        }
      </p>

      @if (state() === 'error') {
        <p class="cal-page__error" role="alert" data-testid="appointment-calendar-error">
          {{ 'APPOINTMENT_CALENDAR.ERROR' | translate }}
          @if (calendarOptions()) {
            <button
              type="button"
              class="btn-secondary"
              data-testid="appointment-calendar-retry"
              (click)="retry()"
            >
              {{ 'COMMON.RETRY' | translate }}
            </button>
          }
        </p>
      }

      @if (calendarOptions(); as opts) {
        <full-calendar [options]="opts" data-testid="appointment-calendar-grid" />

        <!-- QA D4224 (round 81): what each event style means. The swatches
             carry the very classes the events do, so the two cannot drift. -->
        <div class="cal-page__legend" data-testid="appointment-calendar-legend">
          <h2 class="cal-page__legend-title" id="cal-legend-title">
            {{ 'APPOINTMENT_CALENDAR.LEGEND' | translate }}
          </h2>
          <ul class="cal-page__legend-list" aria-labelledby="cal-legend-title">
            <li>
              <span class="cal-legend-swatch" aria-hidden="true"></span>
              {{ 'APPOINTMENT_CALENDAR.LEGEND_ACTIVE' | translate }}
            </li>
            <li>
              <span class="cal-legend-swatch cal-event--completed" aria-hidden="true"></span>
              {{ 'COMPLETED' | enumLabel: 'appointmentStatus' }}
            </li>
            <li>
              <span class="cal-legend-swatch cal-event--cancelled" aria-hidden="true"></span>
              <span class="cal-legend-struck">{{
                'CANCELLED' | enumLabel: 'appointmentStatus'
              }}</span>
            </li>
            <li>
              <span class="cal-legend-swatch cal-event--no-show" aria-hidden="true"></span>
              <span class="cal-legend-struck">{{
                'NO_SHOW' | enumLabel: 'appointmentStatus'
              }}</span>
            </li>
          </ul>
        </div>
      }
    </section>
  `,
  // FullCalendar renders its DOM outside Angular's renderer, so emulated
  // encapsulation could never reach it: the page's own rules are scoped
  // under .cal-page, and the theme tokens sit on :root (see the stylesheet).
  encapsulation: ViewEncapsulation.None,
  styleUrl: './appointment-calendar.component.scss',
})
export class AppointmentCalendarComponent implements OnInit, OnDestroy {
  protected readonly state = signal<State>('idle');
  protected readonly providers = signal<StaffResponse[]>([]);
  protected selectedStaffId = '';
  /** QA D4224 (round 81): the status filter; everything is shown by default. */
  protected readonly statusFilter = signal<StatusFilter>(readStoredStatusFilter());

  private readonly calendarSvc = inject(AppointmentCalendarService);
  private readonly staffSvc = inject(StaffService);
  private readonly roleContext = inject(RoleContextService);
  private readonly router = inject(Router);
  private readonly translate = inject(TranslateService);
  private readonly enumLabels = inject(EnumLabelService);

  private inFlight?: Subscription;
  private destroyed = false;
  /** Set by a failed fetch: the next view change must fetch even inside a loaded range. */
  private retryOnNextView = false;
  /**
   * QA D5005 (r82): a week of seven time columns squeezed into a phone made every
   * appointment a 30-px chip with no name. On a narrow screen the calendar opens on
   * the week as a list (time and patient on one line) and offers the list and the
   * day; crossing the breakpoint switches between the two layouts.
   */
  private narrow = isNarrowScreen();
  /** The phone-width query, listened to while the page is open. */
  private narrowQuery: MediaQueryList | null = null;
  private readonly onNarrowChange = (): void => this.applyWidth();

  @ViewChild(FullCalendarComponent) private calendar?: FullCalendarComponent;

  /** Null until the locale is in: the calendar never renders in English first. */
  protected readonly calendarOptions = signal<CalendarOptions | null>(null);

  ngOnInit(): void {
    const hid = this.roleContext.effectiveHospitalIdForRequest();
    if (!hid) {
      this.state.set('error');
      return;
    }
    this.staffSvc.list(hid).subscribe({
      next: (s) => this.providers.set((s ?? []).filter((p) => isProvider(p))),
      error: () => this.providers.set([]),
    });
    // Same source as LOCALE_ID: the language is fixed for the page's life
    // (switching it reloads). A locale chunk that fails to load leaves the
    // calendar in English rather than not there at all. The page shows its
    // loading cue meanwhile, not a blank space.
    this.state.set('loading');
    this.watchWidth();
    const loadLocale = FULLCALENDAR_LOCALES[storedLang()];
    const locale: Promise<LocaleInput | null> = loadLocale
      ? loadLocale().catch(() => null)
      : Promise.resolve(null);
    void locale.then((l) => {
      // The page may be gone by the time the locale chunk arrives.
      if (!this.destroyed) {
        this.calendarOptions.set(this.buildOptions(hid, l));
      }
    });
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.narrowQuery?.removeEventListener('change', this.onNarrowChange);
    this.inFlight?.unsubscribe();
  }

  protected onProviderChange(staffId: string): void {
    // Store the pick here rather than rely on a [(ngModel)] listener having
    // run first. Then empty the grid so the previous provider's patients
    // are never shown under the new filter, even if the refetch fails, and
    // fetch the unchanged range again.
    this.selectedStaffId = staffId;
    const api = this.calendar?.getApi();
    api?.removeAllEvents();
    api?.refetchEvents();
  }

  /**
   * QA D4224 (round 81): shows or hides the events already in the grid; the
   * range is not fetched again. The pick is remembered for the next visit
   * when the browser allows it.
   */
  protected onStatusFilterChange(filter: StatusFilter): void {
    this.statusFilter.set(filter);
    try {
      localStorage.setItem(STATUS_FILTER_STORAGE_KEY, filter);
    } catch {
      // Storage refused (private window, blocked site data): the filter
      // still applies for this visit.
    }
    for (const event of this.calendar?.getApi().getEvents() ?? []) {
      const status = (event.extendedProps as { status?: string | null }).status;
      event.setProp('display', displayFor(status, filter));
    }
  }

  protected retry(): void {
    this.calendar?.getApi().refetchEvents();
  }

  private layoutFor(narrow: boolean): Pick<CalendarOptions, 'headerToolbar' | 'footerToolbar'> {
    return narrow
      ? {
          headerToolbar: { left: 'prev,next', center: 'title', right: 'today' },
          footerToolbar: { center: 'listWeek,timeGridDay' },
        }
      : {
          headerToolbar: {
            left: 'prev,next today',
            center: 'title',
            right: 'dayGridMonth,timeGridWeek,timeGridDay',
          },
          footerToolbar: false,
        };
  }

  private watchWidth(): void {
    try {
      this.narrowQuery = window.matchMedia?.(NARROW_CALENDAR_QUERY) ?? null;
      this.narrowQuery?.addEventListener('change', this.onNarrowChange);
    } catch {
      this.narrowQuery = null;
    }
  }

  private applyWidth(): void {
    const narrow = isNarrowScreen();
    if (narrow === this.narrow) return;
    this.narrow = narrow;
    const api = this.calendar?.getApi();
    if (!api) return;
    const layout = this.layoutFor(narrow);
    api.setOption('headerToolbar', layout.headerToolbar);
    api.setOption('footerToolbar', layout.footerToolbar);
    api.changeView(narrow ? NARROW_VIEW : WIDE_VIEW);
  }

  private buildOptions(hid: string, locale: LocaleInput | null): CalendarOptions {
    return {
      plugins: [classicThemePlugin, dayGridPlugin, timeGridPlugin, listPlugin, interactionPlugin],
      locale: locale ?? 'en',
      initialView: this.narrow ? NARROW_VIEW : WIDE_VIEW,
      ...this.layoutFor(this.narrow),
      // The list view's empty week, in the reader's language.
      noEventsText: this.translate.instant('APPOINTMENT_CALENDAR.NO_APPOINTMENTS'),
      weekends: true,
      nowIndicator: true,
      height: 'auto',
      allDaySlot: false,
      // QA D4237 (round 81): the time grid's screen-reader label. No
      // FullCalendar locale sets it, so it stayed the English "Timed".
      timedText: this.translate.instant('APPOINTMENT_CALENDAR.TIMED_SLOTS'),
      slotMinTime: '06:00:00',
      slotMaxTime: '21:00:00',
      eventClick: (arg: EventClickInfo) => this.openAppointment(arg.event.id),
      dateClick: (arg: DateClickInfo) => this.openCreateForSlot(arg.date, arg.allDay),
      // A function source: FullCalendar calls it for every range it needs
      // (first render, navigation outside the loaded range) and on
      // refetchEvents(), so the filter and Retry share the one path.
      events: (info, success, failure) => this.fetchEvents(hid, info, success, failure),
      // Lazy fetching (the default) reuses a loaded range, and FullCalendar
      // counts a FAILED fetch as loaded: Week -> Day after an error would
      // never ask again. So after a failure, the next view change refetches.
      datesSet: () => {
        // Only when FullCalendar did not just ask by itself (a range it had not
        // loaded): refetching then would send the same request twice.
        if (this.retryOnNextView && (!this.inFlight || this.inFlight.closed)) {
          this.retryOnNextView = false;
          this.calendar?.getApi().refetchEvents();
        }
      },
      // Every failed fetch lands here (handling it also stops FullCalendar
      // logging "Unhandled event source error"). The grid is emptied: after
      // a failure nothing on screen can be trusted to match the filter.
      eventSourceFailure: () => {
        this.state.set('error');
        this.retryOnNextView = true;
        this.calendar?.getApi().removeAllEvents();
      },
    };
  }

  private fetchEvents(
    hid: string,
    info: EventSourceFuncInfo,
    success: (events: EventInput[]) => void,
    failure: (error: Error) => void,
  ): void {
    // A newer fetch supersedes an older one (FullCalendar ignores the stale
    // answer anyway); dropping the subscription also stops its side effects.
    this.inFlight?.unsubscribe();
    this.state.set('loading');
    const from = toIsoDate(info.start);
    const to = toIsoDate(addDays(info.end, -1)); // FullCalendar's end is exclusive
    this.inFlight = this.calendarSvc
      .getRange(hid, from, to, this.selectedStaffId || undefined)
      .subscribe({
        next: (rows) => {
          const events: EventInput[] = (rows ?? []).map((r: AppointmentCalendarEvent) =>
            this.toEventInput(r),
          );
          this.state.set('ready');
          this.retryOnNextView = false;
          success(events);
        },
        error: (err: unknown) => failure(toError(err)),
      });
  }

  /**
   * One appointment as FullCalendar draws it, in every view (month, week and
   * day share the event). QA D4224 (round 81): a cancelled, absent or
   * completed one carries its own class and colours and its translated status
   * in front of the title (« Annulé — Adama … »), and the status filter in
   * force decides whether it is displayed.
   */
  private toEventInput(r: AppointmentCalendarEvent): EventInput {
    const distinct = r.status ? DISTINCT_STATUS[r.status] : undefined;
    const event: EventInput = {
      id: r.id,
      title: r.title,
      start: r.start,
      end: r.end,
      display: displayFor(r.status, this.statusFilter()),
      extendedProps: {
        status: r.status,
        reason: r.reason,
        patientId: r.patientId,
        resourceId: r.resourceId,
        resourceName: r.resourceName,
      },
    };
    if (distinct) {
      event.title = this.translate.instant('APPOINTMENT_CALENDAR.EVENT_TITLE_WITH_STATUS', {
        status: this.enumLabels.transform(r.status, 'appointmentStatus'),
        title: r.title,
      });
      event.className = distinct.className;
      event.color = distinct.color;
      event.contrastColor = distinct.contrastColor;
    }
    return event;
  }

  private openAppointment(id: string): void {
    if (!id) return;
    this.router.navigate(['/appointments', id]);
  }

  private openCreateForSlot(date: Date, allDay: boolean): void {
    // A month-view day cell is all-day: its Date is midnight, which is not a
    // time anyone picked, so only the date goes along.
    const queryParams: Record<string, string> = { date: toIsoDate(date) };
    if (!allDay) queryParams['time'] = toIsoTime(date);
    this.router.navigate(['/appointments/new'], { queryParams });
  }
}

/** QA D5005 (r82): below this width the calendar is a list (or one day), never a 7-column week. */
export const NARROW_CALENDAR_QUERY = '(max-width: 640px)';
export const NARROW_VIEW = 'listWeek';
export const WIDE_VIEW = 'timeGridWeek';

/** Whether the screen is a phone's (false where matchMedia is unavailable). */
export function isNarrowScreen(): boolean {
  try {
    return typeof window !== 'undefined' && !!window.matchMedia?.(NARROW_CALENDAR_QUERY).matches;
  } catch {
    return false;
  }
}

/** The status filter last picked in this browser, or `ALL`. */
function readStoredStatusFilter(): StatusFilter {
  try {
    const stored = localStorage.getItem(STATUS_FILTER_STORAGE_KEY);
    return STATUS_FILTERS.find((f) => f === stored) ?? 'ALL';
  } catch {
    return 'ALL';
  }
}

/**
 * FullCalendar's `display` for an appointment under a status filter: `auto`
 * draws it, `none` keeps it loaded but off the grid. QA D4224 (round 81).
 */
function displayFor(status: string | null | undefined, filter: StatusFilter): 'auto' | 'none' {
  const dropped = status === 'CANCELLED' || status === 'NO_SHOW';
  let shown = true;
  if (filter === 'ACTIVE') shown = !dropped;
  else if (filter !== 'ALL') shown = status === filter;
  return shown ? 'auto' : 'none';
}

/**
 * An Error for FullCalendar's failure callback that keeps what went wrong.
 * An HttpErrorResponse is not an Error, and String() of it is
 * "[object Object]"; its message (or status) is, and the original stays as
 * the cause.
 */
function toError(err: unknown): Error {
  if (err instanceof Error) return err;
  const { message, status } = (err ?? {}) as { message?: unknown; status?: unknown };
  let text = String(err);
  if (typeof message === 'string' && message) text = message;
  else if (typeof status === 'number') text = `HTTP ${status}`;
  return new Error(text, { cause: err });
}

function isProvider(s: StaffResponse): boolean {
  // Best-effort role filter — staff with an explicit role flag for the
  // common ordering roles. Falls back to surfacing everyone if no role
  // info is available so admins can pick from the full list.
  const role =
    (s as unknown as { roleCode?: string; jobTitle?: string }).roleCode ??
    (s as unknown as { jobTitle?: string }).jobTitle ??
    '';
  if (!role) return true;
  const r = role.toUpperCase();
  return (
    r.includes('DOCTOR') ||
    r.includes('NURSE') ||
    r.includes('MIDWIFE') ||
    r.includes('SURGEON') ||
    r.includes('PROVIDER')
  );
}

function toIsoDate(d: Date): string {
  const yyyy = d.getFullYear();
  const mm = String(d.getMonth() + 1).padStart(2, '0');
  const dd = String(d.getDate()).padStart(2, '0');
  return `${yyyy}-${mm}-${dd}`;
}

function toIsoTime(d: Date): string {
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  return `${hh}:${mm}`;
}

function addDays(d: Date, n: number): Date {
  const out = new Date(d);
  out.setDate(out.getDate() + n);
  return out;
}
