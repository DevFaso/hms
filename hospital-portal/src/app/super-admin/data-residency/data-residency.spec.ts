import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';

import { DataResidencyComponent } from './data-residency';
import { DataResidencyService } from '../../services/data-residency.service';
import {
  OrganizationRegion,
  OrganizationRegionChange,
  OrganizationRegionRow,
} from '../../services/data-residency.model';
import { ToastService } from '../../core/toast.service';
import { expectEmptySubmitRefusal } from '../../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const REGIONS: OrganizationRegion[] = [
  'BF',
  'CI',
  'SN',
  'GA',
  'CM',
  'BJ',
  'TG',
  'ML',
  'NE',
  'ML_OAPI',
  'EU',
  'US',
  'OTHER',
];

const fakeRows = (): OrganizationRegionRow[] => [
  { organizationId: 'o1', organizationName: 'Alpha Clinic', organizationCode: 'ACL', region: 'BF' },
  {
    organizationId: 'o2',
    organizationName: 'Beta Hospital',
    organizationCode: 'BHP',
    region: 'BF',
  },
  { organizationId: 'o3', organizationName: 'Gamma Health', organizationCode: 'GMH', region: 'SN' },
];

describe('DataResidencyComponent (MVP-9)', () => {
  let service: jasmine.SpyObj<DataResidencyService>;
  let toast: jasmine.SpyObj<ToastService>;

  function setup(): DataResidencyComponent {
    TestBed.configureTestingModule({
      imports: [DataResidencyComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: DataResidencyService, useValue: service },
        { provide: ToastService, useValue: toast },
      ],
    });
    const fixture = TestBed.createComponent(DataResidencyComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  beforeEach(() => {
    service = jasmine.createSpyObj<DataResidencyService>('DataResidencyService', [
      'listAvailableRegions',
      'getRegionSnapshot',
      'getRegion',
      'updateRegion',
      'getRegionHistory',
    ]);
    service.listAvailableRegions.and.returnValue(of(REGIONS));
    service.getRegionSnapshot.and.returnValue(of(fakeRows()));
    service.getRegionHistory.and.returnValue(of([]));
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
  });

  it('renders the snapshot rows when loading succeeds', () => {
    const cmp = setup();

    expect(cmp.loading()).toBeFalse();
    expect(cmp.errored()).toBeFalse();
    expect(cmp.rows().length).toBe(3);
    expect(cmp.availableRegions().length).toBe(REGIONS.length);
  });

  it('shows the error panel when the snapshot call fails', () => {
    service.getRegionSnapshot.and.returnValue(throwError(() => new Error('boom')));

    const cmp = setup();

    expect(cmp.loading()).toBeFalse();
    expect(cmp.errored()).toBeTrue();
    expect(cmp.rows().length).toBe(0);
  });

  it('builds a distribution map keyed by region with descending counts', () => {
    const cmp = setup();
    const entries = cmp.distributionEntries();

    expect(entries.length).toBe(2);
    expect(entries[0].region).toBe('BF');
    expect(entries[0].count).toBe(2);
    expect(entries[1].region).toBe('SN');
    expect(entries[1].count).toBe(1);
  });

  it('filters visible rows by the selected region', () => {
    const cmp = setup();

    expect(cmp.visibleRows().length).toBe(3);
    cmp.setFilter('SN');
    expect(cmp.visibleRows().length).toBe(1);
    expect(cmp.visibleRows()[0].organizationCode).toBe('GMH');
    cmp.setFilter('');
    expect(cmp.visibleRows().length).toBe(3);
  });

  it('opens an edit form when retag is clicked, populated with the current row', () => {
    const cmp = setup();
    const target = cmp.rows()[0];

    cmp.startEdit(target);
    const state = cmp.editing();

    expect(state).not.toBeNull();
    expect(state!.organizationId).toBe(target.organizationId);
    expect(state!.region).toBe(target.region);
    expect(state!.busy).toBeFalse();
  });

  it('identifies the selected organization in the edit form when switching rows', () => {
    setup();
    const fixture = TestBed.createComponent(DataResidencyComponent);
    fixture.detectChanges();
    const cmp = fixture.componentInstance;
    cmp.startEdit(cmp.rows()[0]);
    fixture.detectChanges();
    const target = () =>
      fixture.nativeElement.querySelector('[data-test=edit-organization]').textContent;
    expect(target()).toContain('Alpha Clinic');
    expect(target()).toContain('ACL');
    cmp.startEdit(cmp.rows()[1]);
    fixture.detectChanges();
    expect(target()).toContain('Beta Hospital');
    expect(target()).toContain('BHP');
    expect(target()).not.toContain('Alpha Clinic');
  });

  it('persists the region update and patches the row in place on success', () => {
    const updated: OrganizationRegionRow = {
      organizationId: 'o1',
      organizationName: 'Alpha Clinic',
      organizationCode: 'ACL',
      region: 'EU',
    };
    service.updateRegion.and.returnValue(of(updated));

    const cmp = setup();
    cmp.startEdit(cmp.rows()[0]);
    cmp.patchEdit('region', 'EU');
    cmp.patchEdit('reason', 'GDPR migration');
    cmp.submitEdit();
    expect(service.updateRegion).not.toHaveBeenCalled();
    cmp.patchEdit('regionConfirmed', true);
    cmp.submitEdit();

    expect(service.updateRegion).toHaveBeenCalledWith('o1', {
      region: 'EU',
      reason: 'GDPR migration',
      regionConfirmed: true,
    });
    expect(cmp.editing()).toBeNull();
    expect(cmp.rows().find((r) => r.organizationId === 'o1')!.region).toBe('EU');
  });

  it('keeps the edit form open and surfaces an error key when the update fails', () => {
    service.updateRegion.and.returnValue(throwError(() => new Error('boom')));

    const cmp = setup();
    cmp.startEdit(cmp.rows()[0]);
    cmp.patchEdit('region', 'EU');
    cmp.patchEdit('reason', 'GDPR migration');
    cmp.patchEdit('regionConfirmed', true);
    cmp.submitEdit();

    const state = cmp.editing();
    expect(state).not.toBeNull();
    expect(state!.busy).toBeFalse();
    expect(state!.error).toBe('ORG_REGION.ERROR.UPDATE_FAILED');
  });

  describe('QA r82 D4709: reason required, saved message, history', () => {
    it('pressing « Enregistrer » with no reason marks the reason field and sends nothing', () => {
      setup();
      const fixture = TestBed.createComponent(DataResidencyComponent);
      fixture.detectChanges();
      document.body.appendChild(fixture.nativeElement);
      fixture.componentInstance.startEdit(fixture.componentInstance.rows()[0]);
      fixture.detectChanges();

      const marked = expectEmptySubmitRefusal(fixture, {
        button: '[data-testid="region-edit-submit"]',
        alsoMarked: ['org-region-reason'],
        sent: service.updateRegion,
      });

      expect(marked).toContain('org-region-reason');
      (fixture.nativeElement as HTMLElement).remove();
    });

    it('refuses a change without a reason on the reason field, and sends nothing', () => {
      const cmp = setup();
      cmp.startEdit(cmp.rows()[0]);
      cmp.patchEdit('region', 'CI');
      cmp.patchEdit('reason', '   ');
      cmp.patchEdit('regionConfirmed', true);
      cmp.submitEdit();

      expect(service.updateRegion).not.toHaveBeenCalled();
      expect(cmp.editing()!.reasonError).toBe('ORG_REGION.ERROR.REASON_REQUIRED');
      expect(cmp.editing()!.busy).toBeFalse();
    });

    it('marks the reason field with the reason the server refused it for', () => {
      service.updateRegion.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 400,
              error: {
                error: 'Validation Failed',
                message: 'Validation Failed',
                fieldErrors: { reason: 'Le motif est obligatoire.' },
              },
            }),
        ),
      );
      const cmp = setup();
      cmp.startEdit(cmp.rows()[0]);
      cmp.patchEdit('reason', 'x');
      cmp.patchEdit('regionConfirmed', true);
      cmp.submitEdit();

      expect(cmp.editing()!.reasonError).toBe('Le motif est obligatoire.');
      expect(cmp.editing()!.error).toBeNull();
    });

    it('confirms the save with a message and shows the history again, with the new change', () => {
      const updated: OrganizationRegionRow = {
        organizationId: 'o1',
        organizationName: 'Alpha Clinic',
        organizationCode: 'ACL',
        region: 'CI',
      };
      service.updateRegion.and.returnValue(of(updated));
      const cmp = setup();
      cmp.startEdit(cmp.rows()[0]);
      cmp.patchEdit('region', 'CI');
      cmp.patchEdit('reason', 'Siège transféré');
      cmp.patchEdit('regionConfirmed', true);
      cmp.submitEdit();

      expect(toast.success).toHaveBeenCalledTimes(1);
      // once when the form opened, once after the save
      expect(service.getRegionHistory).toHaveBeenCalledTimes(2);
      expect(cmp.history()!.organizationId).toBe('o1');
    });

    it('lists who changed the region, when, from what to what and why', () => {
      const changes: OrganizationRegionChange[] = [
        {
          changedAt: '2026-11-28T10:00:00',
          changedBy: 'superadmin',
          previousRegion: 'BF',
          newRegion: 'CI',
          reason: 'Siège transféré à Abidjan',
        },
        {
          changedAt: '2026-11-01T10:00:00',
          changedBy: null,
          previousRegion: null,
          newRegion: 'BF',
          reason: null,
        },
      ];
      service.getRegionHistory.and.returnValue(of(changes));
      setup();
      const fixture = TestBed.createComponent(DataResidencyComponent);
      fixture.detectChanges();
      fixture.componentInstance.openHistory(fixture.componentInstance.rows()[0]);
      fixture.detectChanges();

      const root = fixture.nativeElement as HTMLElement;
      const items = root.querySelectorAll('[data-test="history-list"] li');
      expect(items.length).toBe(2);
      expect(items[0].textContent).toContain('ORG_REGION.HISTORY_CHANGE');
      expect(items[0].textContent).toContain('Siège transféré à Abidjan');
      expect(items[1].textContent).toContain('ORG_REGION.HISTORY_REAFFIRMED');
      expect(items[1].textContent).toContain('ORG_REGION.HISTORY_NO_REASON');
      expect(service.getRegionHistory).toHaveBeenCalledWith('o1');
    });

    it('says when an organisation has no recorded change, and when the history cannot load', () => {
      setup();
      const fixture = TestBed.createComponent(DataResidencyComponent);
      fixture.detectChanges();
      fixture.componentInstance.openHistory(fixture.componentInstance.rows()[0]);
      fixture.detectChanges();
      const root = fixture.nativeElement as HTMLElement;
      expect(root.querySelector('[data-test="history-empty"]')).not.toBeNull();

      service.getRegionHistory.and.returnValue(throwError(() => new Error('boom')));
      fixture.componentInstance.openHistory(fixture.componentInstance.rows()[1]);
      fixture.detectChanges();
      expect(root.querySelector('[data-test="history-error"]')).not.toBeNull();
    });
  });

  it('cancels the edit form and discards in-flight changes', () => {
    const cmp = setup();
    cmp.startEdit(cmp.rows()[0]);
    cmp.patchEdit('region', 'US');
    cmp.cancelEdit();

    expect(cmp.editing()).toBeNull();
    expect(cmp.rows()[0].region).toBe('BF');
  });
});
