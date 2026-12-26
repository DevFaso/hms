import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import {
  FrontDeskVisitHistoryComponent,
  FrontDeskVisit,
} from './front-desk-visit-history.component';
import { BACKGROUND_REQUEST } from '../../services/ws-transport';
import fr from '../../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const visit: FrontDeskVisit = {
  id: 'v1',
  occurredAt: '2026-12-01T10:00:00',
  encounterType: 'OUTPATIENT',
  status: 'COMPLETED',
  departmentName: 'Service A',
};
describe('FrontDeskVisitHistoryComponent administrative metadata', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [FrontDeskVisitHistoryComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());
  function render() {
    const fixture = TestBed.createComponent(FrontDeskVisitHistoryComponent);
    fixture.componentRef.setInput('patientId', 'p1');
    fixture.componentRef.setInput('hospitalId', 'h1');
    fixture.detectChanges();
    return fixture;
  }
  const request = (id = 'p1', page = 0) =>
    http.expectOne(`/reception/patients/${id}/visit-history?page=${page}`);

  it('reads metadata as a background request and renders without a clinical link', () => {
    const fixture = render();
    const read = request();
    expect(read.request.context.get(BACKGROUND_REQUEST)).toBeTrue();
    read.flush({ items: [visit], hasNext: false });
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.textContent).toContain('Consultations enregistrées');
    expect(el.textContent).toContain('Service A');
    expect(el.querySelectorAll('.visit-list li').length).toBe(1);
    expect(el.querySelector('a, input, form')).toBeNull();
    expect(el.querySelector('[role="alert"]')).toBeNull();
  });
  it('uses only server hasNext to page and retains a bounded response', () => {
    const fixture = render();
    request().flush({ items: [visit], hasNext: true });
    fixture.detectChanges();
    const buttons: NodeListOf<HTMLButtonElement> =
      fixture.nativeElement.querySelectorAll('.history-pager button');
    expect(buttons[0].disabled).toBeTrue();
    expect(buttons[1].disabled).toBeFalse();
    buttons[1].click();
    request('p1', 1).flush({
      items: [{ ...visit, id: 'v2', departmentName: 'Service B' }],
      hasNext: false,
    });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('Service A');
    expect(fixture.nativeElement.textContent).toContain('Service B');
    expect(fixture.nativeElement.querySelectorAll('.history-pager button')[1].disabled).toBeTrue();
  });
  it('cancels an old page and clears data before another patient is read or refused', () => {
    const fixture = render();
    request().flush({ items: [visit], hasNext: true });
    fixture.componentInstance.load(1);
    const old = request('p1', 1);
    fixture.componentRef.setInput('patientId', 'p2');
    fixture.detectChanges();
    expect(old.cancelled).toBeTrue();
    expect(fixture.nativeElement.textContent).not.toContain('Service A');
    request('p2').flush({}, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[role="alert"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.visit-list')).toBeNull();
  });
  it('shows empty data separately from refusal and can retry a read', () => {
    const fixture = render();
    request().flush({}, { status: 404, statusText: 'Not Found' });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('Aucune consultation enregistrée');
    fixture.nativeElement.querySelector('button').click();
    request().flush({ items: [], hasNext: false });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Aucune consultation enregistrée');
    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeNull();
  });
  it('clears the previous identity if its input becomes empty', () => {
    const fixture = render();
    request().flush({ items: [visit], hasNext: false });
    fixture.componentRef.setInput('patientId', '');
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('Service A');
    http.expectNone((r) => r.url.includes('/visit-history'));
  });
  it('clears and reloads when the selected hospital changes for the same patient', () => {
    const fixture = render();
    request().flush({ items: [visit], hasNext: false });
    fixture.componentRef.setInput('hospitalId', 'h2');
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('Service A');
    request().flush({ items: [{ ...visit, departmentName: 'Service B' }], hasNext: false });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Service B');
  });
  it('clears the previous scope and asks for a hospital instead of reading globally', () => {
    const fixture = render();
    request().flush({ items: [visit], hasNext: false });
    fixture.componentRef.setInput('hospitalId', null);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('Service A');
    expect(fixture.nativeElement.textContent).toContain('Sélectionnez un établissement');
    http.expectNone((r) => r.url.includes('/visit-history'));
  });
  it('cancels its read when destroyed', () => {
    const fixture = render();
    const read = request();
    fixture.destroy();
    expect(read.cancelled).toBeTrue();
  });
});
