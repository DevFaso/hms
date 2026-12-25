import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';

import { RoleContextService } from '../../core/role-context.service';
import { LabTestConfigComponent } from './lab-test-config';

/**
 * Review of #1837 (QA r118, Y-1): the page kept the FIRST active row of
 * GET /me/assignments. Somebody working at two hospitals then wrote at the
 * hospital they chose under the other hospital's assignment, and the server
 * refused it. The assignment is the acting hospital's, whatever the order.
 */
describe('LabTestConfigComponent — the assignment of the acting hospital (review of #1837)', () => {
  const atA = { id: 'at-a', hospitalId: 'A', roleCode: 'ROLE_LAB_MANAGER', active: true };
  const atB = { id: 'at-b', hospitalId: 'B', roleCode: 'ROLE_LAB_MANAGER', active: true };

  function assignmentAt(hospitalId: string, rows: unknown[]): unknown {
    TestBed.configureTestingModule({
      imports: [LabTestConfigComponent, TranslateModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
    const roles = TestBed.inject(RoleContextService);
    roles.setRoles(['ROLE_LAB_MANAGER']);
    roles.setPermittedHospitalIds(['A', 'B']);
    roles.activeHospitalId = hospitalId;
    const fixture = TestBed.createComponent(LabTestConfigComponent);
    fixture.componentInstance.ngOnInit();
    TestBed.inject(HttpTestingController)
      .match((r) => r.url.includes('/assignments'))
      .forEach((r) => r.flush(rows));
    return (fixture.componentInstance as unknown as Record<string, unknown>)['activeAssignmentId'];
  }

  it('at the second hospital, the second hospital’s assignment is used, not the first row', () => {
    expect(assignmentAt('B', [atA, atB])).toBe('at-b');
  });

  it('at the first hospital, the same holds with the list the other way round', () => {
    expect(assignmentAt('A', [atB, atA])).toBe('at-a');
  });

  it('no assignment at the acting hospital: another hospital’s never stands in', () => {
    expect(assignmentAt('B', [atA])).toBe('');
  });
});
