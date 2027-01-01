import { WritableSignal, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { provideRouter } from '@angular/router';

import { WebhooksComponent } from './webhooks';
import {
  ApiKey,
  IntegrationKeysService,
  WebhookEndpoint,
} from '../services/integration-keys.service';
import { HospitalService } from '../services/hospital.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function key(overrides: Partial<ApiKey> = {}): ApiKey {
  return {
    id: 'k1',
    label: 'Mutuelle X claims',
    keyPrefix: 'hms_pk_abcd',
    status: 'ACTIVE',
    ...overrides,
  };
}

function endpoint(overrides: Partial<WebhookEndpoint> = {}): WebhookEndpoint {
  return {
    id: 'e1',
    url: 'https://receiver.example/hook',
    status: 'ACTIVE',
    events: ['APPOINTMENT_BOOKED'],
    consecutiveFailures: 0,
    ...overrides,
  };
}

/**
 * API keys + webhooks admin (Tier 2 item 45). Pins: the raw key/secret
 * renders ONLY in the reveal dialog and closing it is final; an outage
 * renders "unavailable", never an empty credential inventory; a
 * global-view super-admin gets the pick-a-hospital state with zero
 * requests fired; and the switchMap race — unpinning mid-flight drops
 * the old hospital's response.
 */
