import { LOCALE_ID } from '@angular/core';
import { registerLocaleData } from '@angular/common';
import localeFr from '@angular/common/locales/fr';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of, throwError, takeUntil } from 'rxjs';
import { ControlledRegisterComponent } from './controlled-register';
import { PharmacyService } from '../services/pharmacy.service';
import { ToastService } from '../core/toast.service';
import { DocumentContextService } from '../core/document-context.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('ControlledRegisterComponent (QA D967)', () => {
  let fixture: ComponentFixture<ControlledRegisterComponent>;
  let component: ControlledRegisterComponent;
  let svc: jasmine.SpyObj<PharmacyService>;
  let toast: jasmine.SpyObj<ToastService>;

  const register = {
    pharmacyId: 'ph-1',
    pharmacyName: 'Pharmacie centrale',
    from: '2026-10-01',
    to: '2026-10-27',
    truncated: false,
    drugs: [
      {
        inventoryItemId: 'inv-mor',
        medicationName: 'Morphine 10 mg',
        unit: 'ampoule',
        openingBalance: 70,
        closingBalance: 88,
        quantityOnHand: 86,
        entries: [
          {
            transactionId: 't-1',
            occurredAt: '2026-10-27T09:00:00',
            movementType: 'DISPENSE',
            quantity: -2,
            lotNumber: 'R16-MOR-01',
            balanceAfter: 88,
            patientName: 'Awa Sanou',
            prescriberName: 'Issa Kaboré',
            recordedBy: 'Mariam Traoré',
            witnessedBy: 'Paul Zongo',
            reason: 'Délivrance sur ordonnance',
          },
        ],
      },
    ],
  };

  beforeAll(() => registerLocaleData(localeFr));

  it('formats signed fractional movements in French', () => {
    expect(component.signed(0.5)).toBe('+0,5');
    expect(component.signed(-0.25)).toBe('-0,25');
  });

  beforeEach(async () => {
    svc = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listStores',
      'listInventoryByPharmacy',
      'getControlledRegister',
      'exportControlledRegister',
    ]);
    svc.listStores.and.returnValue(
      of({ content: [{ id: 'ph-1', name: 'Pharmacie centrale' }] }) as never,
    );
    svc.listInventoryByPharmacy.and.returnValue(
      of({
        data: {
          content: [
            { id: 'inv-mor', medicationName: 'Morphine 10 mg', controlled: true },
            { id: 'inv-pcm', medicationName: 'Paracétamol', controlled: false },
          ],
        },
      }) as never,
    );
    svc.getControlledRegister.and.returnValue(of({ data: register }) as never);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    await TestBed.configureTestingModule({
      imports: [ControlledRegisterComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: LOCALE_ID, useValue: 'fr' },
        { provide: PharmacyService, useValue: svc },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(ControlledRegisterComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('QA r117: pharmacies that could not be read are not « no pharmacy »; « Réessayer » reads them again', () => {
    svc.listStores.and.returnValue(throwError(() => ({ status: 504 })) as never);
    const failed = TestBed.createComponent(ControlledRegisterComponent);
    failed.detectChanges();
    const el = failed.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('pharmacies-load-failed')).not.toBeNull();
    expect(shown('no-pharmacy-hint')).toBeNull();

    svc.listStores.and.returnValue(
      of({ content: [{ id: 'ph-1', name: 'Pharmacie centrale' }] }) as never,
    );
    shown('pharmacies-load-failed')!.querySelector('button')!.click();
    failed.detectChanges();
    expect(shown('pharmacies-load-failed')).toBeNull();
    expect(failed.componentInstance.pharmacies().length).toBe(1);
  });

  it('loads the first pharmacy’s register for the month so far', () => {
    expect(svc.getControlledRegister).toHaveBeenCalledWith(
      'ph-1',
      component.from,
      component.to,
      undefined,
    );
    expect(component.from <= component.to).toBeTrue();
  });

  it('QA R105-06: the period is bounded to the year the server reads, both ends counted', () => {
    component.from = '2026-01-01';
    component.to = '2026-01-31';
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('#register-to')!.getAttribute('max')).toBe('2027-01-01');
    expect(host.querySelector('#register-from')!.getAttribute('min')).toBe('2025-01-31');
  });

  it('#1709 review: a 367-day period is refused for both exports, a pharmacy change and the read; 366 days is read', () => {
    const host = fixture.nativeElement as HTMLElement;
    svc.exportControlledRegister.and.returnValue(of(new Blob(['x'])) as never);
    spyOn(component as unknown as { download: () => void }, 'download');
    const click = (testId: string): void =>
      (host.querySelector(`[data-testid="${testId}"]`) as HTMLButtonElement).click();
    const readAll = (): void => {
      click('register-export-csv');
      click('register-export-pdf');
      component.onPharmacyChange();
      component.load();
      fixture.detectChanges();
    };

    // 01/01/2025 – 02/01/2026: 367 days, both ends counted. The field shows its refusal, but
    // the day reaches the model all the same.
    component.from = '2025-01-01';
    component.to = '2026-01-02';
    fixture.detectChanges();
    svc.getControlledRegister.calls.reset();
    readAll();
    expect(svc.exportControlledRegister).not.toHaveBeenCalled();
    expect(svc.getControlledRegister).not.toHaveBeenCalled();
    expect(component.periodValid()).toBeFalse();
    expect(host.querySelector('#register-to')!.getAttribute('aria-invalid')).toBe('true');
    expect(component.periodReason()).toBe('DATE_FIELD.TOO_LATE');

    // 01/01/2025 – 01/01/2026: 366 days, the longest the server reads.
    component.to = '2026-01-01';
    fixture.detectChanges();
    readAll();
    expect(svc.exportControlledRegister.calls.allArgs().map((a) => a[0])).toEqual(['csv', 'pdf']);
    expect(svc.getControlledRegister).toHaveBeenCalledTimes(2);
    expect(svc.getControlledRegister).toHaveBeenCalledWith(
      'ph-1',
      '2025-01-01',
      '2026-01-01',
      undefined,
    );
    expect(component.periodValid()).toBeTrue();
  });

  it("#1709 review: a pharmacy changed while the first one's read is in flight never shows the first one's register", () => {
    const pending = new Subject<unknown>();
    svc.getControlledRegister.and.returnValue(pending as never);
    component.load();
    expect(component.loading()).toBeTrue();

    // A period past a year, then another pharmacy: nothing is read for it.
    component.from = '2025-01-01';
    component.to = '2026-01-02';
    component.selectedPharmacyId = 'ph-2';
    component.onPharmacyChange();
    expect(component.loading()).toBeFalse();

    // The first pharmacy's late answer is dropped.
    pending.next({ data: register });
    fixture.detectChanges();
    expect(component.register()).toBeNull();
  });

  /** QA R97-28: what was discarded at administration with no lot attributed is listed, never missing. */
  it("review of #1729: another pharmacy cancels the previous one's export still on its way", () => {
    const subjectChanged = spyOn(TestBed.inject(DocumentContextService), 'subjectChanged');
    component.selectedPharmacyId = 'ph-2';

    component.onPharmacyChange();

    expect(subjectChanged).toHaveBeenCalledTimes(1);
  });

  it('keeps the movement unit and lot without presenting a historical waste row as a full ledger', () => {
    const drug = register.drugs[0];
    const entry = {
      ...drug.entries[0],
      movementType: 'ADMINISTRATION_WASTE',
      unitSnapshot: 'ampoule',
      lotNumber: 'LOT-X',
      balanceAfter: null,
    };
    svc.getControlledRegister.and.returnValue(
      of({
        data: {
          ...register,
          drugs: [{ ...drug, unit: 'box', openingBalance: null, entries: [entry] }],
        },
      }) as never,
    );
    component.load();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('tbody')?.textContent).toContain('ampoule');
    expect(host.querySelector('tbody')?.textContent).toContain('LOT-X');
    expect(host.querySelector('.balances')).toBeNull();
  });

  it('lists a quantity discarded at administration that no lot could be attributed to', () => {
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="register-unattributed-waste"]')).toBeNull();

    svc.getControlledRegister.and.returnValue(
      of({
        data: {
          ...register,
          unattributedWaste: [
            {
              administrationId: 'mar-1',
              occurredAt: '2026-10-27T10:00:00',
              medicationName: 'Morphine',
              unit: 'ampoule',
              quantityDrawn: 1,
              quantityGiven: 0.5,
              quantityDiscarded: 0.5,
              patientId: 'p-1',
              patientName: 'Awa Sanou',
              patientMrn: 'MRN-42',
              administeredBy: 'Fanta Diallo',
              witnessedBy: 'Paul Zongo',
            },
          ],
        },
      }) as never,
    );
    component.load();
    fixture.detectChanges();

    const section = host.querySelector(
      '[data-testid="register-unattributed-waste"]',
    ) as HTMLElement;
    expect(section).not.toBeNull();
    const cells = Array.from(section.querySelectorAll('tbody td')).map((td) =>
      (td.textContent ?? '').replace(/\s+/g, ' ').trim(),
    );
    expect(cells.slice(1)).toEqual([
      'Morphine (ampoule)',
      '1',
      '0,5',
      '0,5',
      'Awa Sanou (MRN-42)',
      'Fanta Diallo',
      'Paul Zongo',
    ]);
  });

  it('offers only the controlled drugs in the drug filter', () => {
    expect(component.controlledItems().map((i) => i.id)).toEqual(['inv-mor']);
  });

  it('shows each movement with its balance, patient, prescriber and witness, and flags a shelf that differs', () => {
    const el: HTMLElement = fixture.nativeElement;
    const card = el.querySelector('[data-testid="register-drug-inv-mor"]')!;
    const text = card.textContent ?? '';
    expect(text).toContain('Awa Sanou');
    expect(text).toContain('Issa Kaboré');
    expect(text).toContain('Paul Zongo');
    expect(text).toContain('-2');
    expect(el.querySelector('[data-testid="register-discrepancy-inv-mor"]')).not.toBeNull();
  });

  it('filters by drug and refuses a backwards period', () => {
    component.selectedItemId = 'inv-mor';
    component.load();
    expect(svc.getControlledRegister.calls.mostRecent().args[3]).toBe('inv-mor');

    component.from = '2026-10-27';
    component.to = '2026-10-01';
    svc.getControlledRegister.calls.reset();
    component.load();
    expect(svc.getControlledRegister).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.REGISTER_PERIOD_INVALID');
  });

  it('QA D1306: a backwards period marks the end date, not only a toast', () => {
    component.from = '2026-10-27';
    component.to = '2026-10-01';
    component.load();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('#register-to')?.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#register-from')?.hasAttribute('aria-invalid')).toBeFalse();

    component.to = '2026-10-28';
    component.load();
    expect(el.querySelector('#register-to')?.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('QA D1337: a blank "Du" or "Au" is named as missing, not as "end before start"', () => {
    const el: HTMLElement = fixture.nativeElement;
    for (const [from, to, marked] of [
      ['', '2026-10-27', ['register-from']],
      ['2026-10-01', '', ['register-to']],
      ['', '', ['register-from', 'register-to']],
    ] as const) {
      toast.error.calls.reset();
      svc.getControlledRegister.calls.reset();
      component.from = from;
      component.to = to;
      component.load();
      expect(svc.getControlledRegister).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledWith('COMMON.MISSING_REQUIRED_FIELDS');
      expect(toast.error).not.toHaveBeenCalledWith('PHARMACY.REGISTER_PERIOD_INVALID');
      for (const id of ['register-from', 'register-to']) {
        const wanted = (marked as readonly string[]).includes(id);
        expect(el.querySelector(`#${id}`)?.getAttribute('aria-invalid') === 'true')
          .withContext(`${from}→${to} ${id}`)
          .toBe(wanted);
        if (wanted) {
          expect(el.querySelector(`#${id}-invalid-msg`)?.textContent).toBe('COMMON.FIELD_REQUIRED');
        }
      }
    }
  });

  it('exports the same register as CSV and PDF', () => {
    const blob = new Blob(['x']);
    svc.exportControlledRegister.and.returnValue(of(blob));
    spyOn(URL, 'createObjectURL').and.returnValue('blob:x');
    const anchorClick = spyOn(HTMLAnchorElement.prototype, 'click');

    component.export('csv');
    component.export('pdf');

    expect(svc.exportControlledRegister.calls.argsFor(0)).toEqual([
      'csv',
      'ph-1',
      component.from,
      component.to,
      undefined,
    ]);
    expect(svc.exportControlledRegister.calls.argsFor(1)[0]).toBe('pdf');
    expect(anchorClick).toHaveBeenCalledTimes(2);
  });

  it('review of #1729: an export cancelled by another pharmacy gives the buttons back, and the next export is sent', () => {
    const pending = new Subject<Blob>();
    // What session-document.interceptor does to every blob read.
    svc.exportControlledRegister.and.returnValue(
      pending.pipe(takeUntil(TestBed.inject(DocumentContextService).contextChanged$)) as never,
    );
    component.export('pdf');
    expect(component.exporting()).toBeTrue();

    component.onPharmacyChange();
    fixture.detectChanges();

    expect(component.exporting()).toBeFalse();
    const pdf = fixture.nativeElement.querySelector(
      '[data-testid="register-export-pdf"]',
    ) as HTMLButtonElement;
    expect(pdf.disabled).toBeFalse();
    component.selectedPharmacyId = 'ph-1';
    svc.exportControlledRegister.and.returnValue(of(new Blob(['x'])));
    spyOn(URL, 'createObjectURL').and.returnValue('blob:x');
    spyOn(HTMLAnchorElement.prototype, 'click');
    component.export('pdf');
    expect(svc.exportControlledRegister).toHaveBeenCalledTimes(2);
    expect(component.exporting()).toBeFalse();
  });

  it('says so when the export fails', () => {
    svc.exportControlledRegister.and.returnValue(throwError(() => new Error('x')));
    component.export('pdf');
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.REGISTER_EXPORT_FAILED');
  });

  it('names each scroll region with its own drug heading', () => {
    component.register.set({
      ...register,
      drugs: [
        register.drugs[0],
        {
          ...register.drugs[0],
          inventoryItemId: 'inv-second',
          medicationName: 'Second fixture drug',
        },
      ],
    });
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    const regions = Array.from(el.querySelectorAll('.table-scroll[role="region"]'));
    expect(regions.length).toBe(2);
    const labels = regions.map((region) =>
      el.querySelector('#' + region.getAttribute('aria-labelledby'))?.textContent?.trim(),
    );
    expect(labels[0]).toContain('Morphine 10 mg');
    expect(labels[1]).toContain('Second fixture drug');
  });
});
