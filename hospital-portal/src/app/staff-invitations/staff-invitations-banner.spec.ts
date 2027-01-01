import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import { StaffInvitationsBannerComponent } from './staff-invitations-banner';
import {
  StaffInvitationReceived,
  StaffInvitationService,
} from '../services/staff-invitation.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionScopeService } from '../core/session-scope.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('StaffInvitationsBannerComponent (V755)', () => {
  let service: jasmine.SpyObj<StaffInvitationService>;
  let toast: jasmine.SpyObj<ToastService>;
  let sessionScope: jasmine.SpyObj<SessionScopeService>;

  const invitation: StaffInvitationReceived = {
    id: 'inv-1',
    hospitalId: 'h-c',
    hospitalName: 'Clinique C',
    roleCode: 'ROLE_DOCTOR',
    roleName: 'ROLE_DOCTOR',
    status: 'PENDING',
    expiresAt: '2026-12-29T10:00:00',
  };

  function setup(list: StaffInvitationReceived[]) {
    service.listMine.and.returnValue(of(list));
    TestBed.configureTestingModule({
      imports: [StaffInvitationsBannerComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: StaffInvitationService, useValue: service },
        { provide: ToastService, useValue: toast },
        { provide: SessionScopeService, useValue: sessionScope },
      ],
    });
    const fixture = TestBed.createComponent(StaffInvitationsBannerComponent);
    fixture.detectChanges();
    return fixture;
  }

  beforeEach(() => {
    service = jasmine.createSpyObj<StaffInvitationService>('StaffInvitationService', [
      'listMine',
      'accept',
      'decline',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    sessionScope = jasmine.createSpyObj<SessionScopeService>('SessionScopeService', ['hydrate']);
    sessionScope.hydrate.and.returnValue(of(null));
    sessionStorage.removeItem('hms.chosenHospital');
  });

  afterEach(() => TestBed.resetTestingModule());

  it('stays hidden without invitations', () => {
    const fixture = setup([]);
    expect(
      fixture.nativeElement.querySelector('[data-testid="staff-invitations-banner"]'),
    ).toBeNull();
  });

  it('stays hidden when the list cannot be read', () => {
    service.listMine.and.returnValue(throwError(() => ({ status: 500 })));
    TestBed.configureTestingModule({
      imports: [StaffInvitationsBannerComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: StaffInvitationService, useValue: service },
        { provide: ToastService, useValue: toast },
        { provide: SessionScopeService, useValue: sessionScope },
      ],
    });
    const fixture = TestBed.createComponent(StaffInvitationsBannerComponent);
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="staff-invitations-banner"]'),
    ).toBeNull();
  });

  it('shows one entry per invitation with accept and decline', () => {
    const fixture = setup([invitation]);
    const items = fixture.nativeElement.querySelectorAll('[data-testid="staff-invitation"]');
    expect(items.length).toBe(1);
    expect(items[0].querySelector('[data-testid="staff-invitation-accept"]')).not.toBeNull();
    expect(items[0].querySelector('[data-testid="staff-invitation-decline"]')).not.toBeNull();
  });

  it('accepting answers the invitation and removes it', () => {
    service.accept.and.returnValue(of({ ...invitation, status: 'ACCEPTED' }));
    const fixture = setup([invitation]);
    fixture.nativeElement.querySelector('[data-testid="staff-invitation-accept"]').click();
    fixture.detectChanges();
    expect(service.accept).toHaveBeenCalledWith('inv-1');
    expect(service.decline).not.toHaveBeenCalled();
    expect(toast.success).toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[data-testid="staff-invitation"]')).toBeNull();
  });

  it('QA r118 (Y-1): accepting reads the session again, offers the new hospital and keeps the person where they work', () => {
    const here = { id: 'h-b', name: 'Centre B' };
    const invited = { id: 'h-c', name: 'Clinique C' };
    service.accept.and.returnValue(of({ ...invitation, status: 'ACCEPTED' }));
    const fixture = setup([invitation]);
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.forgetChosenHospital();
    roleContext.setRoles(['ROLE_DOCTOR']);
    roleContext.setWorkHospitals([here]);
    roleContext.activeHospitalId = here.id;
    // What the session bootstrap applies once the role is theirs.
    sessionScope.hydrate.and.callFake(() => {
      roleContext.setWorkHospitals([here, invited]);
      return of(null);
    });

    fixture.nativeElement.querySelector('[data-testid="staff-invitation-accept"]').click();

    expect(sessionScope.hydrate).toHaveBeenCalledTimes(1);
    expect(roleContext.hospitalChoices()).toEqual([here, invited]);
    expect(roleContext.hospitalChoicePending())
      .withContext('the page on screen is not replaced by the choice of hospital')
      .toBeFalse();
    expect(roleContext.activeHospitalId).toBe(here.id);
    sessionStorage.removeItem('hms.chosenHospital');
  });

  it('declining leaves the session as it is', () => {
    service.decline.and.returnValue(of({ ...invitation, status: 'DECLINED' }));
    const fixture = setup([invitation]);
    fixture.nativeElement.querySelector('[data-testid="staff-invitation-decline"]').click();
    expect(sessionScope.hydrate).not.toHaveBeenCalled();
  });

  it('declining answers the invitation and removes it', () => {
    service.decline.and.returnValue(of({ ...invitation, status: 'DECLINED' }));
    const fixture = setup([invitation]);
    fixture.nativeElement.querySelector('[data-testid="staff-invitation-decline"]').click();
    fixture.detectChanges();
    expect(service.decline).toHaveBeenCalledWith('inv-1');
    expect(service.accept).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[data-testid="staff-invitation"]')).toBeNull();
  });

  it('a refused answer is said and the list is read again', () => {
    service.accept.and.returnValue(
      throwError(() => ({ status: 409, error: { message: 'Already answered' } })),
    );
    const fixture = setup([invitation]);
    fixture.nativeElement.querySelector('[data-testid="staff-invitation-accept"]').click();
    expect(toast.error).toHaveBeenCalled();
    expect(service.listMine).toHaveBeenCalledTimes(2);
  });
});
