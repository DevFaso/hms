import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { of, Subject, throwError } from 'rxjs';

import { Dhis2ExportPanelComponent } from './dhis2-export-panel.component';
import { Dhis2Service } from '../../../services/integrations/dhis2.service';
import {
  Dhis2DataElementMapping,
  Dhis2ExportRun,
  Dhis2FacilityConfig,
} from '../../../services/integrations/dhis2.model';
import { RoleContextService } from '../../../core/role-context.service';
import { ToastService } from '../../../core/toast.service';
import { TranslateTestingModule } from '../../../testing/translate-testing.module';

describe('Dhis2ExportPanelComponent', () => {
  let fixture: ComponentFixture<Dhis2ExportPanelComponent>;
  let component: Dhis2ExportPanelComponent;
  let httpMock: HttpTestingController;
  let dhis2: jasmine.SpyObj<Dhis2Service>;
  let roleContext: jasmine.SpyObj<RoleContextService>;
  let toast: jasmine.SpyObj<ToastService>;

  const sampleRun = {
    id: 'run-1',
    hospitalId: 'h1',
    datasetUid: 'DS00000DEFK',
    periodIso: '202604',
    triggeredByStaffId: null,
    startedAt: '2026-05-01T10:00:00',
    completedAt: '2026-05-01T10:00:01',
    status: 'SUCCESS' as const,
    valueCount: 12,
    skippedCount: 0,
    httpStatus: 200,
    errorMessage: null,
    requestId: 'req-1',
  };

  beforeEach(() => {
    dhis2 = jasmine.createSpyObj('Dhis2Service', ['listRuns', 'triggerExport', 'listMappings']);
    dhis2.listMappings.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 200 }),
    );
    roleContext = jasmine.createSpyObj('RoleContextService', [], {
      effectiveHospitalIdForRequest: () => 'h1',
    });
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);
    dhis2.listRuns.and.returnValue(
      of({
        content: [sampleRun],
        totalElements: 1,
        totalPages: 1,
        number: 0,
        size: 20,
      }),
    );

    TestBed.configureTestingModule({
      imports: [Dhis2ExportPanelComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: Dhis2Service, useValue: dhis2 },
        { provide: RoleContextService, useValue: roleContext },
        { provide: ToastService, useValue: toast },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
      ],
    });
    fixture = TestBed.createComponent(Dhis2ExportPanelComponent);
    component = fixture.componentInstance;
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  it('loads recent runs on init when a hospital is active', () => {
    fixture.detectChanges();
    expect(dhis2.listRuns).toHaveBeenCalledWith('h1', 0, 200); // QA D1347: every page
    expect((component as any).runs().length).toBe(1);
  });

  it('shows error state when the runs request fails', () => {
    dhis2.listRuns.and.returnValue(throwError(() => new Error('network')));
    fixture.detectChanges();
    expect((component as any).error()).toBe(true);
    expect((component as any).runs().length).toBe(0);
  });

  it('canTrigger() is false until both UID and period are valid', () => {
    fixture.detectChanges();
    expect((component as any).canTrigger()).toBe(false);
    (component as any).datasetUid = 'DS00000DEFK';
    (component as any).periodIso = '202604';
    expect((component as any).canTrigger()).toBe(true);
  });

  it('onTrigger() calls service with the form payload', () => {
    dhis2.triggerExport.and.returnValue(of(sampleRun));
    fixture.detectChanges();
    (component as any).datasetUid = 'DS00000DEFK';
    (component as any).periodIso = '202604';
    (component as any).onTrigger();

    expect(dhis2.triggerExport).toHaveBeenCalledWith({
      hospitalId: 'h1',
      datasetUid: 'DS00000DEFK',
      periodType: 'MONTHLY',
      periodIso: '202604',
    });
    expect(toast.success).toHaveBeenCalled();
  });

  it('cancels in-flight runs request on rapid double-trigger (no late-stale paint)', () => {
    const slow = new Subject<any>();
    dhis2.triggerExport.and.returnValue(slow);
    fixture.detectChanges();
    (component as any).datasetUid = 'DS00000DEFK';
    (component as any).periodIso = '202604';
    (component as any).onTrigger();
    expect((component as any).triggering()).toBe(true);

    // While the first trigger is in flight, onTrigger short-circuits.
    (component as any).onTrigger();
    expect(dhis2.triggerExport).toHaveBeenCalledTimes(1);
  });

  it('statusClass returns the right pill modifier per status', () => {
    expect((component as any).statusClass('SUCCESS')).toBe('status-pill--success');
    expect((component as any).statusClass('PARTIAL')).toBe('status-pill--partial');
    expect((component as any).statusClass('FAILED')).toBe('status-pill--failed');
    expect((component as any).statusClass('PENDING')).toBe('status-pill--pending');
  });

  describe('result of a run, in words', () => {
    const outcome = (over: Partial<Dhis2ExportRun>): string =>
      (component as any).outcome({ ...sampleRun, ...over });

    it('reads a failure from the recorded HTTP code', () => {
      expect(outcome({ status: 'FAILED', httpStatus: 401 })).toBe(
        'DHIS2.RUN_OUTCOME.ACCESS_REFUSED',
      );
      expect(outcome({ status: 'FAILED', httpStatus: 403 })).toBe(
        'DHIS2.RUN_OUTCOME.ACCESS_REFUSED',
      );
      expect(outcome({ status: 'FAILED', httpStatus: 409 })).toBe('DHIS2.RUN_OUTCOME.NOT_ACCEPTED');
      expect(outcome({ status: 'FAILED', httpStatus: 502 })).toBe('DHIS2.RUN_OUTCOME.SERVER_ERROR');
    });

    it('a run with no HTTP code is an unconfirmed delivery, never "not sent"', () => {
      // The server records code 0 for a refused address and an unreachable
      // server, but also for a reply that timed out after the data left.
      for (const errorMessage of ['Read timed out', 'Connection refused', null]) {
        expect(outcome({ status: 'FAILED', httpStatus: 0, errorMessage })).toBe(
          'DHIS2.RUN_OUTCOME.UNCONFIRMED',
        );
      }
      expect(outcome({ status: 'FAILED', httpStatus: null })).toBe('DHIS2.RUN_OUTCOME.UNCONFIRMED');
    });

    it('a triggered export that comes back failed is announced as such, not as a success', () => {
      dhis2.triggerExport.and.returnValue(
        of({
          ...sampleRun,
          status: 'FAILED' as const,
          httpStatus: 0,
          errorMessage: 'Read timed out',
        }),
      );
      fixture.detectChanges();
      (component as any).datasetUid = 'DS00000DEFK';
      (component as any).periodIso = '202604';
      (component as any).onTrigger();

      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledOnceWith('DHIS2.RUN_OUTCOME.UNCONFIRMED');
    });

    it('tells an accepted export from one that had nothing to send', () => {
      expect(outcome({ status: 'SUCCESS', valueCount: 12 })).toBe('DHIS2.RUN_OUTCOME.ACCEPTED');
      expect(outcome({ status: 'SUCCESS', valueCount: 0, httpStatus: 204 })).toBe(
        'DHIS2.RUN_OUTCOME.NOTHING_TO_SEND',
      );
      expect(outcome({ status: 'PARTIAL' })).toBe('DHIS2.RUN_OUTCOME.PARTLY_IGNORED');
      expect(outcome({ status: 'PENDING', httpStatus: null })).toBe('DHIS2.RUN_OUTCOME.PENDING');
    });

    it("never puts the remote server's raw reply on screen", () => {
      const raw = '<html><body>Bad Gateway nginx</body></html>';
      dhis2.listRuns.and.returnValue(
        of({
          content: [
            { ...sampleRun, status: 'FAILED' as const, httpStatus: 502, errorMessage: raw },
          ],
          totalElements: 1,
          totalPages: 1,
          number: 0,
          size: 20,
        }),
      );
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;

      expect(el.querySelector('[data-testid="dhis2-export-outcome"]')?.textContent?.trim()).toBe(
        'DHIS2.RUN_OUTCOME.SERVER_ERROR',
      );
      expect(el.textContent).not.toContain('Bad Gateway');
    });
  });

  describe('with the stored settings', () => {
    const config = {
      id: 'cfg-1',
      hospitalId: 'h1',
      defaultPeriodType: 'WEEKLY',
      defaultDatasetUid: 'DS00000DEFK',
      active: true,
    } as Dhis2FacilityConfig;
    const notice = () =>
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="dhis2-export-needs-config"]',
      );

    it('starts the form from the configured period type and dataset', () => {
      fixture.componentRef.setInput('config', config);
      fixture.componentRef.setInput('configKnown', true);
      fixture.detectChanges();

      expect((component as any).periodType).toBe('WEEKLY');
      expect((component as any).datasetUid).toBe('DS00000DEFK');
      expect(notice()).toBeNull();
    });

    it('keeps what the administrator typed when the same settings arrive again', () => {
      fixture.componentRef.setInput('config', config);
      fixture.detectChanges();
      (component as any).datasetUid = 'DS00000XYZA';
      fixture.componentRef.setInput('config', { ...config });
      fixture.detectChanges();

      expect((component as any).datasetUid).toBe('DS00000XYZA');
    });

    it('says the configuration is missing before an export is attempted', () => {
      fixture.componentRef.setInput('config', null);
      fixture.componentRef.setInput('configKnown', true);
      fixture.detectChanges();

      expect(notice()?.textContent?.trim()).toBe('DHIS2.PANEL.NEEDS_CONFIG');
    });

    it('says the same of a configuration that is switched off', () => {
      fixture.componentRef.setInput('config', { ...config, active: false });
      fixture.componentRef.setInput('configKnown', true);
      fixture.detectChanges();

      expect(notice()).not.toBeNull();
    });

    it('QA DF-10: with no active configuration the button is not the primary one and sends nothing', () => {
      fixture.componentRef.setInput('config', { ...config, active: false });
      fixture.componentRef.setInput('configKnown', true);
      fixture.detectChanges();
      (component as any).periodIso = '202604';
      const button = (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="dhis2-export-trigger"]',
      )!;

      expect(button.classList.contains('btn-primary')).toBeFalse();
      expect(button.classList.contains('btn-secondary')).toBeTrue();
      expect((component as any).triggerGuard()).toBe('DHIS2.PANEL.NEEDS_CONFIG');
      (component as any).onTrigger();
      expect(dhis2.triggerExport).not.toHaveBeenCalled();

      fixture.componentRef.setInput('config', { ...config, dhis2OrgUnitUid: 'OU000000001' });
      fixture.detectChanges();
      expect(button.classList.contains('btn-primary')).toBeTrue();
      expect((component as any).triggerGuard()).toBe(false);
    });

    it('QA DF-09: a malformed dataset identifier is refused for its format', () => {
      fixture.detectChanges();
      (component as any).datasetUid = 'abc';
      (component as any).periodIso = '202604';

      expect((component as any).triggerGuard()).toBe('DHIS2.UID_FORMAT');
    });

    it('stays silent while the settings are unknown (not read, or the read failed)', () => {
      fixture.detectChanges();

      expect(notice()).toBeNull();
    });

    const orgUnitNotice = () =>
      (fixture.nativeElement as HTMLElement).querySelector(
        '[data-testid="dhis2-export-needs-org-unit"]',
      );

    it('says the organisation unit is missing before an export is attempted', () => {
      fixture.componentRef.setInput('config', { ...config, dhis2OrgUnitUid: null });
      fixture.componentRef.setInput('configKnown', true);
      fixture.detectChanges();

      expect(orgUnitNotice()?.textContent?.trim()).toBe('DHIS2.PANEL.NEEDS_ORG_UNIT');
    });

    it('says nothing of it once the hospital has one', () => {
      fixture.componentRef.setInput('config', { ...config, dhis2OrgUnitUid: 'OU000000001' });
      fixture.componentRef.setInput('configKnown', true);
      fixture.detectChanges();

      expect(orgUnitNotice()).toBeNull();
    });
  });

  describe('what an export sends', () => {
    const mapping = (
      hmsConceptSystem: string,
      hmsConceptCode: string,
      over: Partial<Dhis2DataElementMapping> = {},
    ): Dhis2DataElementMapping => ({
      id: `${hmsConceptSystem}|${hmsConceptCode}`,
      hospitalId: 'h1',
      hmsConceptSystem,
      hmsConceptCode,
      dhis2DataElementUid: 'DE000000049',
      dhis2CategoryOptionComboUid: null,
      periodType: 'MONTHLY',
      datasetUid: 'DS00000DEFK',
      active: true,
      createdAt: '2026-05-01T10:00:00',
      updatedAt: '2026-05-01T10:00:00',
      ...over,
    });
    const INDICATOR = 'urn:e-keneya:dhis2:indicator';
    const text = (id: string) =>
      (fixture.nativeElement as HTMLElement)
        .querySelector(`[data-testid="${id}"]`)
        ?.textContent?.replace(/\s+/g, ' ')
        .trim() ?? null;
    const choose = (rows: Dhis2DataElementMapping[]) => {
      dhis2.listMappings.and.returnValue(
        of({ content: rows, totalElements: rows.length, totalPages: 1, number: 0, size: 200 }),
      );
      fixture.detectChanges();
      (component as any).datasetUid = 'DS00000DEFK';
      (component as any).loadMappings();
      fixture.detectChanges();
    };

    it('says nothing until a dataset is chosen', () => {
      fixture.detectChanges();

      expect(text('dhis2-export-content')).toBeNull();
      expect(dhis2.listMappings).not.toHaveBeenCalled();
    });

    it('names what the dataset maps, and what is not sent for want of a mapping', () => {
      choose([
        mapping(INDICATOR, 'CONSULTATIONS'),
        mapping(INDICATOR, 'DEATHS'),
        mapping('http://hl7.org/fhir/sid/cvx', '49'),
        mapping('urn:e-keneya:dhis2:surveillance-disease', 'MALARIA'),
        mapping('http://hl7.org/fhir/sid/icd-10', 'J18.9'),
      ]);

      expect(dhis2.listMappings).toHaveBeenCalledWith('h1', 'DS00000DEFK', 0, 200);
      expect(text('dhis2-export-will-send')).toBe(
        'DHIS2.PANEL.WILL_SENDCOMMON.COLON DHIS2.INDICATOR.VACCINE (49), ' +
          'DHIS2.INDICATOR.CONSULTATIONS, DHIS2.INDICATOR.DEATHS, ' +
          'DHIS2.INDICATOR.DIAGNOSES (MALARIA, J18.9)',
      );
      expect(text('dhis2-export-not-sent')).toBe(
        'DHIS2.PANEL.NOT_SENTCOMMON.COLON DHIS2.INDICATOR.STILLBIRTHS, DHIS2.INDICATOR.DELIVERIES',
      );
    });

    it('a stored mapping the server skips is not announced as sent: it is named as left out', () => {
      choose([
        mapping(INDICATOR, 'DEATHS'),
        mapping(INDICATOR, 'ADMISSIONS'),
        mapping('urn:e-keneya:dhis2:surveillance-disease', 'FLU'),
        mapping('http://hl7.org/fhir/sid/icd-10', 'J1S.9'),
        mapping('http://hl7.org/fhir/sid/icd-10', 'pneumonia'),
        mapping('http://hl7.org/fhir/sid/icd-10', 'e119'),
      ]);

      expect(text('dhis2-export-will-send')).toBe(
        'DHIS2.PANEL.WILL_SENDCOMMON.COLON DHIS2.INDICATOR.DEATHS, DHIS2.INDICATOR.DIAGNOSES (e119)',
      );
      expect(text('dhis2-export-skipped')).toBe(
        'DHIS2.PANEL.SKIPPEDCOMMON.COLON ADMISSIONS, FLU, J1S.9, pneumonia',
      );
    });

    it('with only skipped diagnosis rows, diagnoses are not announced as sent', () => {
      choose([mapping('http://hl7.org/fhir/sid/icd-10', 'J1S.9')]);

      expect(text('dhis2-export-will-send')).toBeNull();
      expect(text('dhis2-export-not-sent')).toContain('DHIS2.INDICATOR.DIAGNOSES');
      expect(text('dhis2-export-skipped')).toContain('J1S.9');
    });

    it('a mapping that is switched off, or of another period type, is not announced as sent', () => {
      choose([
        mapping(INDICATOR, 'CONSULTATIONS', { active: false }),
        mapping(INDICATOR, 'DEATHS', { periodType: 'WEEKLY' }),
      ]);

      expect(text('dhis2-export-will-send')).toBeNull();
      expect(text('dhis2-export-nothing-mapped')).toBe('DHIS2.PANEL.NOTHING_MAPPED');
      expect(text('dhis2-export-not-sent')).toContain('DHIS2.INDICATOR.CONSULTATIONS');
      expect(text('dhis2-export-not-sent')).toContain('DHIS2.INDICATOR.DEATHS');

      // The weekly mapping counts once the export itself is weekly.
      (component as any).periodTypeChosen.set('WEEKLY');
      fixture.detectChanges();
      expect(text('dhis2-export-will-send')).toContain('DHIS2.INDICATOR.DEATHS');
    });

    it('when the mappings cannot be read, it says the content is unknown, not that nothing is mapped', () => {
      dhis2.listMappings.and.returnValue(throwError(() => new Error('network')));
      fixture.detectChanges();
      (component as any).datasetUid = 'DS00000DEFK';
      (component as any).loadMappings();
      fixture.detectChanges();

      expect(text('dhis2-export-content-unknown')).toBe('DHIS2.PANEL.CONTENT_UNKNOWN');
      expect(text('dhis2-export-nothing-mapped')).toBeNull();
      expect(text('dhis2-export-will-send')).toBeNull();
    });

    it('reads the mappings of the configured default dataset on arrival', () => {
      fixture.componentRef.setInput('config', {
        id: 'cfg-1',
        hospitalId: 'h1',
        defaultPeriodType: 'MONTHLY',
        defaultDatasetUid: 'DS00000DEFK',
        dhis2OrgUnitUid: 'OU000000001',
        active: true,
      } as Dhis2FacilityConfig);
      fixture.detectChanges();

      expect(dhis2.listMappings).toHaveBeenCalledWith('h1', 'DS00000DEFK', 0, 200);
    });
  });
});
