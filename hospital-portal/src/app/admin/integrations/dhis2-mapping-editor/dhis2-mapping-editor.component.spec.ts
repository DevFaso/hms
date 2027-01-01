import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { of, Subject, throwError } from 'rxjs';

import { Dhis2MappingEditorComponent } from './dhis2-mapping-editor.component';
import { Dhis2Service } from '../../../services/integrations/dhis2.service';
import { Dhis2DataElementMapping } from '../../../services/integrations/dhis2.model';
import { RoleContextService } from '../../../core/role-context.service';
import { ToastService } from '../../../core/toast.service';
import { ConfirmService } from '../../../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../../../testing/translate-testing.module';

describe('Dhis2MappingEditorComponent', () => {
  let fixture: ComponentFixture<Dhis2MappingEditorComponent>;
  let component: Dhis2MappingEditorComponent;
  let httpMock: HttpTestingController;
  let dhis2: jasmine.SpyObj<Dhis2Service>;
  let roleContext: jasmine.SpyObj<RoleContextService>;
  let toast: jasmine.SpyObj<ToastService>;

  beforeEach(() => {
    dhis2 = jasmine.createSpyObj('Dhis2Service', [
      'listMappings',
      'createMapping',
      'deleteMapping',
    ]);
    roleContext = jasmine.createSpyObj('RoleContextService', [], {
      effectiveHospitalIdForRequest: () => 'h1',
    });
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);

    TestBed.configureTestingModule({
      imports: [Dhis2MappingEditorComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: Dhis2Service, useValue: dhis2 },
        { provide: RoleContextService, useValue: roleContext },
        { provide: ToastService, useValue: toast },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
      ],
    });
    fixture = TestBed.createComponent(Dhis2MappingEditorComponent);
    component = fixture.componentInstance;
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  it('does not auto-load on init (waits for filter input)', () => {
    fixture.detectChanges();
    expect(dhis2.listMappings).not.toHaveBeenCalled();
  });

  it('refreshes list when filterDatasetUid becomes a valid 11-char UID', () => {
    const result = new Subject<{
      content: any[];
      totalElements: number;
      totalPages: number;
      number: number;
      size: number;
    }>();
    dhis2.listMappings.and.returnValue(result);

    fixture.detectChanges();
    (component as any).filterDatasetUid = 'DS00000DEFK';
    (component as any).onFilterChange();

    expect(dhis2.listMappings).toHaveBeenCalledWith('h1', 'DS00000DEFK', 0, 200); // QA D1347
  });

  it('QA DV-02: with no dataset in the filter it asks for one, and never says « no mapping »', () => {
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;

    expect(el.querySelector('[data-testid="dhis2-mapping-needs-dataset"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="dhis2-mapping-empty"]')).toBeNull();
    expect(dhis2.listMappings).not.toHaveBeenCalled();
  });

  it('QA DV-02: starts from the configured dataset and lists its mappings', () => {
    dhis2.listMappings.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 }),
    );
    fixture.componentRef.setInput('config', { id: 'cfg-1', defaultDatasetUid: 'DS00000DEFK' });
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;

    expect(dhis2.listMappings).toHaveBeenCalledWith('h1', 'DS00000DEFK', 0, 200);
    expect((component as any).newRow.datasetUid).toBe('DS00000DEFK');
    // Read and empty: now « no mapping » is true, and said.
    expect(el.querySelector('[data-testid="dhis2-mapping-needs-dataset"]')).toBeNull();
    expect(el.querySelector('[data-testid="dhis2-mapping-empty"]')).not.toBeNull();

    // The same settings arriving again do not overwrite what was typed since.
    (component as any).filterDatasetUid = 'DS00000XYZA';
    fixture.componentRef.setInput('config', { id: 'cfg-1', defaultDatasetUid: 'DS00000DEFK' });
    fixture.detectChanges();
    expect((component as any).filterDatasetUid).toBe('DS00000XYZA');
  });

  it('an invalid filter cancels the read in flight and clears its error and spinner', () => {
    const slow = new Subject<{
      content: Dhis2DataElementMapping[];
      totalElements: number;
      totalPages: number;
      number: number;
      size: number;
    }>();
    dhis2.listMappings.and.returnValue(slow);
    fixture.detectChanges();
    (component as any).filterDatasetUid = 'DS00000DEFK';
    (component as any).onFilterChange();
    expect((component as any).loading()).toBeTrue();

    (component as any).filterDatasetUid = 'DS0';
    (component as any).onFilterChange();
    expect((component as any).loading()).toBeFalse();
    expect(slow.observed).toBeFalse();
    // The late answer of the cancelled read does not fill the list.
    slow.next({
      content: [{ id: 'm1' } as Dhis2DataElementMapping],
      totalElements: 1,
      totalPages: 1,
      number: 0,
      size: 200,
    });
    expect((component as any).rows()).toEqual([]);

    // A failed read, then an invalid filter: the error is not left standing.
    dhis2.listMappings.and.returnValue(throwError(() => new Error('down')));
    (component as any).filterDatasetUid = 'DS00000DEFK';
    (component as any).onFilterChange();
    expect((component as any).error()).toBeTrue();
    (component as any).filterDatasetUid = '';
    (component as any).onFilterChange();
    expect((component as any).error()).toBeFalse();
  });

  it('REGRESSION: onFilterChange syncs newRow.datasetUid (Copilot bug #1)', () => {
    dhis2.listMappings.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 }),
    );
    fixture.detectChanges();
    (component as any).filterDatasetUid = 'DS00000DEFK';
    (component as any).onFilterChange();

    // canAdd() also requires the other fields filled, so populate them first.
    (component as any).newRow.dhis2DataElementUid = 'DE000000049';
    (component as any).newRow.hmsConceptCode = '49';

    expect((component as any).newRow.datasetUid).toBe('DS00000DEFK');
    expect((component as any).canAdd()).toBe(true);
  });

  it('clears rows when filter is not a valid UID', () => {
    fixture.detectChanges();
    (component as any).filterDatasetUid = 'tooShort';
    (component as any).onFilterChange();

    expect((component as any).rows().length).toBe(0);
    expect(dhis2.listMappings).not.toHaveBeenCalled();
  });

  it('onAdd POSTs the mapping and refreshes on success', () => {
    const created = {
      id: 'm1',
      hospitalId: 'h1',
      hmsConceptSystem: 'http://hl7.org/fhir/sid/cvx',
      hmsConceptCode: '49',
      dhis2DataElementUid: 'DE000000049',
      dhis2CategoryOptionComboUid: null,
      periodType: 'MONTHLY' as const,
      datasetUid: 'DS00000DEFK',
      active: true,
      createdAt: '2026-05-01T10:00:00',
      updatedAt: '2026-05-01T10:00:00',
    };
    dhis2.createMapping.and.returnValue(of(created));
    dhis2.listMappings.and.returnValue(
      of({
        content: [created],
        totalElements: 1,
        totalPages: 1,
        number: 0,
        size: 20,
      }),
    );

    fixture.detectChanges();
    (component as any).filterDatasetUid = 'DS00000DEFK';
    (component as any).onFilterChange();
    (component as any).newRow.hmsConceptCode = '49';
    (component as any).newRow.dhis2DataElementUid = 'DE000000049';
    (component as any).onAdd();

    expect(dhis2.createMapping).toHaveBeenCalled();
    expect(toast.success).toHaveBeenCalledWith('DHIS2.MAPPINGS.ADDED');
  });

  describe('what a mapping sends', () => {
    const emptyPage = { content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 };
    const exposed = () =>
      component as unknown as {
        kind: string;
        filterDatasetUid: string;
        newRow: { hmsConceptSystem: string; hmsConceptCode: string; dhis2DataElementUid: string };
        onKindChange: () => void;
        onFilterChange: () => void;
        onAdd: () => void;
        canAdd: () => boolean;
        addGuard: () => string | boolean;
      };
    const choose = (kind: string) => {
      exposed().kind = kind;
      exposed().onKindChange();
      fixture.detectChanges();
    };
    const el = () => fixture.nativeElement as HTMLElement;

    beforeEach(() => {
      dhis2.listMappings.and.returnValue(of(emptyPage));
      fixture.detectChanges();
      exposed().filterDatasetUid = 'DS00000DEFK';
      exposed().onFilterChange();
    });

    it('offers vaccinations, the four figures, a disease and a diagnosis', () => {
      const options = Array.from(
        el().querySelectorAll<HTMLOptionElement>('[data-testid="dhis2-mapping-add-kind"] option'),
      ).map((o) => o.value);

      expect(options).toEqual([
        'VACCINE',
        'CONSULTATIONS',
        'DEATHS',
        'STILLBIRTHS',
        'DELIVERIES',
        'DISEASE',
        'DIAGNOSIS',
      ]);
    });

    it('a figure without a code of its own asks for none and is sent under its name', () => {
      dhis2.createMapping.and.returnValue(of({} as Dhis2DataElementMapping));
      choose('CONSULTATIONS');

      expect(el().querySelector('[data-testid="dhis2-mapping-add-code"]')).toBeNull();
      exposed().newRow.dhis2DataElementUid = 'DEconsult01';
      expect(exposed().canAdd()).toBe(true);
      exposed().onAdd();

      expect(dhis2.createMapping.calls.mostRecent().args[1]).toEqual(
        jasmine.objectContaining({
          hmsConceptSystem: 'urn:e-keneya:dhis2:indicator',
          hmsConceptCode: 'CONSULTATIONS',
          dhis2DataElementUid: 'DEconsult01',
          datasetUid: 'DS00000DEFK',
        }),
      );
    });

    it('QA DF-09: a malformed identifier is refused for its format, not as a missing field', () => {
      choose('CONSULTATIONS');
      expect(exposed().addGuard()).toBe(true);
      exposed().newRow.dhis2DataElementUid = 'trop-court';
      expect(exposed().addGuard()).toBe('DHIS2.UID_FORMAT');
      exposed().onAdd();
      expect(dhis2.createMapping).not.toHaveBeenCalled();
      exposed().newRow.dhis2DataElementUid = 'DEconsult01';
      expect(exposed().addGuard()).toBe(false);
    });

    it('an emptied category option combo is sent as null, not as an empty string', () => {
      dhis2.createMapping.and.returnValue(of({} as Dhis2DataElementMapping));
      choose('CONSULTATIONS');
      exposed().newRow.dhis2DataElementUid = 'DEconsult01';
      (
        exposed().newRow as { dhis2CategoryOptionComboUid?: string | null }
      ).dhis2CategoryOptionComboUid = '';
      exposed().onAdd();

      expect(dhis2.createMapping.calls.mostRecent().args[1].dhis2CategoryOptionComboUid).toBeNull();
    });

    it('QA DF-08: « Delete » is a styled button, not a bare browser one', () => {
      dhis2.listMappings.and.returnValue(
        of({
          ...emptyPage,
          content: [
            {
              id: 'm1',
              hmsConceptSystem: 'urn:e-keneya:dhis2:indicator',
              hmsConceptCode: 'CONSULTATIONS',
              dhis2DataElementUid: 'DEconsult01',
              periodType: 'MONTHLY',
              active: true,
            } as Dhis2DataElementMapping,
          ],
          totalElements: 1,
          totalPages: 1,
        }),
      );
      exposed().onFilterChange();
      fixture.detectChanges();
      const button = el().querySelector('[data-testid="dhis2-mapping-delete"]');
      expect(button?.classList.contains('btn-secondary')).toBeTrue();
    });

    it('a diagnosis asks for its ICD-10 code and cannot be added without one', () => {
      choose('DIAGNOSIS');
      exposed().newRow.dhis2DataElementUid = 'DEpneumon01';

      expect(el().querySelector('[data-testid="dhis2-mapping-add-code"]')).not.toBeNull();
      expect(exposed().newRow.hmsConceptSystem).toBe('http://hl7.org/fhir/sid/icd-10');
      expect(exposed().canAdd()).toBe(false);
      exposed().newRow.hmsConceptCode = 'J18.9';
      expect(exposed().canAdd()).toBe(true);
    });

    it('a disease is chosen from the surveillance list, not typed', () => {
      choose('DISEASE');

      const options = el().querySelectorAll('[data-testid="dhis2-mapping-add-disease"] option');
      expect(options.length).toBe(14);
      expect(exposed().newRow.hmsConceptSystem).toBe('urn:e-keneya:dhis2:surveillance-disease');
      expect(exposed().newRow.hmsConceptCode).toBe('MALARIA');
    });

    it('says what the chosen figure counts', () => {
      choose('DEATHS');

      expect(
        el().querySelector('[data-testid="dhis2-mapping-kind-help"]')?.textContent?.trim(),
      ).toBe('DHIS2.INDICATOR_HELP.DEATHS');
    });

    it('after an add, the kind stays chosen and the next row is sent under it too', () => {
      dhis2.createMapping.and.returnValue(of({} as Dhis2DataElementMapping));
      choose('DELIVERIES');
      exposed().newRow.dhis2DataElementUid = 'DEdeliver01';
      exposed().onAdd();

      expect(exposed().newRow.hmsConceptSystem).toBe('urn:e-keneya:dhis2:indicator');
      expect(exposed().newRow.hmsConceptCode).toBe('DELIVERIES');
    });

    it('lists a stored mapping in words, and a system it does not offer as stored', () => {
      const row = (id: string, hmsConceptSystem: string, hmsConceptCode: string) => ({
        id,
        hospitalId: 'h1',
        hmsConceptSystem,
        hmsConceptCode,
        dhis2DataElementUid: 'DE000000049',
        dhis2CategoryOptionComboUid: null,
        periodType: 'MONTHLY' as const,
        datasetUid: 'DS00000DEFK',
        active: true,
        createdAt: '2026-05-01T10:00:00',
        updatedAt: '2026-05-01T10:00:00',
      });
      dhis2.listMappings.and.returnValue(
        of({
          content: [
            row('m1', 'urn:e-keneya:dhis2:indicator', 'DEATHS'),
            row('m2', 'http://hl7.org/fhir/sid/cvx', '49'),
            row('m3', 'http://loinc.org', '1234-5'),
          ],
          totalElements: 3,
          totalPages: 1,
          number: 0,
          size: 200,
        }),
      );
      exposed().onFilterChange();
      fixture.detectChanges();

      const cells = Array.from(el().querySelectorAll('[data-testid="dhis2-mapping-what"]')).map(
        (c) => c.textContent?.trim(),
      );
      expect(cells).toEqual([
        'DHIS2.INDICATOR.DEATHS',
        'DHIS2.INDICATOR.VACCINE',
        'http://loinc.org',
      ]);
    });
  });

  it('QA CX-010: deleting a mapping asks first; a no sends nothing', async () => {
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    const component = TestBed.createComponent(Dhis2MappingEditorComponent)
      .componentInstance as unknown as { onDelete(id: string): Promise<void> };
    await component.onDelete('m1');
    expect(ask).toHaveBeenCalledTimes(1);
    expect(dhis2.deleteMapping).not.toHaveBeenCalled();

    ask.and.resolveTo(true);
    dhis2.deleteMapping.and.returnValue(of(void 0));
    await component.onDelete('m1');
    expect(dhis2.deleteMapping).toHaveBeenCalledTimes(1);
  });
});
