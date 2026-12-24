import {
  EnvironmentInjector,
  createEnvironmentInjector,
  runInInjectionContext,
  signal,
} from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';
import {
  DraftScope,
  LateAnswers,
  SaveOutcome,
  WatchedRecord,
  hasUrgentAlert,
  injectLateAnswers,
} from './late-answers';

/**
 * Review of #1802: the one rule every maternity tab takes its late answers from. A save or a read
 * answered after the record, the form or the tab it was sent from is gone touches nothing.
 */
describe('LateAnswers', () => {
  let toast: jasmine.SpyObj<ToastService>;
  let owner: EnvironmentInjector;
  let late: LateAnswers;
  /** The form the saves below are sent from. */
  let form: DraftScope;

  beforeEach(() => {
    toast = jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warning']);
    TestBed.configureTestingModule({
      imports: [TranslateModule.forRoot()],
      providers: [{ provide: ToastService, useValue: toast }],
    });
    // Stands for the component: destroying it is leaving the tab.
    owner = createEnvironmentInjector([], TestBed.inject(EnvironmentInjector));
    late = runInInjectionContext(owner, () => injectLateAnswers());
    form = late.draft();
  });

  const said = () => ({
    info: toast.info.calls.allArgs().flat(),
    warning: toast.warning.calls.allArgs().flat(),
    error: toast.error.calls.allArgs().flat(),
  });
  const nothingSaid = { info: [], warning: [], error: [] };

  it('a save answered while its record and form are still open runs its body and releases the buttons', () => {
    const busy = signal(false);
    const body = jasmine.createSpy('body');
    const afterLate = jasmine.createSpy('afterLate');

    const settle = late.beginSave(busy, form, afterLate);
    expect(busy()).toBeTrue();
    settle('action-needed', body);

    expect(body).toHaveBeenCalledTimes(1);
    expect(busy()).toBeFalse();
    expect(afterLate).not.toHaveBeenCalled();
    expect(said()).toEqual(nothingSaid);
  });

  const leavings: [string, (l: LateAnswers) => void][] = [
    ['another record was opened', (l) => l.recordChanged()],
    ['its form was dismissed', () => form.changed()],
  ];
  const sentences: [SaveOutcome, 'info' | 'warning' | 'error', string][] = [
    ['saved', 'info', 'MATERNITY.LATE_SAVE_DONE'],
    ['action-needed', 'warning', 'MATERNITY.LATE_SAVE_ACTION_NEEDED'],
    ['failed', 'error', 'MATERNITY.LATE_SAVE_FAILED'],
  ];
  for (const [left, leave] of leavings) {
    for (const [outcome, level, key] of sentences) {
      it(`a save that ends (${outcome}) after ${left} runs nothing and says one sentence`, () => {
        const busy = signal(false);
        const body = jasmine.createSpy('body');
        const afterLate = jasmine.createSpy('afterLate');
        const settle = late.beginSave(busy, form, afterLate);

        leave(late);
        // Another record: its forms are not held by the first one's request. The same record, its
        // form dismissed: the request is still on its way, and still holds the buttons.
        expect(busy()).toBe(left === 'its form was dismissed');
        settle(outcome, body);
        expect(busy()).toBeFalse();

        expect(body).not.toHaveBeenCalled();
        expect(said()).toEqual({ ...nothingSaid, [level]: [key] });
        // The tab is still there: what the save may have changed is read again.
        expect(afterLate).toHaveBeenCalledTimes(1);
      });
    }
  }

  for (const [outcome, level, key] of sentences) {
    it(`a save that ends (${outcome}) after the tab was left runs nothing, reads nothing, and is still said`, () => {
      const busy = signal(false);
      const body = jasmine.createSpy('body');
      const afterLate = jasmine.createSpy('afterLate');
      const settle = late.beginSave(busy, form, afterLate);

      owner.destroy();
      settle(outcome, body);

      expect(body).not.toHaveBeenCalled();
      expect(afterLate).not.toHaveBeenCalled();
      expect(said()).toEqual({ ...nothingSaid, [level]: [key] });
    });
  }

  it('a late save does not release the buttons held by a save of the record opened since', () => {
    const busy = signal(false);
    const first = late.beginSave(busy, form, null);
    late.recordChanged();
    const second = late.beginSave(busy, form, null);

    first('saved', () => fail('the first save is no longer for the screen'));
    expect(busy()).toBeTrue();

    const body = jasmine.createSpy('body');
    second('saved', body);
    expect(body).toHaveBeenCalledTimes(1);
    expect(busy()).toBeFalse();
  });

  it('the same record opened again is another opening: the save sent before it is late (A → B → A)', () => {
    const settle = late.beginSave(signal(false), form, null);
    late.recordChanged();
    late.recordChanged();
    const body = jasmine.createSpy('body');
    settle('saved', body);
    expect(body).not.toHaveBeenCalled();
  });

  it('a read of the record is wanted until another record is opened, a later read is asked, or the tab is left', () => {
    const first = late.beginRead('record');
    const other = late.beginRead('stay');
    expect(first()).toBeTrue();

    // A later read of the same kind: the earlier answer is dropped, another kind is untouched.
    const second = late.beginRead('record');
    expect(first()).toBeFalse();
    expect(second()).toBeTrue();
    expect(other()).toBeTrue();

    // A form opened on the same record changes nothing for its reads.
    form.changed();
    expect(second()).toBeTrue();

    late.recordChanged();
    expect(second()).toBeFalse();
    expect(other()).toBeFalse();

    const third = late.beginRead('record');
    owner.destroy();
    expect(third()).toBeFalse();
  });

  it('a read from the first opening of a record opened again is dropped although no later read was asked (A → B → A)', () => {
    const first = late.beginRead('lookup');
    late.recordChanged();
    late.recordChanged();
    expect(first()).toBeFalse();
  });

  it('a shared read (a list, a count) outlives a change of record, not a later read of the same list nor the tab', () => {
    const list = late.beginSharedRead('list');
    late.recordChanged();
    form.changed();
    expect(list()).toBeTrue();

    const again = late.beginSharedRead('list');
    expect(list()).toBeFalse();
    expect(again()).toBeTrue();

    owner.destroy();
    expect(again()).toBeFalse();
  });

  it('an urgent alert is what makes an answer ask for something now', () => {
    expect(hasUrgentAlert([{ severity: 'CAUTION' }, { severity: 'URGENT' }])).toBeTrue();
    expect(hasUrgentAlert([{ severity: 'CAUTION' }])).toBeFalse();
    expect(hasUrgentAlert(null)).toBeFalse();
    expect(hasUrgentAlert(undefined)).toBeFalse();
  });

  describe('review of #1809: what a save changed is one thing, the form it was sent from another', () => {
    it('in place, the record callback runs, then the body', () => {
      const order: string[] = [];
      const reread = jasmine.createSpy('reread');
      const settle = late.beginSave(signal(false), form, reread);

      settle(
        'saved',
        () => order.push('form'),
        () => order.push('record'),
      );

      expect(order).toEqual(['record', 'form']);
      expect(reread).not.toHaveBeenCalled();
    });

    it('the form dismissed, the record still on screen: the record callback runs, the body does not', () => {
      const body = jasmine.createSpy('body');
      const onRecord = jasmine.createSpy('onRecord');
      const reread = jasmine.createSpy('reread');
      const settle = late.beginSave(signal(false), form, reread);
      form.changed();

      settle('saved', body, onRecord);

      expect(onRecord).toHaveBeenCalledTimes(1);
      expect(body).not.toHaveBeenCalled();
      expect(reread).not.toHaveBeenCalled();
      expect(said().info).toEqual(['MATERNITY.LATE_SAVE_DONE']);
    });

    it('the form dismissed and no record callback given: the record is read again', () => {
      const body = jasmine.createSpy('body');
      const reread = jasmine.createSpy('reread');
      const settle = late.beginSave(signal(false), form, reread);
      form.changed();

      settle('saved', body);

      expect(body).not.toHaveBeenCalled();
      expect(reread).toHaveBeenCalledTimes(1);
    });

    it('another record opened, or the tab left: the record callback does not run', () => {
      const onRecord = jasmine.createSpy('onRecord');
      const reread = jasmine.createSpy('reread');
      const moved = late.beginSave(signal(false), form, reread);
      late.recordChanged();
      moved('saved', () => undefined, onRecord);
      expect(onRecord).not.toHaveBeenCalled();
      expect(reread).toHaveBeenCalledTimes(1);

      const left = late.beginSave(signal(false), form, reread);
      owner.destroy();
      left('saved', () => undefined, onRecord);
      expect(onRecord).not.toHaveBeenCalled();
      expect(reread).toHaveBeenCalledTimes(1);
    });
  });

  describe('review of #1809: a successful save is said to every view of the record it changed', () => {
    function view(key: () => string | null) {
      const injector = createEnvironmentInjector([], TestBed.inject(EnvironmentInjector));
      const watched: WatchedRecord = { key, reread: jasmine.createSpy('reread') };
      const answers = runInInjectionContext(injector, () => injectLateAnswers(watched));
      return { injector, answers, reread: watched.reread as jasmine.Spy };
    }

    it('a save that ends after its view is gone is read again by the view that shows the record now', () => {
      const gone = view(() => 'stay:p1');
      const settle = gone.answers.beginSave(signal(false), form, null);
      gone.injector.destroy();
      const now = view(() => 'stay:p1');
      const other = view(() => 'stay:p2');
      const none = view(() => null);

      settle('saved', () => undefined);

      expect(now.reread).toHaveBeenCalledTimes(1);
      expect(other.reread).not.toHaveBeenCalled();
      expect(none.reread).not.toHaveBeenCalled();
      expect(gone.reread).not.toHaveBeenCalled();
    });

    it('the record is the one the save was SENT for, whatever its view shows when it ends', () => {
      let shown = 'stay:p1';
      const sender = view(() => shown);
      const settle = sender.answers.beginSave(signal(false), form, null);
      shown = 'stay:p2';
      sender.answers.recordChanged();
      const first = view(() => 'stay:p1');

      settle('action-needed', () => undefined);

      expect(first.reread).toHaveBeenCalledTimes(1);
    });

    it('the view that sent a save and is still there sees to its own screen: it is not told to read again', () => {
      const sender = view(() => 'stay:p1');
      const beside = view(() => 'stay:p1');

      sender.answers.beginSave(signal(false), form, null)('saved', () => undefined);

      expect(sender.reread).not.toHaveBeenCalled();
      expect(beside.reread).toHaveBeenCalledTimes(1);
    });

    it('a save that failed, and a view that is gone, read nothing again', () => {
      const sender = view(() => 'stay:p1');
      const listener = view(() => 'stay:p1');
      const closed = view(() => 'stay:p1');
      closed.injector.destroy();

      sender.answers.beginSave(signal(false), form, null)('failed', () => undefined);
      expect(listener.reread).not.toHaveBeenCalled();

      sender.answers.beginSave(signal(false), form, null)('saved', () => undefined);
      expect(listener.reread).toHaveBeenCalledTimes(1);
      expect(closed.reread).not.toHaveBeenCalled();
    });
  });

  describe('review of #1809: the request, the record and the draft of each form have their own lifetime', () => {
    for (const outcome of ['saved', 'failed'] as const) {
      it(`a form dismissed and opened again does not free its buttons: only the answer (${outcome}) of the request does`, () => {
        const busy = signal(false);
        const settle = late.beginSave(busy, form, null);

        form.changed();
        form.changed();
        expect(busy()).toBeTrue();

        settle(outcome, () => fail('the form is no longer the one the save was sent from'));
        expect(busy()).toBeFalse();
      });
    }

    it('the answer of a request frees its buttons even after the tab was left', () => {
      const busy = signal(false);
      const settle = late.beginSave(busy, form, null);
      owner.destroy();
      settle('saved', () => undefined);
      expect(busy()).toBeFalse();
    });

    it('each form has its own draft: opening or closing one neither detaches the save of another nor frees its buttons', () => {
      const other = late.draft();
      const busy = signal(false);
      const body = jasmine.createSpy('body');
      const settle = late.beginSave(busy, form, null);

      other.changed();
      expect(busy()).toBeTrue();
      settle('saved', body);

      expect(body).toHaveBeenCalledTimes(1);
      expect(said()).toEqual(nothingSaid);
    });

    it('a save sent from no form (a button of a row, of a card) runs its body while the record is the same', () => {
      const body = jasmine.createSpy('body');
      form.changed();
      late.beginSave(signal(false), null, null)('saved', body);
      expect(body).toHaveBeenCalledTimes(1);

      const late2 = late.beginSave(signal(false), null, null);
      late.recordChanged();
      late2('saved', body);
      expect(body).toHaveBeenCalledTimes(1);
    });

    it('another record frees the buttons and detaches the saves of every form', () => {
      const other = late.draft();
      const busyA = signal(false);
      const busyB = signal(false);
      const a = late.beginSave(busyA, form, null);
      const b = late.beginSave(busyB, other, null);

      late.recordChanged();

      expect([busyA(), busyB()]).toEqual([false, false]);
      a('saved', () => fail('late'));
      b('saved', () => fail('late'));
    });

    it('a read dropped (its selection emptied) is no longer wanted; one asked after it is', () => {
      const first = late.beginSharedRead('list');
      const other = late.beginSharedRead('thread');
      late.dropRead('list');
      expect(first()).toBeFalse();
      expect(other()).toBeTrue();
      expect(late.beginSharedRead('list')()).toBeTrue();
    });
  });
});
