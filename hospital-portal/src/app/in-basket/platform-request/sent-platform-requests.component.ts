import { ChangeDetectionStrategy, Component, OnInit, inject, output, signal } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { TranslateModule } from '@ngx-translate/core';

/** How far the platform got with a request (PlatformRequestService.Status). */
export type PlatformRequestStatus = 'SENT' | 'READ' | 'HANDLED';

/** One request the hospital sent to the platform (PlatformRequestService.SentRequest). */
export interface SentPlatformRequest {
  id: string;
  /** The short reference to quote when following up. */
  reference: string;
  subject: string;
  message: string;
  requesterName: string | null;
  sentByMe: boolean;
  sentAt: string;
  status: PlatformRequestStatus;
  readAt: string | null;
  handledAt: string | null;
}

export interface SentPlatformRequestPage {
  items: SentPlatformRequest[];
  total: number;
  page: number;
  size: number;
}

/**
 * QA D4704 (r82): the requests the hospital sent to the platform, with how far the platform got
 * with each (sent, read, handled) and its reference. Every administrator of the hospital sees
 * them: a request speaks for the hospital. « Relancer » writes a follow-up that quotes the
 * reference.
 */
@Component({
  selector: 'app-sent-platform-requests',
  standalone: true,
  imports: [TranslateModule, ServerTimePipe, DateTimePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="sent-requests" data-testid="sent-platform-requests">
      <h2>{{ 'inBasket.platformRequest.sentTitle' | translate }}</h2>
      @if (loading()) {
        <p class="state">{{ 'COMMON.LOADING' | translate }}</p>
      } @else if (failed()) {
        <p class="state state--error" role="alert">
          {{ 'inBasket.platformRequest.sentLoadFailed' | translate }}
        </p>
        <button type="button" class="btn-secondary btn-sm" (click)="reload()">
          {{ 'COMMON.RETRY' | translate }}
        </button>
      } @else if (requests().length === 0) {
        <p class="state" data-testid="sent-platform-requests-empty">
          {{ 'inBasket.platformRequest.sentEmpty' | translate }}
        </p>
      } @else {
        <ul class="sent-list">
          @for (request of requests(); track request.id) {
            <li class="sent-item" data-testid="sent-platform-request">
              <div class="sent-item__head">
                <span class="sent-item__subject">{{ request.subject }}</span>
                <span
                  class="status status--{{ request.status.toLowerCase() }}"
                  data-testid="sent-platform-request-status"
                  >{{ 'inBasket.platformRequest.status.' + request.status | translate }}</span
                >
              </div>
              <p class="sent-item__meta">
                {{
                  'inBasket.platformRequest.reference' | translate: { reference: request.reference }
                }}
                · {{ request.sentAt | serverTime | dateTime }} ·
                {{
                  request.sentByMe
                    ? ('inBasket.platformRequest.sentByMe' | translate)
                    : ('inBasket.platformRequest.sentBy'
                      | translate: { name: request.requesterName ?? '' })
                }}
                @if (request.status === 'HANDLED' && request.handledAt) {
                  ·
                  {{
                    'inBasket.platformRequest.handledOn'
                      | translate: { date: (request.handledAt | serverTime | dateTime) }
                  }}
                } @else if (request.status === 'READ' && request.readAt) {
                  ·
                  {{
                    'inBasket.platformRequest.readOn'
                      | translate: { date: (request.readAt | serverTime | dateTime) }
                  }}
                }
              </p>
              @if (expanded() === request.id) {
                <p class="sent-item__message">{{ request.message }}</p>
              }
              <div class="sent-item__actions">
                <button
                  type="button"
                  class="btn-link"
                  [attr.aria-expanded]="expanded() === request.id"
                  (click)="toggle(request.id)"
                >
                  {{
                    (expanded() === request.id
                      ? 'inBasket.platformRequest.hideMessage'
                      : 'inBasket.platformRequest.showMessage'
                    ) | translate
                  }}
                </button>
                <button
                  type="button"
                  class="btn-secondary btn-sm"
                  data-testid="sent-platform-request-follow-up"
                  (click)="followUp.emit(request)"
                >
                  {{ 'inBasket.platformRequest.followUp' | translate }}
                </button>
              </div>
            </li>
          }
        </ul>
        @if (total() > requests().length) {
          <button type="button" class="btn-secondary btn-sm" (click)="more()">
            {{ 'inBasket.platformRequest.more' | translate }}
          </button>
        }
      }
    </section>
  `,
  styles: `
    .sent-requests {
      margin-top: 16px;
    }
    h2 {
      margin: 0 0 8px;
      font-size: 1rem;
    }
    .state {
      margin: 0;
      color: var(--text-secondary);
      font-size: 0.875rem;
    }
    .state--error {
      color: var(--danger-text, #b91c1c);
    }
    .sent-list {
      list-style: none;
      margin: 0 0 8px;
      padding: 0;
      display: flex;
      flex-direction: column;
      gap: 8px;
    }
    .sent-item {
      padding: 10px 12px;
      border: 1px solid var(--border-color, #e2e8f0);
      border-radius: 8px;
      background: var(--surface, #fff);
    }
    .sent-item__head {
      display: flex;
      flex-wrap: wrap;
      gap: 8px;
      justify-content: space-between;
      align-items: baseline;
    }
    .sent-item__subject {
      font-weight: 600;
      overflow-wrap: anywhere;
    }
    .sent-item__meta {
      margin: 4px 0 0;
      color: var(--text-secondary);
      font-size: 0.8rem;
      overflow-wrap: anywhere;
    }
    .sent-item__message {
      margin: 8px 0 0;
      white-space: pre-wrap;
      overflow-wrap: anywhere;
      font-size: 0.875rem;
    }
    .sent-item__actions {
      display: flex;
      flex-wrap: wrap;
      gap: 10px;
      justify-content: flex-end;
      align-items: center;
      margin-top: 6px;
    }
    .status {
      padding: 1px 8px;
      border-radius: 999px;
      font-size: 0.75rem;
      font-weight: 600;
      white-space: nowrap;
      border: 1px solid var(--border-color, #e2e8f0);
    }
    .status--sent {
      color: var(--text-secondary);
    }
    .status--read {
      color: var(--primary-dark, var(--primary));
      border-color: var(--primary-soft, var(--border-color, #e2e8f0));
      background: var(--primary-tint, transparent);
    }
    .status--handled {
      color: #166534;
      border-color: #bbf7d0;
      background: #f0fdf4;
    }
  `,
})
export class SentPlatformRequestsComponent implements OnInit {
  private readonly http = inject(HttpClient);

  static readonly PAGE_SIZE = 10;

  readonly requests = signal<SentPlatformRequest[]>([]);
  readonly total = signal(0);
  readonly loading = signal(false);
  readonly failed = signal(false);
  readonly expanded = signal<string | null>(null);
  private page = 0;

  /** « Relancer »: the parent opens the form with a follow-up of this request. */
  readonly followUp = output<SentPlatformRequest>();

  ngOnInit(): void {
    this.reload();
  }

  /** Reads the first page again (after a request was sent). */
  reload(): void {
    this.page = 0;
    this.fetch(false);
  }

  more(): void {
    this.page += 1;
    this.fetch(true);
  }

  toggle(id: string): void {
    this.expanded.set(this.expanded() === id ? null : id);
  }

  private fetch(append: boolean): void {
    this.loading.set(!append);
    this.failed.set(false);
    const params = new HttpParams()
      .set('page', String(this.page))
      .set('size', String(SentPlatformRequestsComponent.PAGE_SIZE));
    this.http.get<SentPlatformRequestPage>('/platform-requests', { params }).subscribe({
      next: (page) => {
        this.requests.set(append ? [...this.requests(), ...page.items] : page.items);
        this.total.set(page.total);
        this.loading.set(false);
      },
      error: () => {
        this.loading.set(false);
        this.failed.set(true);
      },
    });
  }
}
