import { TestBed, fakeAsync, flushMicrotasks } from '@angular/core/testing';

import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { UntriagedStartService } from './untriaged-start.service';

/** QA r118 (M-4): a visit started before its triage is confirmed by the clinician first. */
describe('UntriagedStartService', () => {
  let confirm: jasmine.SpyObj<ConfirmService>;
  let service: UntriagedStartService;
  let started: number;

  beforeEach(() => {
    confirm = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    TestBed.configureTestingModule({ providers: [{ provide: ConfirmService, useValue: confirm }] });
    service = TestBed.inject(UntriagedStartService);
    started = 0;
  });

  it('a triaged visit starts at once, with no question', () => {
    service.start('WAITING_FOR_PHYSICIAN', () => started++);

    expect(started).toBe(1);
    expect(confirm.ask).not.toHaveBeenCalled();
  });

  for (const status of ['ARRIVED', 'TRIAGE']) {
    it(`a visit still ${status} starts only once the clinician confirms it has no triage`, fakeAsync(() => {
      confirm.ask.and.resolveTo(true);

      service.start(status, () => started++);
      expect(started).withContext('not before the answer').toBe(0);
      flushMicrotasks();

      expect(confirm.ask).toHaveBeenCalledOnceWith(
        jasmine.objectContaining({
          titleKey: 'ENCOUNTERS.START_UNTRIAGED_TITLE',
          messageKey: 'ENCOUNTERS.START_UNTRIAGED_MESSAGE',
        }),
      );
      expect(started).toBe(1);
    }));
  }

  it('declining starts nothing', fakeAsync(() => {
    confirm.ask.and.resolveTo(false);

    service.start('ARRIVED', () => started++);
    flushMicrotasks();

    expect(started).toBe(0);
  }));
});
