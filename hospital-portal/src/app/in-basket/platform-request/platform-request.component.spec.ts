import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { PlatformRequestComponent } from './platform-request.component';
import { ToastService } from '../../core/toast.service';
import { expectEmptySubmitRefusal } from '../../testing/form-refusal-behaviour';
import { SentPlatformRequest } from './sent-platform-requests.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const EMPTY_PAGE = { items: [], total: 0, page: 0, size: 10 };

function sentRequest(over: Partial<SentPlatformRequest> = {}): SentPlatformRequest {
  return {
    id: '0a1b2c3d-0000-0000-0000-000000000001',
    reference: '0A1B2C3D',
    subject: 'Plan',
    message: 'Dix comptes de plus.',
    requesterName: 'Fatou Sawadogo',
    sentByMe: true,
    sentAt: '2026-11-28T08:00:00',
    status: 'SENT',
    readAt: null,
    handledAt: null,
    ...over,
  };
}

describe('PlatformRequestComponent (D4308)', () => {
  let fixture: ComponentFixture<PlatformRequestComponent>;
  let component: PlatformRequestComponent;
  let http: HttpTestingController;
  let toast: jasmine.SpyObj<ToastService>;

  beforeEach(async () => {
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    await TestBed.configureTestingModule({
      imports: [PlatformRequestComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(PlatformRequestComponent);
    component = fixture.componentInstance;
    http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();
  });

  /** QA D4704: the sent list reads GET /platform-requests?page=…; answer every read still open. */
  function answerSentList(body: object = EMPTY_PAGE): void {
    http
      .match((r) => r.method === 'GET' && r.url === '/platform-requests')
      .forEach((r) => r.flush(body));
  }

  afterEach(() => {
    answerSentList();
    http.verify();
  });

  it('sends the subject and the message once, then confirms and closes', () => {
    component.open.set(true);
    component.subject = '  Plan  ';
    component.message = ' Nous avons besoin de dix comptes de plus. ';
    component.send();
    component.send();

    const request = http.expectOne('/platform-requests');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({
      subject: 'Plan',
      message: 'Nous avons besoin de dix comptes de plus.',
    });
    request.flush({ id: 'r-1' });

    expect(toast.success).toHaveBeenCalledWith('inBasket.platformRequest.sent');
    expect(component.open()).toBeFalse();
    expect(component.message).toBe('');
  });

  it('shows the reason the server gave when the request is refused', () => {
    component.open.set(true);
    component.subject = 'Plan';
    component.message = 'Texte';
    component.send();
    http.expectOne('/platform-requests').flush(
      { message: 'Le message ne peut pas dépasser 2000 caractères.' },
      {
        status: 400,
        statusText: 'Bad Request',
      },
    );
    fixture.detectChanges();

    const error = fixture.nativeElement.querySelector('[data-testid="platform-request-error"]');
    expect(error.textContent.trim()).toBe('Le message ne peut pas dépasser 2000 caractères.');
    expect(component.open()).toBeTrue();
  });

  it('an empty request is refused on its fields and nothing is sent', () => {
    document.body.appendChild(fixture.nativeElement);
    component.open.set(true);
    fixture.detectChanges();

    expectEmptySubmitRefusal(fixture, { button: '[data-testid="platform-request-send"]' });
    http.expectNone('/platform-requests');
    (fixture.nativeElement as HTMLElement).remove();
  });

  it('D4704: lists the hospital’s sent requests with their status and reference', () => {
    answerSentList({
      items: [
        sentRequest(),
        sentRequest({
          id: 'r-2',
          reference: 'R2',
          subject: 'Facturation',
          status: 'HANDLED',
          sentByMe: false,
          requesterName: 'Awa Traoré',
          handledAt: '2026-11-28T10:00:00',
        }),
      ],
      total: 2,
      page: 0,
      size: 10,
    });
    fixture.detectChanges();

    const items = fixture.nativeElement.querySelectorAll('[data-testid="sent-platform-request"]');
    expect(items.length).toBe(2);
    const statuses = Array.from(
      fixture.nativeElement.querySelectorAll('[data-testid="sent-platform-request-status"]'),
    ).map((e) => (e as HTMLElement).textContent?.trim());
    expect(statuses).toEqual([
      'inBasket.platformRequest.status.SENT',
      'inBasket.platformRequest.status.HANDLED',
    ]);
    expect(items[0].textContent).toContain('inBasket.platformRequest.reference');
  });

  it('D4704: an empty list says so', () => {
    answerSentList();
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="sent-platform-requests-empty"]'),
    ).not.toBeNull();
  });

  it('D4704: a request sent is listed at once (the list is read again)', () => {
    answerSentList();
    component.open.set(true);
    component.subject = 'Plan';
    component.message = 'Texte';
    component.send();
    http.expectOne((r) => r.method === 'POST').flush({ id: 'r-1' });

    const reread = http.match((r) => r.method === 'GET' && r.url === '/platform-requests');
    expect(reread.length).toBe(1);
    reread[0].flush({ items: [sentRequest()], total: 1, page: 0, size: 10 });
  });

  it('D4704: « Relancer » opens the form with a subject quoting the reference', () => {
    answerSentList({ items: [sentRequest()], total: 1, page: 0, size: 10 });
    fixture.detectChanges();

    (
      fixture.nativeElement.querySelector(
        '[data-testid="sent-platform-request-follow-up"]',
      ) as HTMLButtonElement
    ).click();

    expect(component.open()).toBeTrue();
    expect(component.subject).toBe('inBasket.platformRequest.followUpSubject');
  });

  it('sends nothing while a field is empty', () => {
    component.open.set(true);
    component.subject = 'Plan';
    component.message = '   ';
    component.send();
    http.expectNone('/platform-requests');
    expect(component.sending()).toBeFalse();
  });
});
