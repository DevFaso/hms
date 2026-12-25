import { TestBed } from '@angular/core/testing';
import { Observable, Subject, defer, of, throwError } from 'rxjs';

import { Assignment, ProfileService } from '../../services/profile.service';
import { ActingAssignmentService, pickActingAssignment } from './acting-assignment.service';

describe('ActingAssignmentService (R118 M-1)', () => {
  let reads: number;
  let answers: (() => Observable<Assignment[]>)[];
  let service: ActingAssignmentService;

  const at = (id: string, hospitalId: string | undefined, active = true): Assignment => ({
    id,
    hospitalId,
    active,
  });

  beforeEach(() => {
    reads = 0;
    answers = [];
    const profile = {
      getAssignments: () =>
        defer(() => {
          const answer = answers[Math.min(reads, answers.length - 1)];
          reads++;
          return answer();
        }),
    };
    TestBed.configureTestingModule({
      providers: [{ provide: ProfileService, useValue: profile }],
    });
    service = TestBed.inject(ActingAssignmentService);
  });

  it('never remembers a failure: asking again reads again, without a page reload', () => {
    answers = [() => throwError(() => new Error('network')), () => of([at('a1', 'h1')])];
    let failed = false;
    service.idFor('h1').subscribe({ error: () => (failed = true) });
    expect(failed).toBeTrue();

    let id: string | null | undefined;
    service.idFor('h1').subscribe((value) => (id = value));
    expect(reads).toBe(2);
    expect(id).toBe('a1');
  });

  it('a reader asked at submit time reads again at once, and then reads no more', () => {
    answers = [() => throwError(() => new Error('network'))];
    const loaded: string[] = [];
    const reader = TestBed.runInInjectionContext(() =>
      service.reader(
        () => 'h1',
        (id) => loaded.push(id),
      ),
    );
    reader.read();
    expect(reader.id()).toBe('');

    // Still failing at submit time: nothing to send yet.
    expect(reader.require()).toBe('');

    // The network is back: the next submit has it.
    answers = [() => of([at('a1', 'h1')])];
    reads = 0;
    expect(reader.require()).toBe('a1');
    expect(loaded).toEqual(['a1']);

    // Known: no further read.
    reader.require();
    expect(reads).toBe(1);
  });

  it('hands an answer that arrives late to the form already open, and reads once meanwhile', () => {
    const late = new Subject<Assignment[]>();
    answers = [() => late.asObservable()];
    const loaded: string[] = [];
    const reader = TestBed.runInInjectionContext(() =>
      service.reader(
        () => 'h1',
        (id) => loaded.push(id),
      ),
    );
    reader.read();
    expect(reader.require()).toBe('');
    expect(reads).toBe(1);

    late.next([at('a-late', 'h1')]);
    late.complete();
    expect(loaded).toEqual(['a-late']);
    expect(reader.id()).toBe('a-late');
  });

  it('takes the active assignment at the hospital the form writes at, not the first one', () => {
    const list = [at('other', 'h2'), at('old', 'h1', false), at('here', 'h1')];
    expect(pickActingAssignment(list, 'h1')?.id).toBe('here');
    expect(pickActingAssignment(list, 'h2')?.id).toBe('other');
  });

  it('falls back to a platform assignment, then to the first active one', () => {
    expect(pickActingAssignment([at('other', 'h2'), at('platform', undefined)], 'h1')?.id).toBe(
      'platform',
    );
    expect(pickActingAssignment([at('other', 'h2')], 'h1')?.id).toBe('other');
    expect(pickActingAssignment([at('old', 'h1', false), at('first', 'h3')], null)?.id).toBe(
      'first',
    );
    expect(pickActingAssignment([at('old', 'h1', false)], 'h1')).toBeNull();
    expect(pickActingAssignment(null, 'h1')).toBeNull();
  });
});