describe('WebhooksComponent', () => {
  let fixture: ComponentFixture<WebhooksComponent>;
  let component: WebhooksComponent;
  let api: jasmine.SpyObj<IntegrationKeysService>;
  let toast: jasmine.SpyObj<ToastService>;
  // A signal, not a closure variable: the component reads scope inside a
  // computed(), which only re-evaluates on a signal dependency change.
  let scopedHospitalId: WritableSignal<string | null>;

  beforeEach(async () => {
    scopedHospitalId = signal<string | null>('h1');
    api = jasmine.createSpyObj<IntegrationKeysService>('IntegrationKeysService', [
      'listKeys',
      'issueKey',
      'rotateKey',
      'revokeKey',
      'listEndpoints',
      'registerEndpoint',
      'updateEndpoint',
      'setEndpointActive',
      'revokeEndpoint',
      'rotateEndpointSecret',
      'pingEndpoint',
      'deliveries',
    ]);
    api.listKeys.and.returnValue(of([key()]));
    api.listEndpoints.and.returnValue(of([endpoint()]));

    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);
    const hospitalSpy = jasmine.createSpyObj('HospitalService', [
      'list',
      'getMyHospitalAsResponse',
    ]);
    hospitalSpy.list.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [WebhooksComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: IntegrationKeysService, useValue: api },
        { provide: HospitalService, useValue: hospitalSpy },
        {
          provide: RoleContextService,
          useValue: {
            effectiveHospitalIdForRequest: () => scopedHospitalId(),
            hasHospitalScope: () => scopedHospitalId() != null,
            activeHospitalId: 'h1',
            isSuperAdmin: () => false,
            globalView: () => scopedHospitalId() === null,
            selectedHospitalId: () => scopedHospitalId(),
            permittedHospitalIds: ['h1'],
            hasAnyActiveRole: () => true,
          },
        },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(WebhooksComponent);
    component = fixture.componentInstance;
  });

  it('loads keys and endpoints on init', () => {
    fixture.detectChanges();
    expect(api.listKeys).toHaveBeenCalled();
    expect(component.keys().length).toBe(1);
    expect(component.endpoints().length).toBe(1);
  });

  // QA D4316 (r82): revoked keys and endpoints are hidden until asked for.
  it('hides revoked keys and endpoints until « show revoked » is ticked', () => {
    api.listKeys.and.returnValue(
      of([
        key({ id: 'k1' }),
        key({ id: 'k2', status: 'REVOKED' }),
        key({ id: 'k3', status: 'REVOKED' }),
      ]),
    );
    api.listEndpoints.and.returnValue(
      of([endpoint({ id: 'e1' }), endpoint({ id: 'e2', status: 'REVOKED' })]),
    );
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const keyRows = () => el.querySelectorAll('section:first-of-type tbody tr').length;
    expect(keyRows()).toBe(1);
    expect(component.visibleEndpoints().map((e) => e.id)).toEqual(['e1']);

    const keysToggle = el.querySelector<HTMLInputElement>('[data-testid="show-revoked-keys"]')!;
    expect(keysToggle.checked).toBeFalse();
    keysToggle.click();
    fixture.detectChanges();
    expect(keyRows()).toBe(3);

    el.querySelector<HTMLInputElement>('[data-testid="show-revoked-endpoints"]')!.click();
    fixture.detectChanges();
    expect(component.visibleEndpoints().map((e) => e.id)).toEqual(['e1', 'e2']);
  });

  it('says the live list is empty when every key is revoked, and offers no toggle without revoked rows', () => {
    api.listKeys.and.returnValue(of([key({ id: 'k2', status: 'REVOKED' })]));
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="all-keys-revoked"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="show-revoked-endpoints"]')).toBeNull();
  });

  it('carries no scope chip or hint of its own: the route gate owns them', () => {
    // The route is flagged requiresHospitalScope: the shell shows the one
    // chip and builds this page only with a hospital pinned.
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('app-hospital-scope-chip')).toBeNull();
    expect(el.querySelector('app-hospital-scope-hint')).toBeNull();
  });

  it('an outage renders unavailable — never an empty credential inventory', () => {
    api.listKeys.and.returnValue(throwError(() => new HttpErrorResponse({ status: 500 })));
    fixture.detectChanges();
    expect(component.loadFailed()).toBeTrue();
    expect(component.keys().length).toBe(0);
  });

  it('a response landing after a scope change rebuilt the page never repopulates it', () => {
    // The route gate destroys and rebuilds the page on a scope change; the
    // old instance's in-flight credential inventory must die with it.
    const slow = new Subject<ApiKey[]>();
    api.listKeys.and.returnValue(slow.asObservable());
    fixture.detectChanges(); // load in flight

    fixture.destroy();
    slow.next([key()]);
    slow.complete();

    expect(component.keys().length).toBe(0);
  });

  it('issuing a key opens the one-time reveal, and closing it is final', () => {
    api.issueKey.and.returnValue(of({ key: key(), rawKey: 'hms_pk_theRawKeyOnce' }));
    fixture.detectChanges();
    component.openIssue();
    component.formKeyLabel.set('Mutuelle X claims');

    component.submitIssue();

    expect(component.revealed()?.value).toBe('hms_pk_theRawKeyOnce');
    component.closeReveal();
    expect(component.revealed()).toBeNull();
  });

  it('rotating a key goes through the confirm dialog and reveals the replacement once', () => {
    api.rotateKey.and.returnValue(of({ key: key({ id: 'k2' }), rawKey: 'hms_pk_replacement' }));
    fixture.detectChanges();
    component.openConfirm('rotate-key', 'k1', 'Mutuelle X claims');

    component.submitConfirm();

    expect(api.rotateKey).toHaveBeenCalledWith('k1');
    expect(component.revealed()?.value).toBe('hms_pk_replacement');
  });

  it('the endpoint form is invalid until a URL and at least one event are set', () => {
    fixture.detectChanges();
    component.openEndpointForm(null);
    expect(component.endpointFormValid()).toBeFalse();
    component.formUrl.set('https://receiver.example/hook');
    expect(component.endpointFormValid()).toBeFalse();
    component.toggleEvent('APPOINTMENT_BOOKED');
    expect(component.endpointFormValid()).toBeTrue();
  });

  it('registering an endpoint reveals the signing secret once', () => {
    api.registerEndpoint.and.returnValue(of({ endpoint: endpoint(), secret: 'whsec_once' }));
    fixture.detectChanges();
    component.openEndpointForm(null);
    component.formUrl.set('https://receiver.example/hook');
    component.toggleEvent('APPOINTMENT_BOOKED');

    component.submitEndpointForm();

    expect(component.revealed()?.value).toBe('whsec_once');
  });

  it('QA r111 P3-13: a refused URL is said on the URL field, not in a toast per attempt', () => {
    const refuse = (message: string) =>
      throwError(() => ({
        status: 400,
        error: { message, field: 'url', fieldErrors: { url: message } },
      }));
    fixture.detectChanges();
    component.openEndpointForm(null);
    component.toggleEvent('APPOINTMENT_BOOKED');
    component.formUrl.set('http://receiver.example/hook');
    api.registerEndpoint.and.returnValue(refuse('Une URL de webhook doit commencer par https://.'));
    component.submitEndpointForm();
    component.formUrl.set('https://127.0.0.1/hook');
    api.registerEndpoint.and.returnValue(
      refuse('Une URL de webhook doit désigner un serveur accessible.'),
    );
    component.submitEndpointForm();

    expect(api.registerEndpoint).toHaveBeenCalledTimes(2);
    expect(toast.error).not.toHaveBeenCalled();
    expect(component.saving()).toBeFalse();
    fixture.detectChanges();
    const url = (fixture.nativeElement as HTMLElement).querySelector('#endpointUrl');
    expect(url?.getAttribute('data-server-field')).toBe('url');

    // A refusal that names no field still says why, once.
    api.registerEndpoint.and.returnValue(throwError(() => ({ status: 500, error: {} })));
    component.submitEndpointForm();
    expect(toast.error).toHaveBeenCalledTimes(1);
  });
});
