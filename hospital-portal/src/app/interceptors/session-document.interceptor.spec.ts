import { TestBed } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { SessionEndService } from '../core/session-end.service';
import { sessionDocumentInterceptor } from './session-document.interceptor';

describe('sessionDocumentInterceptor (review of #1729)', () => {
  let http: HttpClient;
  let backend: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([sessionDocumentInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
  });

  afterEach(() => backend.verify());

  it('cancels a document still on its way when the session ends: it reaches nobody', () => {
    const received = jasmine.createSpy('received');
    const completed = jasmine.createSpy('completed');
    http
      .get('/patients/p-1/wristband.pdf', { responseType: 'blob' })
      .subscribe({ next: received, complete: completed });
    const pending = backend.expectOne('/patients/p-1/wristband.pdf');

    TestBed.inject(SessionEndService).end();

    expect(pending.cancelled).toBeTrue();
    expect(received).not.toHaveBeenCalled();
    expect(completed).toHaveBeenCalled();
  });

  it('leaves a document that arrives before the sign-out, and every other request, alone', () => {
    const pdf = jasmine.createSpy('pdf');
    http.get('/lab-specimens/s-1/label.pdf', { responseType: 'blob' }).subscribe(pdf);
    backend.expectOne('/lab-specimens/s-1/label.pdf').flush(new Blob(['%PDF-1.4']));
    expect(pdf).toHaveBeenCalled();

    const json = jasmine.createSpy('json');
    http.get('/patients/p-1').subscribe(json);
    const read = backend.expectOne('/patients/p-1');
    TestBed.inject(SessionEndService).end();
    expect(read.cancelled).toBeFalse();
    read.flush({ id: 'p-1' });
    expect(json).toHaveBeenCalled();
  });
});
