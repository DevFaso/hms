import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';

import { DischargeOpenAlertsComponent } from './discharge-open-alerts.component';
import { DischargeOpenAlert, DischargeService } from '../../services/discharge.service';

describe('DischargeOpenAlertsComponent (QA R117-I-04)', () => {
  let service: jasmine.SpyObj<DischargeService>;
  let fixture: ComponentFixture<DischargeOpenAlertsComponent>;

  const alert = (id: string): DischargeOpenAlert => ({
    id,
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
      imports: [DischargeOpenAlertsComponent, TranslateModule.forRoot()],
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
    expect(fixture.componentInstance.confirmed()).toBeTrue();
  });

  it('after a refusal: a new alert asks again and is brought into view; the same ones stay confirmed', async () => {
    service.openAlerts.and.returnValue(of([alert('1')]));
    await settle();
    box()!.click();
    fixture.componentRef.setInput('refresh', 1);
    await settle();
    expect(fixture.componentInstance.confirmed()).withContext('the same alerts').toBeTrue();
    expect(fixture.nativeElement.contains(document.activeElement)).toBeFalse();

    service.openAlerts.and.returnValue(of([alert('1'), alert('3')]));
    fixture.componentRef.setInput('refresh', 2);
    await settle();
    expect(fixture.componentInstance.confirmed()).withContext('a new alert').toBeFalse();
    expect(document.activeElement?.getAttribute('data-testid')).toBe('discharge-open-alerts');
  });

  it('a list that cannot be read never blocks: it is said, and the box is offered but not required', async () => {
    service.openAlerts.and.returnValue(throwError(() => new Error('offline')));
    await settle();
    expect(fixture.nativeElement.textContent).toContain('DISCHARGE.OPEN_ALERTS_FAILED');
    expect(box()!.required).toBeFalse();
  });
});
