import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionEndService } from '../core/session-end.service';
import { OfflineCaptureKeyService } from './offline-capture-key.service';
import { captureOwner, importCaptureKey, seal, unseal } from './offline-crypto';

const KEY = btoa(String.fromCharCode(...new Uint8Array(32).map((_, i) => i + 1)));

describe('OfflineCaptureKeyService', () => {
  let roles: string[];
  let profile: { id: string } | null;
  let http: HttpTestingController;
  let keys: OfflineCaptureKeyService;

  const settle = (): Promise<void> => new Promise((resolve) => setTimeout(resolve));

  beforeEach(() => {
    roles = ['ROLE_NURSE'];
    profile = { id: 'nurse-1' };
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: { getUserProfile: () => profile } },
        {
          provide: RoleContextService,
          useValue: {
            get activeRoles() {
              return roles;
            },
          },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    keys = TestBed.inject(OfflineCaptureKeyService);
  });

  afterEach(() => http.verify());

  it('asks the server once and keeps the key in memory for the account', async () => {
    const first = keys.ensure();
    const second = keys.ensure();
    http.expectOne('/me/offline-capture-key').flush({ key: KEY });

    const session = await first;
    expect(await second).toBe(session);
    expect(keys.ready()).toBeTrue();
    expect(session?.owner).toBe(await captureOwner('nurse-1'));
    // Not extractable: nothing can write it anywhere.
    expect(session?.key.extractable).toBeFalse();
    expect(await keys.ensure()).toBe(session);
  });

  it('does not ask for a role that records no vital signs', async () => {
    roles = ['ROLE_RECEPTIONIST'];

    expect(await keys.ensure()).toBeNull();
    expect(keys.ready()).toBeFalse();
  });

  it('answers null when the server cannot be asked or refuses', async () => {
    const asked = keys.ensure();
    http.expectOne('/me/offline-capture-key').flush(null, { status: 403, statusText: 'Forbidden' });

    expect(await asked).toBeNull();
    expect(keys.current()).toBeNull();
  });

  it('lets the key go at the end of the session', async () => {
    const asked = keys.ensure();
    http.expectOne('/me/offline-capture-key').flush({ key: KEY });
    await asked;

    TestBed.inject(SessionEndService).end();

    expect(keys.current()).toBeNull();
    expect(keys.ready()).toBeFalse();
  });

  it('drops an answer that arrives after the person on screen changed', async () => {
    const asked = keys.ensure();
    await settle();
    TestBed.inject(SessionEndService).changeIdentity();
    http.expectOne('/me/offline-capture-key').flush({ key: KEY });

    expect(await asked).toBeNull();
    expect(keys.current()).toBeNull();
  });
});

describe('offline crypto', () => {
  it('opens what it sealed, and nothing sealed for another identifier or with another key', async () => {
    const key = await importCaptureKey(KEY);
    const sealed = await seal(key, { patientName: 'Awa' }, 'c1|owner');

    expect(await unseal<{ patientName: string }>(key, sealed, 'c1|owner')).toEqual({
      patientName: 'Awa',
    });
    await expectAsync(unseal(key, sealed, 'c2|owner')).toBeRejected();
    const other = await importCaptureKey(btoa(String.fromCharCode(...new Uint8Array(32))));
    await expectAsync(unseal(other, sealed, 'c1|owner')).toBeRejected();
  });
});
