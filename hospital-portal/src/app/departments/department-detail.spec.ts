import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, Router, provideRouter } from '@angular/router';

import { DepartmentDetailComponent } from './department-detail';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/** QA r121 S-1: a department that failed to load is not « department not found ». */
describe('DepartmentDetailComponent: a failed load is not an absence', () => {
  let fixture: ComponentFixture<DepartmentDetailComponent>;
  let http: HttpTestingController;
  let toast: jasmine.SpyObj<ToastService>;
  let navigate: jasmine.Spy;

  beforeEach(async () => {
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    await TestBed.configureTestingModule({
      imports: [DepartmentDetailComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: ToastService, useValue: toast },
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => 'd-1' } } } },
      ],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
    navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);
    fixture = TestBed.createComponent(DepartmentDetailComponent);
    fixture.detectChanges();
  });

  /** Answers the department read; the page's other reads are left unanswered. */
  function answerDepartment(body: object, status: number): void {
    const requests = http.match((req) => req.url === '/departments/d-1');
    expect(requests.length).toBe(1);
    if (status === 0) requests[0].error(new ProgressEvent('error'));
    else requests[0].flush(body, { status, statusText: status === 200 ? 'OK' : 'Failed' });
    fixture.detectChanges();
  }

  for (const status of [0, 500, 503]) {
    it(`status ${status}: stays on the page with a retry, and does not say « not found »`, () => {
      answerDepartment({}, status);

      const el = fixture.nativeElement as HTMLElement;
      expect(fixture.componentInstance.loadFailed()).toBeTrue();
      expect(toast.error).not.toHaveBeenCalled();
      expect(navigate).not.toHaveBeenCalled();
      expect(el.querySelector('[data-testid="record-load-failed"]')?.textContent).toContain(
        'COMMON.RECORD_LOAD_FAILED',
      );

      (el.querySelector('[data-testid="record-load-failed"] button') as HTMLButtonElement).click();
      answerDepartment({ id: 'd-1', name: 'Pédiatrie' }, 200);

      expect(fixture.componentInstance.loadFailed()).toBeFalse();
      expect(el.querySelector('[data-testid="record-load-failed"]')).toBeNull();
      expect(fixture.componentInstance.department()?.id).toBe('d-1');
    });
  }

  it('only the 404 says « not found » and returns to the list', () => {
    answerDepartment({}, 404);

    expect(fixture.componentInstance.loadFailed()).toBeFalse();
    expect(toast.error).toHaveBeenCalledOnceWith('DEPARTMENTS.TOAST.NOT_FOUND');
    expect(navigate).toHaveBeenCalledWith(['/departments']);
  });
});
