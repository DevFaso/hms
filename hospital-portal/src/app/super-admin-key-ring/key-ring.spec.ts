import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { KeyRingComponent } from './key-ring';
import { KeyUsageReport, ReEncryptionReport } from './key-ring.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const USAGE = '/super-admin/encryption-keys/usage';
const RUN = '/super-admin/encryption-keys/re-encrypt';

const report: KeyUsageReport = {
  scannedAt: '2026-12-05T10:00:00Z',
  families: {
    FIELD: {
      activeKeyId: 'k2',
      configuredKeyIds: ['k1', 'k2'],
      referencedKeyIds: ['k1', 'k2', 'k0'],
      missingKeyIds: ['k0'],
      staleKeyIds: ['k1'],
      columnsScanned: 12,
      columnsNotScanned: ['patient.notes'],
    },
    TOTP: {
      activeKeyId: 't1',
      configuredKeyIds: ['t1'],
      referencedKeyIds: ['t1'],
      missingKeyIds: [],
      staleKeyIds: [],
      columnsScanned: 1,
      columnsNotScanned: [],
    },
  },
  unsupportedMappings: ['Visit.summary'],
};

function run(outcome: ReEncryptionReport['outcome']): ReEncryptionReport {
  return {
    outcome,
    activeKeyIds: { FIELD: 'k2' },
    examined: 10,
    reEncrypted: 7,
    changedMeanwhile: 1,
    missingKey: 2,
    unreadable: 0,
    moreRemaining: outcome === 'PARTIAL',
    columns: [
      {
        column: 'patient.name',
        examined: 10,
        reEncrypted: 7,
        changedMeanwhile: 1,
        missingKey: 2,
        unreadable: 0,
        failed: false,
      },
    ],
  };
}

describe('KeyRingComponent', () => {
  let http: HttpTestingController;
  let confirm: jasmine.SpyObj<ConfirmService>;

  function create() {
    const fixture = TestBed.createComponent(KeyRingComponent);
    fixture.detectChanges();
    return fixture;
  }

  beforeEach(() => {
    confirm = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    confirm.ask.and.resolveTo(true);
    TestBed.configureTestingModule({
      imports: [KeyRingComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: ConfirmService, useValue: confirm },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('does not scan when the page opens', () => {
    create();
    http.expectNone(USAGE);
  });

  it('shows both rings and highlights missing ids and gaps after a scan', () => {
    const fixture = create();
    fixture.componentInstance.scan();
    http.expectOne(USAGE).flush(report);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('.ring').length).toBe(2);
    expect(el.querySelector('[data-family="FIELD"] .active-id')?.textContent).toContain('k2');
    expect(el.querySelector('[data-family="FIELD"] .missing-ids')?.textContent).toContain('k0');
    expect(el.querySelector('[data-family="FIELD"] .missing-ids')?.classList).toContain(
      'alert-danger',
    );
    expect(el.querySelector('[data-family="TOTP"] .missing-ids')).toBeNull();
    expect(el.querySelector('[data-family="FIELD"] .not-scanned')?.textContent).toContain(
      'patient.notes',
    );
    expect(el.querySelector('.unsupported')?.textContent).toContain('Visit.summary');
  });

  it('shows the refusal when the scan fails', () => {
    const fixture = create();
    fixture.componentInstance.scan();
    http.expectOne(USAGE).flush({ message: 'nope' }, { status: 403, statusText: 'Forbidden' });
    expect(fixture.componentInstance.scanning()).toBeFalse();
    expect(fixture.componentInstance.scanError()).not.toBeNull();
  });

  it('does not run without confirmation', async () => {
    confirm.ask.and.resolveTo(false);
    const fixture = create();
    await fixture.componentInstance.reEncrypt();
    http.expectNone((req) => req.url === RUN);
  });

  it('refuses a row limit outside 1..100000', async () => {
    const fixture = create();
    for (const bad of [0, 100001, null, 2.5]) {
      fixture.componentInstance.maxRows.set(bad);
      await fixture.componentInstance.reEncrypt();
    }
    expect(confirm.ask).not.toHaveBeenCalled();
    http.expectNone((req) => req.url === RUN);
  });

  it('posts the chosen limit and shows PARTIAL as run again, with counts', async () => {
    const fixture = create();
    fixture.componentInstance.maxRows.set(250);
    const done = fixture.componentInstance.reEncrypt();
    await Promise.resolve();
    await Promise.resolve();
    const req = http.expectOne((r) => r.url === RUN);
    expect(req.request.method).toBe('POST');
    expect(req.request.params.get('maxRows')).toBe('250');
    req.flush(run('PARTIAL'));
    await done;
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('.outcome')?.getAttribute('data-outcome')).toBe('PARTIAL');
    expect(el.querySelector('.count-reencrypted')?.textContent).toContain('7');
    expect(el.querySelector('.columns-table')?.textContent).toContain('patient.name');
  });

  it('shows INCOMPLETE as a failure with missing and unreadable counts', async () => {
    const fixture = create();
    const done = fixture.componentInstance.reEncrypt();
    await Promise.resolve();
    await Promise.resolve();
    http.expectOne((r) => r.url === RUN).flush(run('INCOMPLETE'));
    await done;
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('.outcome')?.classList).toContain('alert-danger');
    expect(el.querySelector('.count-missing')?.textContent).toContain('2');
    expect(el.querySelector('.count-unreadable')).not.toBeNull();
  });

  it('treats a 409 as "already running", not as an error', async () => {
    const fixture = create();
    const done = fixture.componentInstance.reEncrypt();
    await Promise.resolve();
    await Promise.resolve();
    http
      .expectOne((r) => r.url === RUN)
      .flush(run('ALREADY_RUNNING'), { status: 409, statusText: 'Conflict' });
    await done;
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(fixture.componentInstance.runError()).toBeNull();
    expect(fixture.componentInstance.result()?.outcome).toBe('ALREADY_RUNNING');
    expect(el.querySelector('.outcome')?.getAttribute('data-outcome')).toBe('ALREADY_RUNNING');
    expect(el.querySelector('.counts')).toBeNull();
  });

  it('shows a failure message on a server error', async () => {
    const fixture = create();
    const done = fixture.componentInstance.reEncrypt();
    await Promise.resolve();
    await Promise.resolve();
    http
      .expectOne((r) => r.url === RUN)
      .flush({ message: 'boom' }, { status: 500, statusText: 'Server Error' });
    await done;
    expect(fixture.componentInstance.runError()).toBe('KEY_RING.RUN_FAILED');
    expect(fixture.componentInstance.running()).toBeFalse();
  });
});
