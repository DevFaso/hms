import { TestBed } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { HospitalService } from '../services/hospital.service';
import { PharmacyService } from '../services/pharmacy.service';
import { PharmacyRegistryComponent } from './pharmacy-registry';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('PharmacyRegistryComponent (QA D336)', () => {
  let roles: string[];

  function create(): PharmacyRegistryComponent {
    TestBed.configureTestingModule({
      imports: [PharmacyRegistryComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: PharmacyService,
          useValue: {
            listPharmacies: () => of({ data: { content: [], totalPages: 0 } }),
            searchPharmacies: () => of({ content: [], totalPages: 0 }),
          },
        },
        {
          provide: HospitalService,
          useValue: {
            getHospitals: () => of([]),
            getMyHospitalAsResponse: () => of({ id: 'h1', name: 'Hôpital' }),
          },
        },
        {
          provide: RoleContextService,
          useValue: {
            isSuperAdmin: () => roles.includes('ROLE_SUPER_ADMIN'),
            hasAnyActiveRoleExactly: (wanted: string[]) => wanted.some((r) => roles.includes(r)),
            activeHospitalId: 'h1',
          },
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']),
        },
      ],
    });
    return TestBed.createComponent(PharmacyRegistryComponent).componentInstance;
  }

  describe('QA r117: pharmacies that could not be read are not « no pharmacy »', () => {
    const page = (ids: string[], totalPages = 3) =>
      of({ content: ids.map((id) => ({ id, name: id })), totalPages, totalElements: 60 }) as never;
    const refused = () => throwError(() => ({ status: 504 })) as never;
    function render(first: unknown) {
      roles = ['ROLE_HOSPITAL_ADMIN'];
      create();
      const list = spyOn(TestBed.inject(PharmacyService), 'listPharmacies');
      list.and.returnValue(first as never);
      const fixture = TestBed.createComponent(PharmacyRegistryComponent);
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
      return { fixture, c: fixture.componentInstance, list, el, shown };
    }

    it('a failed first read shows the failure block, and « Réessayer » reads again', () => {
      const { fixture, list, shown } = render(refused());
      expect(shown('pharmacies-load-failed')!.textContent).toContain('COMMON.LIST_LOAD_FAILED');
      expect(shown('pharmacies-empty')).toBeNull();

      list.and.returnValue(page([], 0));
      shown('pharmacies-load-failed')!.querySelector('button')!.click();
      fixture.detectChanges();
      expect(shown('pharmacies-load-failed')).toBeNull();
      expect(shown('pharmacies-empty')).not.toBeNull();
    });

    it('a failed re-read of the same page keeps its rows, said to be possibly out of date', () => {
      const { fixture, c, list, el, shown } = render(page(['ph-1', 'ph-2']));
      list.and.returnValue(refused());
      c.loadPharmacies();
      fixture.detectChanges();
      expect(c.pharmacies().length).toBe(2);
      expect(el.querySelector('.pharmacy-grid')).not.toBeNull();
      expect(shown('pharmacies-load-failed')!.textContent).toContain('COMMON.LIST_STALE');
    });

    it('review of #1822: a failed read of another page drops the rows of the page before', () => {
      const { fixture, c, list, el, shown } = render(page(['ph-1', 'ph-2']));
      list.and.returnValue(refused());
      c.currentPage = 1;
      c.loadPharmacies();
      fixture.detectChanges();
      expect(c.pharmacies()).toEqual([]);
      expect(el.querySelector('.pharmacy-grid')).toBeNull();
      expect(shown('pharmacies-load-failed')!.textContent).toContain('COMMON.LIST_LOAD_FAILED');
      expect(shown('pharmacies-empty')).toBeNull();
    });

    it('review of #1822: an older answer landing late changes nothing', () => {
      const { fixture, c, list, shown } = render(page(['ph-1']));
      const older = new Subject<never>();
      const newer = new Subject<never>();
      list.and.returnValues(older, newer);
      c.loadPharmacies();
      c.loadPharmacies();
      newer.error({ status: 504 });
      older.next({ content: [{ id: 'late', name: 'late' }], totalPages: 1 } as never);
      fixture.detectChanges();
      expect(c.loadFailed()).toBeTrue();
      expect(c.pharmacies().map((p) => p.id)).toEqual(['ph-1']);
      expect(shown('pharmacies-load-failed')).not.toBeNull();
    });
  });

  it('does not offer create, edit or delete to a pharmacist', () => {
    roles = ['ROLE_PHARMACIST'];
    expect(create().canManage()).toBeFalse();
  });

  it('offers them to a hospital admin', () => {
    roles = ['ROLE_HOSPITAL_ADMIN'];
    expect(create().canManage()).toBeTrue();
  });

  it('sends no empty string for an unselected type or mode', () => {
    roles = ['ROLE_HOSPITAL_ADMIN'];
    const c = create();
    c.form = { ...c.form, name: 'P', hospitalId: 'h1', pharmacyType: '', fulfillmentMode: '' };
    const req = c.toRequest();
    expect(req.pharmacyType).toBeUndefined();
    expect(req.fulfillmentMode).toBeUndefined();
  });
});
