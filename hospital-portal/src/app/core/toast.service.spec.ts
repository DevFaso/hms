import { TestBed } from '@angular/core/testing';

import { SessionEndService } from './session-end.service';
import { ToastService } from './toast.service';

describe('ToastService (review of #1729: nothing outlives the session)', () => {
  it('a sign-out clears the messages, which can name a patient; the next session starts with none', () => {
    const toasts = TestBed.inject(ToastService);
    toasts.success('Fusion confirmée : Patient Fictif');
    toasts.warning('SMS non remis');
    expect(toasts.toasts().length).toBe(2);

    TestBed.inject(SessionEndService).end();

    expect(toasts.toasts()).toEqual([]);
    toasts.info('Bienvenue');
    expect(toasts.toasts().map((t) => t.message)).toEqual(['Bienvenue']);
  });
});
