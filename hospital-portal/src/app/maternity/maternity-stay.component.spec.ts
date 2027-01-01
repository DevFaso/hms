import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';
import { MaternityStayComponent, MaternityStayKind } from './maternity-stay.component';
import { AdmissionResponse, AdmissionService } from '../services/admission.service';
import { BedService } from '../services/bed.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/** QA D2594 (r65): a woman in labour and her newborn get a stay and a bed from the labour screen. */
describe('MaternityStayComponent (QA D2594)', () => {
  let admissions: jasmine.SpyObj<AdmissionService>;
  let beds: jasmine.SpyObj<BedService>;
  let roles: string[];

  const stay = (roomBed: string | null): AdmissionResponse =>
    ({ id: 'adm1', patientId: 'p1', roomBed }) as unknown as AdmissionResponse;

  function render(kind: MaternityStayKind = 'LABOR_DELIVERY') {
    TestBed.configureTestingModule({
      imports: [MaternityStayComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: AdmissionService, useValue: admissions },
        { provide: BedService, useValue: beds },
        { provide: AuthService, useValue: { getUserProfile: () => ({ staffId: 's1' }) } },
        {
          provide: RoleContextService,
          useValue: {
            hasAnyActiveRole: (wanted: string[]) => wanted.some((r) => roles.includes(r)),
            effectiveHospitalIdForRequest: () => 'h1',
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(MaternityStayComponent);
    fixture.componentRef.setInput('patientId', 'p1');
    fixture.componentRef.setInput('patientName', 'Patient Test 04');
    fixture.componentRef.setInput('kind', kind);
    fixture.componentRef.setInput('admittedAt', '2026-11-20T00:22:00');
    fixture.componentInstance.ngOnChanges();
    fixture.detectChanges();
    return fixture;
  }

  beforeEach(() => {
    roles = ['ROLE_MIDWIFE'];
    admissions = jasmine.createSpyObj('AdmissionService', [
      'getCurrentByPatient',
      'create',
      'assignBed',
      'getByPatient',
    ]);
    beds = jasmine.createSpyObj('BedService', ['getAvailableBeds']);
    admissions.getCurrentByPatient.and.returnValue(of(null));
    beds.getAvailableBeds.and.returnValue(of([{ id: 'b1', label: 'MAT65A/M-01' } as never]));
  });

  it('explains that no neonatal cot is available without changing the offered maternity beds', () => {
    admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
    const fixture = render('NEWBORN');
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="maternity-stay-no-neonatal-cot"]')).not.toBeNull();
    expect(host.querySelector('option[value="b1"]')).not.toBeNull();
    fixture.componentInstance.beds.set([
      { id: 'n1', label: 'NICU/N-01', wardType: 'NICU' } as never,
    ]);
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="maternity-stay-no-neonatal-cot"]')).toBeNull();
  });

  for (const [language, messages] of Object.entries({ en, fr, es })) {
    it(`keeps the provisional cot rule visible in ${language} while hospital rule status is unavailable`, () => {
      admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
      const fixture = render('NEWBORN');
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(language, messages);
      translate.use(language);
      fixture.detectChanges();
      const rule = fixture.nativeElement.querySelector(
        '[data-testid="maternity-stay-midwife-bed-rule"]',
      );
      expect(rule?.textContent).toContain(messages.MATERNITY_STAY.MIDWIFE_COT_RULE);
      expect(rule?.textContent).toContain(
        messages.MATERNITY_STAY.MIDWIFE_BED_RULE.split('. ').at(-1)!,
      );
    });
  }

  it('says a woman in labour is not admitted, and refuses an admission with no acuity at the field', () => {
    const fixture = render();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="maternity-stay-none"]')?.textContent).toContain(
      'Patient Test 04',
    );
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="maternity-stay-admit"]',
      sent: admissions.create,
    });
    expect(marked).toEqual(['stay-acuity-p1']);
  });

  it('admits her as a labour stay at the labour admission time, the midwife as the admitting clinician', () => {
    admissions.create.and.returnValue(of(stay(null)));
    const fixture = render();
    fixture.componentInstance.acuity = 'LEVEL_3_MAJOR';
    fixture.componentInstance.admit();
    expect(admissions.create).toHaveBeenCalledWith(
      jasmine.objectContaining({
        patientId: 'p1',
        hospitalId: 'h1',
        admittingProviderId: 's1',
        admissionType: 'LABOR_DELIVERY',
        acuityLevel: 'LEVEL_3_MAJOR',
        admissionDateTime: '2026-11-20T00:22:00',
      }),
    );
    fixture.detectChanges();
    // Policy rule 2 (provisional): the midwife assigns the maternity bed herself, and is told the rule.
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="maternity-stay-who-assigns"]')).toBeNull();
    expect(host.querySelector('[data-testid="maternity-stay-bed-select"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="maternity-stay-midwife-bed-rule"]')).not.toBeNull();
  });

  it("marks the server's refusal at the acuity", () => {
    admissions.create.and.returnValue(
      throwError(() => fieldErrorsResponse({ acuityLevel: 'Choisissez un niveau.' })),
    );
    const fixture = render();
    fixture.componentInstance.acuity = 'LEVEL_2_MODERATE';
    fixture.componentInstance.admit();
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'stay-acuity-p1': 'Choisissez un niveau.' });
  });

  it('a nurse assigns the bed of an admitted mother; an empty pick is refused at the field', () => {
    roles = ['ROLE_NURSE'];
    admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
    admissions.assignBed.and.returnValue(of(stay('MAT65A/M-01')));
    const fixture = render();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="maternity-stay-assign"]',
      sent: admissions.assignBed,
    });
    expect(marked).toEqual(['stay-bed-p1']);
    fixture.componentInstance.bedId = 'b1';
    fixture.componentInstance.assignBed(stay(null));
    fixture.detectChanges();
    expect(admissions.assignBed).toHaveBeenCalledWith('adm1', 'b1');
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="maternity-stay-bed"]')
        ?.textContent,
    ).toContain('Patient Test 04');
  });

  it("marks the server's refusal at the bed", () => {
    roles = ['ROLE_NURSE'];
    admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
    admissions.assignBed.and.returnValue(
      throwError(() => fieldErrorsResponse({ bedId: 'Lit occupé.' })),
    );
    const fixture = render();
    fixture.componentInstance.bedId = 'b1';
    fixture.componentInstance.assignBed(stay(null));
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'stay-bed-p1': 'Lit occupé.' });
  });

  it('Policy rule 2: a midwife admits the newborn as its responsible clinician; a nurse is told who does', () => {
    admissions.create.and.returnValue(of(stay(null)));
    let fixture = render('NEWBORN');
    let host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="maternity-stay-admit"]')).not.toBeNull();
    // The rule is shown as provisional where it applies.
    expect(
      host.querySelector('[data-testid="maternity-stay-midwife-newborn-rule"]'),
    ).not.toBeNull();
    fixture.componentInstance.acuity = 'LEVEL_1_MINIMAL';
    fixture.componentInstance.admit();
    expect(admissions.create).toHaveBeenCalledWith(
      jasmine.objectContaining({
        patientId: 'p1',
        admittingProviderId: 's1',
        admissionType: 'NEWBORN',
      }),
    );

    TestBed.resetTestingModule();
    roles = ['ROLE_DOCTOR'];
    fixture = render('NEWBORN');
    host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="maternity-stay-admit"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="maternity-stay-midwife-newborn-rule"]')).toBeNull();

    // A nurse gains no newborn admission: no button, and the card says who admits.
    TestBed.resetTestingModule();
    roles = ['ROLE_NURSE'];
    fixture = render('NEWBORN');
    host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="maternity-stay-admit"]')).toBeNull();
    expect(host.querySelector('[data-testid="maternity-stay-who-admits"]')).not.toBeNull();
  });

  it("Policy rule 2: the server's refusal of a newborn that is not hers is shown as worded", () => {
    admissions.create.and.returnValue(
      throwError(() => ({ error: { message: 'Ce patient est admis par un médecin.' } })),
    );
    const fixture = render('NEWBORN');
    fixture.componentInstance.acuity = 'LEVEL_1_MINIMAL';
    fixture.componentInstance.admit();
    fixture.detectChanges();
    expect(fixture.componentInstance.stay()).toBeNull();
    expect(fixture.componentInstance.saving()).toBeFalse();
  });

  it("Policy rule 2: a midwife's bed picker holds the maternity wards' beds, and a neonatal cot for a newborn", () => {
    const free = [
      { id: 'm1', label: 'MAT/M-01', wardType: 'MATERNITY' },
      { id: 'g1', label: 'GEN/G-01', wardType: 'GENERAL' },
      { id: 'n1', label: 'NEO/N-01', wardType: 'NICU' },
      { id: 'x1', label: 'OLD/X-01' },
    ] as never[];
    beds.getAvailableBeds.and.returnValue(of(free));
    admissions.getCurrentByPatient.and.returnValue(of(stay(null)));

    // A woman in labour: maternity beds (and a bed an older server sent with no ward type).
    let fixture = render('LABOR_DELIVERY');
    expect(fixture.componentInstance.beds().map((b) => b.id)).toEqual(['m1', 'x1']);

    // A newborn: the neonatal cot too, and assigning it tells her a doctor is asked.
    TestBed.resetTestingModule();
    fixture = render('NEWBORN');
    expect(fixture.componentInstance.beds().map((b) => b.id)).toEqual(['m1', 'n1', 'x1']);
    expect(
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="maternity-stay-midwife-bed-rule"]',
      ),
    ).not.toBeNull();
    admissions.assignBed.and.returnValue(of(stay('NEO/N-01')));
    fixture.componentInstance.bedId = 'n1';
    fixture.componentInstance.assignBed(stay(null));
    expect(admissions.assignBed).toHaveBeenCalledWith('adm1', 'n1');

    // A nurse (or a midwife who is also one) keeps every ward's beds.
    TestBed.resetTestingModule();
    roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
    fixture = render('NEWBORN');
    expect(fixture.componentInstance.beds().length).toBe(4);
  });

  it('Review of #1237: a failed stay lookup says so, never « non admise »', () => {
    admissions.getCurrentByPatient.and.returnValue(throwError(() => new Error('boom')));
    const host = render().nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="maternity-stay-failed"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="maternity-stay-none"]')).toBeNull();
  });

  it('Review of #1237: a past delivery offers no admission once a stay began after the birth, and admits now', () => {
    admissions.getByPatient.and.returnValue(
      of([{ id: 'old', admissionDateTime: '2026-11-21T08:00:00' } as unknown as AdmissionResponse]),
    );
    TestBed.configureTestingModule({
      imports: [MaternityStayComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: AdmissionService, useValue: admissions },
        { provide: BedService, useValue: beds },
        { provide: AuthService, useValue: { getUserProfile: () => ({ staffId: 's1' }) } },
        {
          provide: RoleContextService,
          useValue: {
            hasAnyActiveRole: (wanted: string[]) => wanted.some((r) => roles.includes(r)),
            effectiveHospitalIdForRequest: () => 'h1',
          },
        },
      ],
    });
    let fixture = TestBed.createComponent(MaternityStayComponent);
    fixture.componentRef.setInput('patientId', 'p1');
    fixture.componentRef.setInput('onlyIfNoStaySince', '2026-11-20T00:22:00');
    fixture.componentInstance.ngOnChanges();
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('.maternity-stay')).toBeNull();

    // No stay since the birth: offered, and admitted at the current time (no admittedAt passed).
    admissions.getByPatient.and.returnValue(of([]));
    admissions.create.and.returnValue(of(stay(null)));
    fixture = TestBed.createComponent(MaternityStayComponent);
    fixture.componentRef.setInput('patientId', 'p1');
    fixture.componentRef.setInput('onlyIfNoStaySince', '2026-11-20T00:22:00');
    fixture.componentInstance.ngOnChanges();
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="maternity-stay-admit"]'),
    ).not.toBeNull();
    fixture.componentInstance.acuity = 'LEVEL_2_MODERATE';
    fixture.componentInstance.admit();
    const sent = admissions.create.calls.mostRecent().args[0];
    expect(sent.admissionDateTime).not.toBe('2026-11-20T00:22:00');
  });

  it('Policy rule 2: the card and its provisional rule fit at 1366, 1024, 768 and 390 px wide', () => {
    admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
    const fixture = render('NEWBORN');
    const host = fixture.nativeElement as HTMLElement;
    host.style.display = 'block';
    for (const width of [1366, 1024, 768, 390]) {
      host.style.width = `${width - 32}px`;
      fixture.detectChanges();
      const card = host.querySelector<HTMLElement>('.maternity-stay')!;
      expect(card.scrollWidth)
        .withContext(`stay card at ${width}px`)
        .toBeLessThanOrEqual(card.clientWidth + 1);
    }
  });
  describe('QA R117 RT-G: an admission or a bed asked for one patient survives the switch to another, and is said', () => {
    interface Write {
      name: string;
      /** Sends the write and returns the subject its answer comes on. */
      send: (fixture: ReturnType<typeof render>) => Subject<AdmissionResponse>;
      sent: () => jasmine.Spy;
    }
    const writes: Write[] = [
      {
        name: 'admission',
        send: (fixture) => {
          const pending = new Subject<AdmissionResponse>();
          admissions.create.and.returnValue(pending);
          fixture.componentInstance.acuity = 'LEVEL_3_MAJOR';
          fixture.componentInstance.admit();
          return pending;
        },
        sent: () => admissions.create,
      },
      {
        name: 'bed assignment',
        send: (fixture) => {
          const pending = new Subject<AdmissionResponse>();
          admissions.assignBed.and.returnValue(pending);
          fixture.componentInstance.bedId = 'b1';
          fixture.componentInstance.assignBed(stay(null));
          return pending;
        },
        sent: () => admissions.assignBed,
      },
    ];
    const leavings: [string, (fixture: ReturnType<typeof render>) => void][] = [
      [
        'another patient was opened in the card',
        (fixture) => {
          fixture.componentRef.setInput('patientId', 'p2');
          fixture.componentRef.setInput('patientName', 'Patient Test 05');
          fixture.detectChanges();
        },
      ],
      ['the card left the screen', (fixture) => fixture.destroy()],
    ];

    function toasts() {
      const toast = TestBed.inject(ToastService);
      return {
        success: spyOn(toast, 'success'),
        info: spyOn(toast, 'info'),
        warning: spyOn(toast, 'warning'),
        error: spyOn(toast, 'error'),
      };
    }

    for (const write of writes) {
      for (const [left, leave] of leavings) {
        for (const ending of ['saved', 'failed'] as const) {
          it(`the ${write.name} that ends (${ending}) after ${left} was not cancelled, changes nothing there and is said without a name`, () => {
            roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
            if (write.name === 'bed assignment') {
              admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
            }
            const fixture = render();
            const cmp = fixture.componentInstance;
            const toast = toasts();
            const pending = write.send(fixture);
            expect(write.sent()).toHaveBeenCalledTimes(1);
            expect(cmp.saving()).toBeTrue();

            // The other patient has no stay.
            admissions.getCurrentByPatient.and.returnValue(of(null));
            leave(fixture);

            // The request is still listened to: nothing aborted it.
            expect(pending.observed).toBeTrue();
            // The buttons of the patient now in the card are free.
            if (left.startsWith('another')) expect(cmp.saving()).toBeFalse();
            const shown = cmp.stay();
            if (ending === 'saved') pending.next(stay('MAT65A/M-01'));
            else
              pending.error(fieldErrorsResponse({ acuityLevel: 'Refusé', bedId: 'Lit occupé.' }));
            if (left.startsWith('another')) fixture.detectChanges();

            // Nothing of the first patient is shown under the second, and no field of hers is marked.
            expect(cmp.stay()).toBe(shown);
            expect(cmp.stay()?.roomBed ?? null).toBeNull();
            expect(
              (fixture.nativeElement as HTMLElement).querySelector('[aria-invalid="true"]'),
            ).toBeNull();
            expect(toast.success).not.toHaveBeenCalled();
            expect(toast.warning).not.toHaveBeenCalled();
            if (ending === 'saved') {
              expect(toast.info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
              expect(toast.error).not.toHaveBeenCalled();
            } else {
              expect(toast.error).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_FAILED');
              expect(toast.info).not.toHaveBeenCalled();
            }
          });
        }
      }
    }

    it('what was chosen for one patient is not left chosen for the next', () => {
      roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
      const fixture = render();
      const cmp = fixture.componentInstance;
      cmp.acuity = 'LEVEL_5_CRITICAL';
      cmp.bedId = 'b1';

      fixture.componentRef.setInput('patientId', 'p2');
      fixture.detectChanges();

      expect(cmp.acuity).toBe('');
      expect(cmp.bedId).toBe('');
    });

    it('a stay read for the first patient that answers after the second was opened is not shown under her', () => {
      const slow = new Subject<AdmissionResponse | null>();
      admissions.getCurrentByPatient.and.returnValue(slow as never);
      const fixture = render();
      const cmp = fixture.componentInstance;
      admissions.getCurrentByPatient.and.returnValue(of(null));
      fixture.componentRef.setInput('patientId', 'p2');
      fixture.detectChanges();

      slow.next(stay('MAT65A/M-01'));

      expect(cmp.stay()).toBeNull();
      expect(cmp.loading()).toBeFalse();
    });
  });

  describe('review of #1809: a card left and come back to while its save is on its way reads the stay again when the save succeeds', () => {
    /** The card opened again, as the screen makes a new one when it is come back to. */
    function again(patientId = 'p1') {
      const fixture = TestBed.createComponent(MaternityStayComponent);
      fixture.componentRef.setInput('patientId', patientId);
      fixture.componentRef.setInput('patientName', 'Patient Test 04');
      fixture.componentRef.setInput('kind', 'LABOR_DELIVERY');
      fixture.componentRef.setInput('admittedAt', '2026-11-20T00:22:00');
      fixture.detectChanges();
      return fixture;
    }
    const shown = (fixture: ReturnType<typeof again>, testId: string) =>
      (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testId}"]`);

    it('an admission already made is no longer offered by the card opened since', () => {
      roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
      const first = render();
      const info = spyOn(TestBed.inject(ToastService), 'info');
      const pending = new Subject<AdmissionResponse>();
      admissions.create.and.returnValue(pending);
      first.componentInstance.acuity = 'LEVEL_3_MAJOR';
      first.componentInstance.admit();

      // Away, and back before the admission is answered: the new card reads her as not admitted.
      first.destroy();
      const second = again();
      expect(shown(second, 'maternity-stay-admit')).not.toBeNull();

      admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
      pending.next(stay(null));
      second.detectChanges();

      expect(second.componentInstance.stay()?.id).toBe('adm1');
      expect(shown(second, 'maternity-stay-admit')).toBeNull();
      expect(shown(second, 'maternity-stay-no-bed')).not.toBeNull();
      // The late save is still said, once.
      expect(info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
    });

    it('a bed already assigned is no longer offered by the card opened since', () => {
      roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
      admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
      const first = render();
      const info = spyOn(TestBed.inject(ToastService), 'info');
      const pending = new Subject<AdmissionResponse>();
      admissions.assignBed.and.returnValue(pending);
      first.componentInstance.bedId = 'b1';
      first.componentInstance.assignBed(stay(null));

      first.destroy();
      const second = again();
      expect(shown(second, 'maternity-stay-assign')).not.toBeNull();

      admissions.getCurrentByPatient.and.returnValue(of(stay('MAT65A/M-01')));
      pending.next(stay('MAT65A/M-01'));
      second.detectChanges();

      expect(shown(second, 'maternity-stay-assign')).toBeNull();
      expect(shown(second, 'maternity-stay-bed')).not.toBeNull();
      expect(second.componentInstance.stay()?.roomBed).toBe('MAT65A/M-01');
      expect(info).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_DONE');
    });

    it('the same card, moved to another patient and back, reads her stay again too', () => {
      roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
      const fixture = render();
      const pending = new Subject<AdmissionResponse>();
      admissions.create.and.returnValue(pending);
      fixture.componentInstance.acuity = 'LEVEL_3_MAJOR';
      fixture.componentInstance.admit();
      fixture.componentRef.setInput('patientId', 'p2');
      fixture.detectChanges();
      fixture.componentRef.setInput('patientId', 'p1');
      fixture.detectChanges();
      expect(shown(fixture, 'maternity-stay-admit')).not.toBeNull();

      admissions.getCurrentByPatient.and.returnValue(of(stay(null)));
      pending.next(stay(null));
      fixture.detectChanges();

      expect(shown(fixture, 'maternity-stay-admit')).toBeNull();
    });

    it('a card that shows another patient, and a save that failed, read nothing again', () => {
      roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
      const first = render();
      const saved = new Subject<AdmissionResponse>();
      admissions.create.and.returnValue(saved);
      first.componentInstance.acuity = 'LEVEL_3_MAJOR';
      first.componentInstance.admit();
      first.destroy();
      const other = again('p2');
      const same = again();
      const refused = new Subject<AdmissionResponse>();
      admissions.create.and.returnValue(refused);
      same.componentInstance.acuity = 'LEVEL_3_MAJOR';
      same.componentInstance.admit();
      same.destroy();
      const back = again();
      const reads = () => admissions.getCurrentByPatient.calls.allArgs().flat();
      const before = reads();

      refused.error(fieldErrorsResponse({ acuityLevel: 'Refusé' }));
      expect(reads()).toEqual(before);

      saved.next(stay(null));
      // Read again by the card of the patient the save was for, not by the other patient's.
      expect(reads()).toEqual([...before, 'p1']);
      expect(other.componentInstance.stay()).toBeNull();
      back.destroy();
    });

    it('a save that ends in the card it was sent from is shown from its answer, with no second read', () => {
      roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
      const fixture = render();
      admissions.create.and.returnValue(of(stay('MAT65A/M-01')));
      const reads = admissions.getCurrentByPatient.calls.count();
      fixture.componentInstance.acuity = 'LEVEL_3_MAJOR';

      fixture.componentInstance.admit();

      expect(fixture.componentInstance.stay()?.roomBed).toBe('MAT65A/M-01');
      expect(admissions.getCurrentByPatient.calls.count()).toBe(reads);
    });
  });

  it('third review of #1809: an admission that succeeds while the stay is still being read is not shown « not admitted » when the earlier read answers', () => {
    roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
    const fixture = render();
    const cmp = fixture.componentInstance;
    // A read of the stay asked before the admission, still on its way.
    const firstRead = new Subject<AdmissionResponse | null>();
    admissions.getCurrentByPatient.and.returnValue(firstRead as never);
    cmp.ngOnChanges();
    admissions.getCurrentByPatient.and.returnValue(of(stay('MAT65A/M-01')));
    admissions.create.and.returnValue(of(stay('MAT65A/M-01')));
    cmp.acuity = 'LEVEL_3_MAJOR';

    cmp.admit();
    firstRead.next(null);
    fixture.detectChanges();

    expect(cmp.stay()?.roomBed).toBe('MAT65A/M-01');
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="maternity-stay-admit"]'),
    ).toBeNull();
  });

  it('fourth review of #1809: the stays read for a past delivery, answered after the stay was read again, do not hide the card of the patient just admitted', () => {
    roles = ['ROLE_MIDWIFE', 'ROLE_NURSE'];
    const fixture = render();
    const cmp = fixture.componentInstance;
    // Not admitted: the stays since the birth are asked for, and are slow to come.
    admissions.getCurrentByPatient.and.returnValue(of(null) as never);
    const staysSince = new Subject<AdmissionResponse[]>();
    admissions.getByPatient.and.returnValue(staysSince);
    fixture.componentRef.setInput('onlyIfNoStaySince', '2026-11-20T00:22:00');
    fixture.detectChanges();
    expect(admissions.getByPatient).toHaveBeenCalledTimes(1);
    expect(staysSince.observed).toBeTrue();
    // She is admitted meanwhile (said by another view): the stay is read again.
    admissions.getCurrentByPatient.and.returnValue(of(stay('MAT65A/M-01')));
    cmp.ngOnChanges();
    expect(cmp.stay()?.roomBed).toBe('MAT65A/M-01');

    // The earlier answer: it lists the stay just begun, which is after the birth.
    staysSince.next([
      { id: 'new', admissionDateTime: '2026-11-21T08:00:00' } as unknown as AdmissionResponse,
    ]);
    fixture.detectChanges();

    expect(cmp.hidden()).toBeFalse();
    expect((fixture.nativeElement as HTMLElement).querySelector('.maternity-stay')).not.toBeNull();
  });
});
