import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Subject } from 'rxjs';

import { AuthService } from '../../auth/auth.service';
import { BlockedPdfService } from './blocked-pdf.service';

describe('BlockedPdfService (review of #1729: nothing outlives the session)', () => {
  const sessionEnd = new Subject<void>();
  const profile = signal<object | null>({ id: 'staff-1' });
  let service: BlockedPdfService;
  const pdf = () => new Blob(['%PDF-1.4'], { type: 'application/pdf' });

  beforeEach(() => {
    profile.set({ id: 'staff-1' });
    TestBed.configureTestingModule({
      providers: [
        {
          provide: AuthService,
          useValue: { identityEnded$: sessionEnd.asObservable(), currentProfile: profile },
        },
      ],
    });
    service = TestBed.inject(BlockedPdfService);
    // The browser blocks the late tab.
    spyOn(window, 'open').and.returnValue(null);
  });

  it('a sign-out lets a pending offer go: the login page offers nothing', () => {
    service.open(pdf(), 'ordonnance.pdf');
    expect(service.blocked()).not.toBeNull();

    profile.set(null);
    sessionEnd.next();

    expect(service.blocked()).toBeNull();
  });

  it('a PDF arriving after the sign-out is neither opened nor offered', () => {
    profile.set(null);
    sessionEnd.next();

    expect(service.open(pdf(), 'ordonnance.pdf')).toBeFalse();
    expect(window.open).not.toHaveBeenCalled();
    expect(service.blocked()).toBeNull();
  });

  it('the next sign-in opens and offers again', () => {
    profile.set(null);
    sessionEnd.next();
    profile.set({ id: 'staff-2' });

    service.open(pdf(), 'etiquette.pdf');

    expect(window.open).toHaveBeenCalled();
    expect(service.blocked()?.filename).toBe('etiquette.pdf');
  });
});
