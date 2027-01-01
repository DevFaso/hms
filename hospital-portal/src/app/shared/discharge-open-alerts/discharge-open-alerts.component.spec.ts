import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import { DischargeOpenAlertsComponent } from './discharge-open-alerts.component';
import { DischargeOpenAlert, DischargeService } from '../../services/discharge.service';
import { invalidMessageId, refuseFields } from '../forms/invalid-fields';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('DischargeOpenAlertsComponent (QA R117-I-04)', () => {
  let service: jasmine.SpyObj<DischargeService>;
  let fixture: ComponentFixture<DischargeOpenAlertsComponent>;

  const alert = (key: string): DischargeOpenAlert => ({
    key,
    label: 'Signes vitaux',
    message: 'TA 165/112',
    raisedAt: '2026-11-02T10:00:00',
  });
  const box = (): HTMLInputElement | null =>
    fixture.nativeElement.querySelector('[data-testid="discharge-confirm-alerts"]');
  const settle = async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };

  beforeEach(() => {
    service = jasmine.createSpyObj<DischargeService>('DischargeService', ['openAlerts']);
    TestBed.configureTestingModule({
      imports: [DischargeOpenAlertsComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: DischargeService, useValue: service }],
    });
    fixture = TestBed.createComponent(DischargeOpenAlertsComponent);
    fixture.componentRef.setInput('source', 'approval');
    fixture.componentRef.setInput('sourceId', 'ap-1');
    document.body.appendChild(fixture.nativeElement);
  });

  afterEach(() => (fixture.nativeElement as HTMLElement).remove());

  it('shows nothing when no alert waits', async () => {
    service.openAlerts.and.returnValue(of([]));
    await settle();
    expect(service.openAlerts).toHaveBeenCalledOnceWith('approval', 'ap-1');
    expect(box()).toBeNull();
  });

  it('lists the alerts with a required confirmation, without taking focus as the dialog opens', async () => {
    service.openAlerts.and.returnValue(of([alert('1'), alert('2')]));
    await settle();
    expect(
      fixture.nativeElement.querySelectorAll('[data-testid="discharge-open-alert"]').length,
    ).toBe(2);
    expect(box()!.required).toBeTrue();
    expect(fixture.nativeElement.contains(document.activeElement)).toBeFalse();
    box()!.click();
    expect(fixture.componentInstance.confirmed()).toEqual(['1', '2']);
    box()!.click();
    expect(fixture.componentInstance.confirmed()).toEqual([]);
  });

  it('after a refusal: a new alert asks again and is brought into view; the same ones stay confirmed', async () => {
    service.openAlerts.and.returnValue(of([alert('1')]));
    await settle();
    box()!.click();
    fixture.componentRef.setInput('refresh', 1);
    await settle();
    expect(fixture.componentInstance.confirmed()).withContext('the same alerts').toEqual(['1']);
    expect(fixture.nativeElement.contains(document.activeElement)).toBeFalse();

    service.openAlerts.and.returnValue(of([alert('1'), alert('3')]));
    fixture.componentRef.setInput('refresh', 2);
    await settle();
    expect(fixture.componentInstance.confirmed()).withContext('a new alert').toEqual([]);
    expect(box()!.checked).toBeFalse();
    expect(document.activeElement?.getAttribute('data-testid')).toBe('discharge-open-alerts');
  });

  it('a list that cannot be read is said and read again; nothing unseen can be confirmed meanwhile', async () => {
    service.openAlerts.and.returnValue(of([alert('1')]));
    await settle();
    box()!.click();
    service.openAlerts.and.returnValue(throwError(() => new Error('offline')));
    fixture.componentRef.setInput('refresh', 1);
    await settle();
    expect(fixture.nativeElement.textContent).toContain('DISCHARGE.OPEN_ALERTS_FAILED');
    expect(box()).toBeNull();
    expect(fixture.componentInstance.confirmed()).toEqual([]);

    service.openAlerts.and.returnValue(of([alert('1')]));
    fixture.componentRef.setInput('refresh', 2);
    await settle();
    expect(fixture.nativeElement.textContent).not.toContain('DISCHARGE.OPEN_ALERTS_FAILED');
    expect(box()!.checked).toBeFalse();
  });

  describe('re-test of R117 (F4, F5)', () => {
    const six = ['1', '2', '3', '4', '5', '6'].map(alert);
    const list = (): HTMLElement =>
      fixture.nativeElement.querySelector('[data-testid="discharge-open-alert-list"]');
    const shownKeys = (): string[] =>
      (fixture.componentInstance as unknown as { alerts(): DischargeOpenAlert[] })
        .alerts()
        .map((row) => row.key);

    it('says how many alerts are open, in the title and in the confirmation', async () => {
      service.openAlerts.and.returnValue(of(six));
      await settle();
      const title = fixture.nativeElement.querySelector(
        '[data-testid="discharge-open-alerts-count"]',
      ) as HTMLElement;
      expect(title.textContent).toContain('DISCHARGE.OPEN_ALERTS_COUNT_OTHER');
      expect(box()!.closest('label')!.textContent).toContain('DISCHARGE.OPEN_ALERTS_CONFIRM_OTHER');

      service.openAlerts.and.returnValue(of([alert('1')]));
      fixture.componentRef.setInput('sourceId', 'ap-2');
      await settle();
      expect(fixture.nativeElement.textContent).toContain('DISCHARGE.OPEN_ALERTS_COUNT_ONE');
      expect(fixture.nativeElement.textContent).toContain('DISCHARGE.OPEN_ALERTS_CONFIRM_ONE');
    });

    it('lays the whole list out: six alerts in a narrow dialog, no box that scrolls on its own', async () => {
      (fixture.nativeElement as HTMLElement).style.cssText = 'display:block;width:340px';
      service.openAlerts.and.returnValue(of(six));
      await settle();
      const style = getComputedStyle(list());
      expect(style.maxHeight).toBe('none');
      expect(['auto', 'scroll']).not.toContain(style.overflowY);
      expect(list().scrollHeight).toBeLessThanOrEqual(list().clientHeight);
      expect(list().querySelectorAll('[data-testid="discharge-open-alert"]').length).toBe(6);
    });

    it('keeps the order read, and puts the alerts raised since the last reading first, marked', async () => {
      service.openAlerts.and.returnValue(of([alert('2'), alert('1')]));
      await settle();
      expect(shownKeys()).toEqual(['2', '1']);
      expect(
        fixture.nativeElement.querySelector('[data-testid="discharge-open-alert-new"]'),
      ).toBeNull();

      // "1b" is alert 1 with a worse reading: another key, on a row as old as it was.
      service.openAlerts.and.returnValue(of([alert('3'), alert('2'), alert('1b')]));
      fixture.componentRef.setInput('refresh', 1);
      await settle();
      expect(shownKeys()).toEqual(['3', '1b', '2']);
      const rows = Array.from(
        list().querySelectorAll<HTMLElement>('[data-testid="discharge-open-alert"]'),
      );
      expect(
        rows.map((row) => !!row.querySelector('[data-testid="discharge-open-alert-new"]')),
      ).toEqual([true, true, false]);
    });

    it('review of #1800: an alert raised after a reading that found none is marked new', async () => {
      service.openAlerts.and.returnValue(of([]));
      await settle();
      expect(box()).toBeNull();

      service.openAlerts.and.returnValue(of([alert('1')]));
      fixture.componentRef.setInput('refresh', 1);
      await settle();
      expect(shownKeys()).toEqual(['1']);
      expect(
        fixture.nativeElement.querySelectorAll('[data-testid="discharge-open-alert-new"]').length,
      ).toBe(1);

      // Read again with nothing changed: no longer new.
      fixture.componentRef.setInput('refresh', 2);
      await settle();
      expect(
        fixture.nativeElement.querySelector('[data-testid="discharge-open-alert-new"]'),
      ).toBeNull();
    });

    it('writes a refusal of the confirmation under the checkbox row, not inside it', async () => {
      service.openAlerts.and.returnValue(of([alert('1')]));
      await settle();
      refuseFields(
        fixture.nativeElement,
        ['discharge-confirm-alerts'],
        ['discharge-confirm-alerts'],
        'refused',
      );
      const message = fixture.nativeElement.querySelector(
        '#' + invalidMessageId('discharge-confirm-alerts'),
      ) as HTMLElement;
      const label = box()!.closest('label')!;
      expect(message.textContent).toBe('refused');
      expect(label.contains(message)).toBeFalse();
      expect(message.previousElementSibling).toBe(label);
      expect(Array.from(label.children).map((el) => el.tagName)).toEqual(['INPUT', 'SPAN']);
    });
  });
});
