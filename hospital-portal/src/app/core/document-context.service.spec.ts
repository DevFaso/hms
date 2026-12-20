import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { DocumentContextService, pageSubject } from './document-context.service';
import { RoleContextService } from './role-context.service';

/** Review of #1729: what counts as another subject on the same page. Fictional ids. */
describe('DocumentContextService: the subject of a page (review of #1729)', () => {
  it('a subject query parameter that changes is another subject; a tab, a page or a filter is not', () => {
    const a = pageSubject('/prescriptions?patientId=patient-a');
    expect(pageSubject('/prescriptions?patientId=patient-b')).not.toBe(a);
    expect(pageSubject('/prescriptions')).not.toBe(a);
    expect(pageSubject('/prescriptions?patientId=patient-a&tab=signed&page=2')).toBe(a);
    expect(pageSubject('/prescriptions?tab=signed&patientId=patient-a#top')).toBe(a);
    expect(pageSubject('/lab?order=order-a')).not.toBe(pageSubject('/lab?order=order-b'));
    expect(pageSubject('/billing?invoiceId=inv-a')).not.toBe(
      pageSubject('/billing?invoiceId=inv-b'),
    );
    expect(pageSubject('/prescriptions?new=1&encounterId=enc-a')).not.toBe(
      pageSubject('/prescriptions?new=1&encounterId=enc-b'),
    );
    expect(pageSubject('/patients/a')).not.toBe(pageSubject('/patients/b'));
  });

  it('subjectChanged() is a change of context for whoever listens', () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        {
          provide: RoleContextService,
          useValue: { effectiveHospitalIdForRequest: signal('hospital-1') },
        },
      ],
    });
    const context = TestBed.inject(DocumentContextService);
    let changes = 0;
    const sub = context.contextChanged$.subscribe(() => changes++);
    context.subjectChanged();
    context.subjectChanged();
    sub.unsubscribe();
    expect(changes).toBe(2);
  });
});
