import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of, throwError } from 'rxjs';

import { MyEducationComponent } from './my-education.component';
import {
  PatientPortalService,
  PatientEducationItem,
  PatientEducationQuestion,
} from '../../services/patient-portal.service';
import { ToastService } from '../../core/toast.service';
import {
  EDUCATION_QUESTIONS_UI,
  EDUCATION_QUESTIONS_UI_AVAILABLE,
} from '../../core/education-questions-ui';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('MyEducationComponent', () => {
  let fixture: ComponentFixture<MyEducationComponent>;
  let component: MyEducationComponent;
  let portal: jasmine.SpyObj<PatientPortalService>;
  let toast: jasmine.SpyObj<ToastService>;

  function item(overrides: Partial<PatientEducationItem> = {}): PatientEducationItem {
    return {
      progressId: 'pg-1',
      comprehensionStatus: 'NOT_STARTED',
      progressPercentage: 0,
      startedAt: null,
      completedAt: null,
      lastAccessedAt: null,
      rating: null,
      feedback: null,
      needsClarification: null,
      clarificationRequest: null,
      confirmedUnderstanding: null,
      resourceId: 'r-1',
      title: 'Warning signs in pregnancy',
      description: 'What to watch for',
      resourceType: 'ARTICLE',
      category: 'WARNING_SIGNS',
      contentUrl: null,
      textContent: 'Call the clinic if you notice severe headache.',
      thumbnailUrl: null,
      videoUrl: null,
      estimatedDuration: 8,
      tags: [],
      primaryLanguage: 'en',
      isWarningSignContent: false,
      ...overrides,
    };
  }

  const question: PatientEducationQuestion = {
    id: 'q-1',
    resourceId: 'r-1',
    questionText: 'Is this bleeding normal?',
    isUrgent: true,
    isAnswered: false,
    answerText: null,
    answeredAt: null,
    requiresInPersonDiscussion: null,
    appointmentScheduled: null,
    createdAt: '2026-08-20T10:00:00',
  };

  beforeEach(async () => {
    portal = jasmine.createSpyObj<PatientPortalService>('PatientPortalService', [
      'getMyEducation',
      'getMyEducationItem',
      'updateMyEducationProgress',
      'getMyEducationQuestions',
      'submitMyEducationQuestion',
    ]);
    portal.getMyEducation.and.returnValue(of([]));
    portal.getMyEducationQuestions.and.returnValue(of([]));
    portal.updateMyEducationProgress.and.returnValue(of(item()));
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);

    await TestBed.configureTestingModule({
      imports: [MyEducationComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientPortalService, useValue: portal },
        { provide: ToastService, useValue: toast },
        // Asking is hidden for now (core/education-questions-ui.ts); these specs keep the
        // dialog under test with the switch on. The hidden state has its own suite below.
        { provide: EDUCATION_QUESTIONS_UI, useValue: true },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(MyEducationComponent);
    component = fixture.componentInstance;
  });

  it('renders the empty state when nothing is assigned', () => {
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[data-testid="edu-empty"]')).not.toBeNull();
  });

  it('splits assigned from completed material', () => {
    portal.getMyEducation.and.returnValue(
      of([
        item({ resourceId: 'r-1' }),
        item({ resourceId: 'r-2', completedAt: '2026-08-01T09:00:00' }),
      ]),
    );
    fixture.detectChanges();

    expect(component.assigned().map((i) => i.resourceId)).toEqual(['r-1']);
    expect(component.completed().map((i) => i.resourceId)).toEqual(['r-2']);
  });

  it('surfaces a banner when unread warning-sign material is assigned', () => {
    portal.getMyEducation.and.returnValue(of([item({ isWarningSignContent: true })]));
    fixture.detectChanges();

    expect(
      fixture.nativeElement.querySelector('[data-testid="edu-warning-banner"]'),
    ).not.toBeNull();
  });

  it('does not warn when the warning-sign material is already completed', () => {
    portal.getMyEducation.and.returnValue(
      of([item({ isWarningSignContent: true, completedAt: '2026-08-01T09:00:00' })]),
    );
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[data-testid="edu-warning-banner"]')).toBeNull();
  });

  it('opening unread material records that reading started', () => {
    fixture.detectChanges();
    component.openReader(item());

    expect(portal.updateMyEducationProgress).toHaveBeenCalledWith('r-1', {
      progressPercentage: 1,
    });
    // Silent bookkeeping — the patient should not get a toast for opening a page.
    expect(toast.success).not.toHaveBeenCalled();
  });

  it('re-opening completed material does not reset its progress', () => {
    fixture.detectChanges();
    component.openReader(item({ completedAt: '2026-08-01T09:00:00', progressPercentage: 100 }));

    expect(portal.updateMyEducationProgress).not.toHaveBeenCalled();
  });

  it('marking complete sends 100% and toasts', () => {
    fixture.detectChanges();
    component.markComplete(item());

    expect(portal.updateMyEducationProgress).toHaveBeenCalledWith('r-1', {
      progressPercentage: 100,
    });
    expect(toast.success).toHaveBeenCalled();
  });

  it('confirming understanding sends the confirmation flag', () => {
    fixture.detectChanges();
    component.confirmUnderstanding(item({ completedAt: '2026-08-01T09:00:00' }));

    expect(portal.updateMyEducationProgress).toHaveBeenCalledWith('r-1', {
      progressPercentage: 100,
      confirmedUnderstanding: true,
    });
  });

  it('a failed save surfaces an error toast', () => {
    portal.updateMyEducationProgress.and.returnValue(throwError(() => new Error('500')));
    fixture.detectChanges();
    component.markComplete(item());

    expect(toast.error).toHaveBeenCalled();
  });

  it('rating sends the star value', () => {
    fixture.detectChanges();
    component.rate(item(), 4);
    expect(portal.updateMyEducationProgress).toHaveBeenCalledWith('r-1', { rating: 4 });
  });

  it('rejects a question that is too short without calling the service', () => {
    fixture.detectChanges();
    component.openAsk(null);
    component.askText = 'hm';
    component.submitQuestion();

    expect(portal.submitMyEducationQuestion).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalled();
  });

  it('submits a question about a specific resource', () => {
    portal.submitMyEducationQuestion.and.returnValue(of(question));
    fixture.detectChanges();
    component.openAsk(item());
    component.askText = 'Is this bleeding normal?';
    component.askUrgent = true;
    component.submitQuestion();

    expect(portal.submitMyEducationQuestion).toHaveBeenCalledWith({
      resourceId: 'r-1',
      questionText: 'Is this bleeding normal?',
      isUrgent: true,
    });
    expect(component.questions().length).toBe(1);
    expect(component.askOpen()).toBeFalse();
  });

  // QA D1130: "Poser une question" (no resource) did nothing: the dialog was
  // open only while askTarget() was not null, and the general ask sets null.
  it('the general "Poser une question" button opens the ask dialog, by a real click', () => {
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('[data-testid="ask-general"]')!.click();
    fixture.detectChanges();
    const overlay = host.querySelector('[data-testid="edu-ask-overlay"]');
    expect(overlay).withContext('the ask dialog is on screen').not.toBeNull();
    expect(overlay!.querySelector('.edu-ask-about')).withContext('no resource named').toBeNull();
    component.closeAsk();
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="edu-ask-overlay"]')).toBeNull();
  });

  it('submits a general question with no resource attached', () => {
    portal.submitMyEducationQuestion.and.returnValue(of(question));
    fixture.detectChanges();
    component.openAsk(null);
    component.askText = 'When is my next class?';
    component.submitQuestion();

    expect(portal.submitMyEducationQuestion).toHaveBeenCalledWith({
      resourceId: undefined,
      questionText: 'When is my next class?',
      isUrgent: false,
    });
  });

  it('with asking offered, a failed read of the questions is said too, never shown as « none »', () => {
    portal.getMyEducationQuestions.and.returnValue(throwError(() => new Error('offline')));
    fixture.detectChanges();
    component.selectTab('questions');
    fixture.detectChanges();
    const dom = fixture.nativeElement as HTMLElement;
    expect(dom.querySelector('[data-testid="edu-questions-failed"]')).not.toBeNull();
    expect(dom.querySelector('[data-testid="edu-no-questions"]')).toBeNull();
  });

  it('loads questions lazily, once, when the tab is opened', () => {
    portal.getMyEducationQuestions.and.returnValue(of([question]));
    fixture.detectChanges();

    component.selectTab('questions');
    component.selectTab('assigned');
    component.selectTab('questions');

    expect(portal.getMyEducationQuestions).toHaveBeenCalledTimes(1);
    expect(component.questions().length).toBe(1);
  });
});

