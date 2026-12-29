import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionEndService } from '../core/session-end.service';
import { KEY_RETRY_DELAYS_MS, OfflineCaptureKeyService } from './offline-capture-key.service';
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

  describe('after a failure that may pass', () => {
    beforeEach(() => jasmine.clock().install());
    afterEach(() => jasmine.clock().uninstall());

    const fail = async (asked: Promise<unknown>, status: number): Promise<void> => {
      http
        .expectOne('/me/offline-capture-key')
        .flush(null, { status, statusText: status === 0 ? 'Unknown Error' : 'Unavailable' });
      await asked;
    };

    it('asks again by itself, and has the key when the server answers', async () => {
      await fail(keys.ensure(), 503);
      http.expectNone('/me/offline-capture-key');

      jasmine.clock().tick(KEY_RETRY_DELAYS_MS[0]);
      http.expectOne('/me/offline-capture-key').flush({ key: KEY });
      jasmine.clock().uninstall();
      await settle();
      jasmine.clock().install();

      expect(keys.ready()).toBeTrue();
    });

    it('stops after a bounded number of tries, and starts again when asked afresh', async () => {
      let asked: Promise<unknown> = keys.ensure();
      for (const delay of KEY_RETRY_DELAYS_MS) {
        await fail(asked, 0);
        jasmine.clock().tick(delay);
        asked = keys.ensure();
      }
      await fail(asked, 0);
      // The tries are used up: nothing more is asked, however long the session lasts.
      jasmine.clock().tick(24 * 60 * 60 * 1000);
      http.expectNone('/me/offline-capture-key');

      // The connection came back (or the account, its roles): the count starts again.
      await fail(keys.ensure(true), 502);
      jasmine.clock().tick(KEY_RETRY_DELAYS_MS[0]);
      http.expectOne('/me/offline-capture-key').flush({ key: KEY });
    });

    it('does not ask again after a refusal', async () => {
      await fail(keys.ensure(), 403);

      jasmine.clock().tick(24 * 60 * 60 * 1000);

      http.expectNone('/me/offline-capture-key');
    });

    it('does not ask again once the session ended', async () => {
      await fail(keys.ensure(), 503);
      TestBed.inject(SessionEndService).end();

      jasmine.clock().tick(24 * 60 * 60 * 1000);

      http.expectNone('/me/offline-capture-key');
    });
  });

  it('lets the key go at the end of the session', async () => {
    const asked = keys.ensure();
    http.expectOne('/me/offline-capture-key').flush({ key: KEY });
    await asked;

    TestBed.inject(SessionEndService).end();

    expect(keys.current()).toBeNull();
    expect(keys.ready()).toBeFalse();
  });

  it('asks for the next account’s key at once, and an old answer does not clear that request', async () => {
    const first = keys.ensure();
    await settle();
    TestBed.inject(SessionEndService).changeIdentity();
    profile = { id: 'nurse-2' };
    // The first request is still unanswered: the new account does not wait behind it.
    const second = keys.ensure();
    await settle();
    const [old, own] = http.match('/me/offline-capture-key');
    expect(own).toBeDefined();

    old.flush({ key: KEY });
    expect(await first).toBeNull();
    // Still one request for the new account, not a third.
    const again = keys.ensure();
    http.expectNone('/me/offline-capture-key');
    own.flush({ key: KEY });

    expect((await second)?.owner).toBe(await captureOwner('nurse-2'));
    expect(await again).toBe(await second);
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