/**
 * Owner decision 2026-12-26: a saved question reaches nobody (no notification, no in-basket
 * item, urgent or not), so asking is hidden until it does. Guard: with the app's own switch, no
 * control on the page can open the ask dialog or post a question, and what the patient already
 * asked stays readable with a neutral label (a question recorded by staff is listed here too).
 */
describe('MyEducationComponent while asking is hidden (core/education-questions-ui.ts)', () => {
  let portal: jasmine.SpyObj<PatientPortalService>;
  let fixture: ComponentFixture<MyEducationComponent>;
  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;

  const assigned = {
    progressId: 'p-1',
    resourceId: 'r-1',
    title: 'Warning signs in pregnancy',
    completedAt: null,
    progressPercentage: 0,
  } as unknown as PatientEducationItem;
  const saved = (overrides: Record<string, unknown> = {}) =>
    ({
      id: 'q-1',
      questionText: 'Is this bleeding normal?',
      isUrgent: true,
      isAnswered: false,
      answerText: null,
      createdAt: '2026-12-01T10:00:00',
      ...overrides,
    }) as never;

  function boot(questions: unknown[]): MyEducationComponent {
    portal = jasmine.createSpyObj<PatientPortalService>('PatientPortalService', [
      'getMyEducation',
      'getMyEducationItem',
      'updateMyEducationProgress',
      'getMyEducationQuestions',
      'submitMyEducationQuestion',
    ]);
    portal.getMyEducation.and.returnValue(of([assigned]));
    portal.getMyEducationQuestions.and.returnValue(of(questions as PatientEducationQuestion[]));
    portal.updateMyEducationProgress.and.returnValue(of(assigned));
    TestBed.configureTestingModule({
      imports: [MyEducationComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientPortalService, useValue: portal },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    fixture = TestBed.createComponent(MyEducationComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  afterEach(() => TestBed.resetTestingModule());

  it('the switch is off', () => {
    expect(EDUCATION_QUESTIONS_UI_AVAILABLE).toBeFalse();
  });

  it('offers no way to ask: no button on the page, on a card or in the reader, and no urgent box', () => {
    const component = boot([]);
    expect(host().querySelector('[data-testid="ask-general"]')).toBeNull();
    component.openReader(assigned);
    fixture.detectChanges();
    const labels = Array.from(host().querySelectorAll('button')).map((b) => b.textContent ?? '');
    expect(labels.filter((label) => /PORTAL\.EDUCATION\.ASK/.test(label))).toEqual([]);
    expect(host().querySelector('[data-testid="edu-ask-overlay"]')).toBeNull();
    expect(host().querySelector('.edu-urgent-check')).toBeNull();
  });

  it('the dialog cannot be opened and nothing is posted, even when called directly', () => {
    const component = boot([]);
    component.openAsk(null);
    component.openAsk(assigned);
    fixture.detectChanges();
    expect(component.askOpen()).toBeFalse();
    expect(host().querySelector('[data-testid="edu-ask-overlay"]')).toBeNull();
    component.askText = 'Is this bleeding normal?';
    component.askUrgent = true;
    component.submitQuestion();
    expect(portal.submitMyEducationQuestion).not.toHaveBeenCalled();
  });

  it('a patient who never asked sees no questions tab', () => {
    boot([]);
    expect(portal.getMyEducationQuestions).toHaveBeenCalledTimes(1);
    expect(host().querySelector('[data-testid="tab-questions"]')).toBeNull();
    expect(host().querySelector('[data-testid="tab-assigned"]')).not.toBeNull();
  });

  it('a failed read of the history is said, with a retry: the tab is not hidden as if empty', () => {
    const component = boot([]);
    // boot() answered an empty list; start again with a read that fails.
    TestBed.resetTestingModule();
    portal.getMyEducationQuestions.and.returnValue(throwError(() => new Error('offline')));
    TestBed.configureTestingModule({
      imports: [MyEducationComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientPortalService, useValue: portal },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    fixture = TestBed.createComponent(MyEducationComponent);
    fixture.detectChanges();
    const failed = fixture.componentInstance;
    expect(component.questionsFailed()).toBeFalse();
    expect(failed.questionsFailed()).toBeTrue();
    const tab = host().querySelector<HTMLButtonElement>('[data-testid="tab-questions"]');
    expect(tab).withContext('the tab stays: it is where the patient retries').not.toBeNull();

    // Opening the tab reads again; still failing, the failure is said and nothing reads « none ».
    tab!.click();
    fixture.detectChanges();
    const alert = host().querySelector('[data-testid="edu-questions-failed"]');
    expect(alert?.getAttribute('role')).toBe('alert');
    expect(alert?.textContent).toContain('PORTAL.EDUCATION.QUESTIONS_LOAD_FAILED');
    expect(host().querySelector('[data-testid="edu-no-questions"]')).toBeNull();

    // The retry button reads again; the saved question and its answer come back.
    portal.getMyEducationQuestions.and.returnValue(
      of([saved({ isAnswered: true, answerText: 'Come in today.' })] as PatientEducationQuestion[]),
    );
    alert!.querySelector<HTMLButtonElement>('button')!.click();
    fixture.detectChanges();
    expect(failed.questionsFailed()).toBeFalse();
    expect(host().querySelector('[data-testid="edu-questions-failed"]')).toBeNull();
    expect(host().querySelector('[data-testid="edu-questions-list"]')?.textContent).toContain(
      'Come in today.',
    );
  });

  /** A page whose first read of the history fails, with the questions tab opened. */
  function bootFailedOnTab(): MyEducationComponent {
    boot([]);
    TestBed.resetTestingModule();
    portal.getMyEducationQuestions.and.returnValue(throwError(() => new Error('offline')));
    TestBed.configureTestingModule({
      imports: [MyEducationComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientPortalService, useValue: portal },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    fixture = TestBed.createComponent(MyEducationComponent);
    fixture.detectChanges();
    host().querySelector<HTMLButtonElement>('[data-testid="tab-questions"]')!.click();
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  it('while a retry is pending the tab stays, and nothing says « none » or « failed »', () => {
    const component = bootFailedOnTab();
    const pending = new Subject<PatientEducationQuestion[]>();
    portal.getMyEducationQuestions.and.returnValue(pending);
    const calls = portal.getMyEducationQuestions.calls.count();

    host().querySelector<HTMLButtonElement>('[data-testid="edu-questions-failed"] button')!.click();
    fixture.detectChanges();

    expect(component.questionsLoading()).toBeTrue();
    expect(host().querySelector('[data-testid="tab-questions"]'))
      .withContext('the tab stays while the retry is pending')
      .not.toBeNull();
    expect(component.activeTab()).toBe('questions');
    expect(
      host().querySelector('[data-testid="edu-questions-loading"]')?.getAttribute('role'),
    ).toBe('status');
    expect(host().querySelector('[data-testid="edu-no-questions"]')).toBeNull();
    expect(host().querySelector('[data-testid="edu-questions-failed"]')).toBeNull();

    // A second click while pending starts no second read.
    component.loadQuestions();
    expect(portal.getMyEducationQuestions.calls.count()).toBe(calls + 1);

    // The saved question arrives: it is listed, on the same tab.
    pending.next([saved({ isAnswered: true, answerText: 'Come in today.' })]);
    pending.complete();
    fixture.detectChanges();
    expect(component.questionsLoading()).toBeFalse();
    expect(component.questionsFailed()).toBeFalse();
    expect(host().querySelector('[data-testid="edu-questions-loading"]')).toBeNull();
    expect(host().querySelector('[data-testid="edu-questions-list"]')?.textContent).toContain(
      'Come in today.',
    );
  });

  it('a pending retry that fails again says so again, with the retry still offered', () => {
    const component = bootFailedOnTab();
    const pending = new Subject<PatientEducationQuestion[]>();
    portal.getMyEducationQuestions.and.returnValue(pending);
    component.loadQuestions();
    fixture.detectChanges();
    pending.error(new Error('offline'));
    fixture.detectChanges();
    expect(component.questionsLoading()).toBeFalse();
    expect(host().querySelector('[data-testid="tab-questions"]')).not.toBeNull();
    expect(host().querySelector('[data-testid="edu-questions-failed"] button')).not.toBeNull();
    expect(host().querySelector('[data-testid="edu-no-questions"]')).toBeNull();
  });

  it('a pending retry that finds nothing hides the tab and returns to Assigned', () => {
    const component = bootFailedOnTab();
    const pending = new Subject<PatientEducationQuestion[]>();
    portal.getMyEducationQuestions.and.returnValue(pending);
    component.loadQuestions();
    fixture.detectChanges();
    expect(component.activeTab()).toBe('questions');

    pending.next([]);
    pending.complete();
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="tab-questions"]')).toBeNull();
    expect(component.activeTab()).toBe('assigned');
    expect(
      host().querySelector('[data-testid="tab-assigned"]')?.classList.contains('active'),
    ).toBeTrue();
    expect(host().querySelector('[data-testid="edu-no-questions"]')).toBeNull();
    expect(host().textContent).toContain('Warning signs in pregnancy');
  });

  it('the first read, while pending, shows no tab and never « none »', () => {
    boot([]);
    TestBed.resetTestingModule();
    const pending = new Subject<PatientEducationQuestion[]>();
    portal.getMyEducationQuestions.and.returnValue(pending);
    TestBed.configureTestingModule({
      imports: [MyEducationComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PatientPortalService, useValue: portal },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });
    fixture = TestBed.createComponent(MyEducationComponent);
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="edu-no-questions"]')).toBeNull();
    pending.next([saved()]);
    pending.complete();
    fixture.detectChanges();
    expect(host().querySelector('[data-testid="tab-questions"]')).not.toBeNull();
  });

  it('saved questions stay readable: what to do instead, a neutral label, and any answer', () => {
    const component = boot([
      saved(),
      saved({ id: 'q-2', isAnswered: true, answerText: 'Come in today.' }),
    ]);
    const tab = host().querySelector<HTMLButtonElement>('[data-testid="tab-questions"]');
    expect(tab).withContext('the tab is kept for a patient with a history').not.toBeNull();
    tab!.click();
    fixture.detectChanges();
    expect(portal.getMyEducationQuestions).toHaveBeenCalledTimes(1);
    expect(component.questions().length).toBe(2);
    const note = host().querySelector('[data-testid="edu-questions-closed"]');
    expect(note?.getAttribute('role')).toBe('note');
    expect(note?.textContent).toContain('PORTAL.EDUCATION.QUESTIONS_CLOSED');
    const list = host().querySelector('[data-testid="edu-questions-list"]')!;
    expect(list.textContent).toContain('Is this bleeding normal?');
    expect(list.textContent).toContain('Come in today.');
    expect(list.textContent).toContain('PORTAL.EDUCATION.QUESTION_NO_ANSWER');
    // No claim about delivery either way: staff may have recorded the question themselves.
    expect(list.textContent).not.toContain('PORTAL.EDUCATION.AWAITING_ANSWER');
  });
});
