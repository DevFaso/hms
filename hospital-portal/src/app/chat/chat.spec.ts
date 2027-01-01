import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { ChatComponent } from './chat';
import { AuthService } from '../auth/auth.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * #776 closed `GET /users` (the staff directory) to patients, and the
 * new-conversation picker listed it for everyone — so a patient opening the
 * picker got "Failed to load users" and could only reply to old threads.
 *
 * A patient's picker is now their care team plus the clinicians of their
 * appointments, as the native apps build it. These cases pin that a patient
 * never asks `/users`, what the list holds, and that one failing source
 * neither hides the other nor turns into "you have nobody".
 */
describe('ChatComponent new-conversation picker', () => {
  const SELF = 'user-self';
  const CARE_TEAM = '/me/patient/care-team';
  const APPOINTMENTS = '/me/patient/appointments';

  let fixture: ComponentFixture<ChatComponent>;
  let component: ChatComponent;
  let httpMock: HttpTestingController;
  let auth: jasmine.SpyObj<AuthService>;
  let toast: jasmine.SpyObj<ToastService>;
  let roleContext: RoleContextService;

  function setUp(roles: string[], activeRole: string | null = null): void {
    auth = jasmine.createSpyObj('AuthService', ['getUserId', 'getUserProfile', 'getRoles']);
    auth.getUserId.and.returnValue(SELF);
    auth.getRoles.and.returnValue(roles);
    toast = jasmine.createSpyObj('ToastService', ['error', 'warning', 'success', 'info']);

    TestBed.configureTestingModule({
      imports: [ChatComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        { provide: ToastService, useValue: toast },
      ],
    });
    roleContext = TestBed.inject(RoleContextService);
    roleContext.activeRole = activeRole;
    httpMock = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ChatComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    httpMock.expectOne((r) => r.url === `/chat/conversations/${SELF}`).flush([]);
  }

  afterEach(() => httpMock.verify());

  function openPicker(): void {
    component.openNewConversation();
    fixture.detectChanges();
  }

  function flushCareTeam(body: unknown): void {
    httpMock.expectOne((r) => r.url === CARE_TEAM).flush({ data: body });
  }

  function flushAppointments(rows: unknown[]): void {
    httpMock.expectOne((r) => r.url === APPOINTMENTS).flush({ data: rows });
  }

  function failRequest(url: string): void {
    httpMock
      .expectOne((r) => r.url === url)
      .flush({ message: 'boom' }, { status: 500, statusText: 'Server Error' });
  }

  function pickerText(): string {
    fixture.detectChanges();
    const panel = (fixture.nativeElement as HTMLElement).querySelector('.new-conv-panel');
    return panel?.textContent ?? '';
  }

  describe('as a patient', () => {
    beforeEach(() => setUp(['ROLE_PATIENT']));

    it('returns to the mobile list without discarding the active conversation or its unsent text', () => {
      const conversation = {
        conversationUserId: 'doctor-read',
        conversationUserName: 'Praticien Test',
      } as never;
      component.activeConversation.set(conversation);
      component.mobileListVisible.set(false);
      component.messageText = 'Unsent text';
      component.showConversationList();
      fixture.detectChanges();
      expect(component.mobileListVisible()).toBeTrue();
      expect(component.activeConversation()).toBe(conversation);
      expect(component.messageText).toBe('Unsent text');
      httpMock.expectNone((r) => r.url === '/chat/send');
    });

    it('lists the care team then the appointment clinicians, deduped, without self or /users', () => {
      openPicker();
      httpMock.expectNone((r) => r.url === '/users');

      flushCareTeam({
        primaryCare: {
          id: 'pcp-1',
          doctorUserId: 'doc-a',
          doctorDisplay: 'Awa Traore',
          hospitalName: 'CHU Yalgado',
          current: true,
        },
        primaryCareHistory: [
          // the current PCP again, as the history also carries it
          { id: 'pcp-1', doctorUserId: 'doc-a', doctorDisplay: 'Awa Traore', current: true },
          { id: 'pcp-0', doctorUserId: 'doc-b', doctorDisplay: 'Boris Kabore', current: false },
          // no user id: nothing can address a message to it
          { id: 'pcp-x', doctorUserId: null, doctorDisplay: 'Ghost', current: false },
        ],
      });
      flushAppointments([
        { id: 'ap-1', staffUserId: 'doc-b', staffName: 'Boris Kabore', hospitalName: 'CMA' },
        { id: 'ap-2', staffUserId: 'doc-c', staffName: 'Chantal Ouedraogo', hospitalName: 'CMA' },
        { id: 'ap-3', staffUserId: 'doc-c', staffName: 'Chantal Ouedraogo', hospitalName: 'CMA' },
        { id: 'ap-4', staffUserId: SELF, staffName: 'Myself' },
        { id: 'ap-5', staffUserId: null, staffName: 'No user' },
        { id: 'ap-6', staffUserId: 'doc-d', staffName: '  ' },
      ]);
      httpMock.expectNone((r) => r.url === '/users');

      expect(component.availableUsers().map((u) => u.id)).toEqual(['doc-a', 'doc-b', 'doc-c']);
      expect(component.availableUsers().map((u) => u.name)).toEqual([
        'Awa Traore',
        'Boris Kabore',
        'Chantal Ouedraogo',
      ]);
      expect(component.loadingUsers()).toBeFalse();
      expect(toast.error).not.toHaveBeenCalled();
      expect(toast.warning).not.toHaveBeenCalled();
      const text = pickerText();
      expect(text).toContain('Awa Traore');
      expect(text).toContain('CHU Yalgado');
    });

    it('still shows the appointment clinicians when the care team fails', () => {
      openPicker();
      failRequest(CARE_TEAM);
      flushAppointments([{ id: 'ap-1', staffUserId: 'doc-c', staffName: 'Chantal Ouedraogo' }]);
      httpMock.expectNone((r) => r.url === '/users');

      expect(component.availableUsers().map((u) => u.id)).toEqual(['doc-c']);
      expect(toast.warning).toHaveBeenCalledOnceWith('CHAT.RECIPIENTS_PARTIAL_LOAD');
      expect(toast.error).not.toHaveBeenCalled();
      expect(component.noRecipientsYet()).toBeFalse();
    });

    it('still shows the care team when the appointments fail', () => {
      openPicker();
      flushCareTeam({
        primaryCare: { id: 'pcp-1', doctorUserId: 'doc-a', doctorDisplay: 'Awa Traore' },
        primaryCareHistory: [],
      });
      failRequest(APPOINTMENTS);

      expect(component.availableUsers().map((u) => u.id)).toEqual(['doc-a']);
      expect(toast.warning).toHaveBeenCalledOnceWith('CHAT.RECIPIENTS_PARTIAL_LOAD');
      expect(toast.error).not.toHaveBeenCalled();
    });

    it('a partial failure with nothing loaded does not claim the patient has nobody', () => {
      openPicker();
      failRequest(CARE_TEAM);
      flushAppointments([]);

      expect(component.noRecipientsYet()).toBeFalse();
      expect(pickerText()).toContain('CHAT.NO_USERS_FOUND');
      expect(pickerText()).not.toContain('CHAT.NO_MESSAGE_RECIPIENTS');
    });

    it('shows the empty state, not an error, when both sources are empty', () => {
      openPicker();
      flushCareTeam({ primaryCare: null, primaryCareHistory: [] });
      flushAppointments([]);

      expect(component.availableUsers()).toEqual([]);
      expect(component.noRecipientsYet()).toBeTrue();
      expect(toast.error).not.toHaveBeenCalled();
      expect(toast.warning).not.toHaveBeenCalled();
      const text = pickerText();
      expect(text).toContain('CHAT.NO_MESSAGE_RECIPIENTS');
      expect(text).not.toContain('CHAT.NO_USERS_FOUND');
    });

    it('reports an error, not an empty care team, when both sources fail', () => {
      openPicker();
      failRequest(CARE_TEAM);
      failRequest(APPOINTMENTS);

      expect(toast.error).toHaveBeenCalledOnceWith('CHAT.RECIPIENTS_LOAD_FAILED');
      expect(component.noRecipientsYet()).toBeFalse();
      expect(pickerText()).not.toContain('CHAT.NO_MESSAGE_RECIPIENTS');
    });

    it('searches the clinicians by name and hospital', () => {
      openPicker();
      flushCareTeam({
        primaryCare: {
          id: 'p',
          doctorUserId: 'doc-a',
          doctorDisplay: 'Awa Traore',
          hospitalName: 'CHU Yalgado',
        },
        primaryCareHistory: [],
      });
      flushAppointments([
        { id: 'ap', staffUserId: 'doc-c', staffName: 'Chantal Ouedraogo', hospitalName: 'CMA' },
      ]);

      component.userSearchTerm.set('yalgado');
      expect(component.filteredUsers().map((u) => u.id)).toEqual(['doc-a']);
      component.userSearchTerm.set('chantal');
      expect(component.filteredUsers().map((u) => u.id)).toEqual(['doc-c']);
    });

    it('opens a thread addressed to the clinician user id', () => {
      openPicker();
      flushCareTeam({ primaryCare: null, primaryCareHistory: [] });
      flushAppointments([{ id: 'ap', staffUserId: 'doc-c', staffName: 'Chantal Ouedraogo' }]);

      component.startConversationWith(component.availableUsers()[0]);
      httpMock.expectOne((r) => r.url === `/chat/history/${SELF}/doc-c`).flush([]);
      httpMock.expectOne((r) => r.url === `/chat/mark-read/doc-c/${SELF}`).flush(null);

      expect(component.activeConversation()?.conversationUserId).toBe('doc-c');
      expect(component.activeConversation()?.conversationUserName).toBe('Chantal Ouedraogo');
    });
  });

  it('QA D257: a patient is not told to chat "with colleagues"', () => {
    setUp(['ROLE_PATIENT']);
    expect(component.subtitleKey).toBe('CHAT.SUBTITLE_PATIENT');
  });

  it('QA D257: staff keep the colleagues subtitle', () => {
    setUp(['ROLE_DOCTOR']);
    expect(component.subtitleKey).toBe('CHAT.SUBTITLE');
  });

  it('uses the patient picker for a dual-role user acting as the patient', () => {
    setUp(['ROLE_NURSE', 'ROLE_PATIENT'], 'ROLE_PATIENT');
    openPicker();
    // QA D6403: acting as the patient, the page asks once whether the account is a read-only minor's.
    httpMock.expectOne('/me/patient/profile').flush({ data: { id: 'p-1', portalRights: null } });
    httpMock.expectNone((r) => r.url === '/users');
    flushCareTeam({ primaryCare: null, primaryCareHistory: [] });
    flushAppointments([]);
    expect(component.noRecipientsYet()).toBeTrue();
  });

  it('QA D6403: a 13-14-year-old patient reads the messages but is not offered to write one', () => {
    setUp(['ROLE_PATIENT'], 'ROLE_PATIENT');
    fixture.detectChanges();
    httpMock.expectOne('/me/patient/profile').flush({
      data: { id: 'p-1', portalRights: { band: 'AGE_13_14', writeOwnRecord: false } },
    });
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('.btn-new-chat')).toBeNull();
    expect(page.querySelector('.btn-start-chat')).toBeNull();
    expect(page.querySelector('[data-testid="minor-action-note"]')).not.toBeNull();
  });

  describe('as staff', () => {
    it('QA D790: lists the colleague picker, never the admin directory or the patient endpoints', () => {
      setUp(['ROLE_DOCTOR']);
      openPicker();
      httpMock.expectNone((r) => r.url === CARE_TEAM || r.url === APPOINTMENTS);
      httpMock.expectNone((r) => r.url === '/users');
      httpMock
        .expectOne((r) => r.url === '/users/chat-recipients')
        .flush([
          { id: SELF, firstName: 'Me', lastName: 'Self', roleName: 'ROLE_DOCTOR' },
          {
            id: 'n1',
            firstName: 'Nina',
            lastName: 'Sawadogo',
            roleName: 'NURSE',
            profileType: 'STAFF',
          },
          { id: 'a1', firstName: 'Ali', lastName: 'Zongo', roleName: 'ROLE_ACCOUNTANT' },
        ]);

      expect(component.availableUsers().map((u) => u.id)).toEqual(['n1']);
      expect(component.availableUsers()[0].name).toBe('Nina Sawadogo');
      component.userSearchTerm.set('sawadogo');
      expect(component.filteredUsers().map((u) => u.id)).toEqual(['n1']);
      expect(component.noRecipientsYet()).toBeFalse();
    });

    it('a dual-role user acting as staff keeps the colleague picker', () => {
      setUp(['ROLE_NURSE', 'ROLE_PATIENT'], 'ROLE_NURSE');
      openPicker();
      httpMock.expectNone((r) => r.url === CARE_TEAM || r.url === APPOINTMENTS);
      httpMock.expectOne((r) => r.url === '/users/chat-recipients').flush([]);
      expect(component.loadingUsers()).toBeFalse();
      expect(component.noRecipientsYet()).toBeFalse();
    });

    it('still reports a colleague-list failure as an error', () => {
      setUp(['ROLE_DOCTOR']);
      openPicker();
      httpMock
        .expectOne((r) => r.url === '/users/chat-recipients')
        .flush({}, { status: 500, statusText: 'Server Error' });

      expect(toast.error).toHaveBeenCalledOnceWith('CHAT.USERS_LOAD_FAILED');
    });

    it('a draft never follows the user to another conversation', () => {
      setUp(['ROLE_DOCTOR']);
      const conv = (id: string) => ({
        conversationUserId: id,
        conversationUserName: id,
        lastMessageContent: '',
        lastMessageTimestamp: '',
        lastMessageRead: true,
        unreadCount: 0,
      });
      component.activeConversation.set(conv('n1'));
      component.messageText = 'Résultats de Mme A';
      component.pendingAttachments.set([{ fileName: 'a.pdf' } as never]);

      component.selectConversation(conv('n1'));
      httpMock.expectOne((r) => r.url.startsWith('/chat/history/')).flush([]);
      httpMock.expectOne((r) => r.url.startsWith('/chat/mark-read/')).flush({});
      expect(component.messageText).toBe('Résultats de Mme A');

      component.selectConversation(conv('n2'));
      httpMock.expectOne((r) => r.url.startsWith('/chat/history/')).flush([]);
      httpMock.expectOne((r) => r.url.startsWith('/chat/mark-read/')).flush({});
      expect(component.messageText).toBe('');
      expect(component.pendingAttachments()).toEqual([]);
    });

    it('QA D877: a refused send shows the server reason, not a generic failure', () => {
      setUp(['ROLE_DOCTOR']);
      component.activeConversation.set({
        conversationUserId: SELF,
        conversationUserName: 'Moi',
        lastMessageContent: '',
        lastMessageTimestamp: '',
        lastMessageRead: true,
        unreadCount: 0,
      });
      component.messageText = 'moi';
      component.sendMessage();

      httpMock
        .expectOne((r) => r.url === '/chat/send')
        .flush(
          { message: 'Vous ne pouvez pas vous envoyer un message à vous-même.' },
          { status: 400, statusText: 'Bad Request' },
        );

      expect(toast.error).toHaveBeenCalledOnceWith(
        'Vous ne pouvez pas vous envoyer un message à vous-même.',
      );
      expect(component.sendingMessage()).toBeFalse();
    });
  });
});

/** QA D983: arriving from a "new message" notification opens that conversation. */
describe('ChatComponent opened from a chat notification (QA D983)', () => {
  it('selects the conversation with the unread message', () => {
    const auth = jasmine.createSpyObj('AuthService', ['getUserId', 'getUserProfile', 'getRoles']);
    auth.getUserId.and.returnValue('user-self');
    auth.getRoles.and.returnValue(['ROLE_PATIENT']);
    TestBed.configureTestingModule({
      imports: [ChatComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['error', 'warning', 'success', 'info']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({ open: 'unread' }) } },
        },
      ],
    });
    const httpMock = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(ChatComponent);
    fixture.detectChanges();
    httpMock
      .expectOne((r) => r.url === '/chat/conversations/user-self')
      .flush([
        {
          conversationUserId: 'dr-read',
          conversationUserName: 'Dr Lu',
          lastMessageContent: 'ok',
          lastMessageTimestamp: '2026-10-27T09:00:00',
          lastMessageRead: true,
          unreadCount: 0,
        },
        {
          conversationUserId: 'dr-new',
          conversationUserName: 'Dr Neuf',
          lastMessageContent: 'Vos résultats sont prêts',
          lastMessageTimestamp: '2026-10-27T08:00:00',
          lastMessageRead: false,
          unreadCount: 1,
        },
      ]);
    expect(fixture.componentInstance.activeConversation()?.conversationUserId).toBe('dr-new');
    httpMock.match(() => true).forEach((req) => req.flush([]));
  });

  it('QA D4086: an inbox item opens the conversation with its sender, read or not', () => {
    const auth = jasmine.createSpyObj('AuthService', ['getUserId', 'getUserProfile', 'getRoles']);
    auth.getUserId.and.returnValue('user-self');
    auth.getRoles.and.returnValue(['ROLE_DOCTOR']);
    TestBed.configureTestingModule({
      imports: [ChatComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['error', 'warning', 'success', 'info']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap({ with: 'nurse-a' }) } },
        },
      ],
    });
    const httpMock = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(ChatComponent);
    fixture.detectChanges();
    httpMock
      .expectOne((r) => r.url === '/chat/conversations/user-self')
      .flush([
        {
          conversationUserId: 'dr-new',
          conversationUserName: 'Dr Neuf',
          lastMessageContent: 'x',
          lastMessageTimestamp: '2026-10-27T09:00:00',
          lastMessageRead: false,
          unreadCount: 1,
        },
        {
          conversationUserId: 'nurse-a',
          conversationUserName: 'Awa',
          lastMessageContent: 'y',
          lastMessageTimestamp: '2026-10-27T08:00:00',
          lastMessageRead: true,
          unreadCount: 0,
        },
      ]);
    expect(fixture.componentInstance.activeConversation()?.conversationUserId).toBe('nurse-a');
    httpMock.match(() => true).forEach((req) => req.flush([]));
  });

  function composeFixture(params: Record<string, string>) {
    const auth = jasmine.createSpyObj('AuthService', ['getUserId', 'getUserProfile', 'getRoles']);
    auth.getUserId.and.returnValue('user-self');
    auth.getRoles.and.returnValue(['ROLE_PATIENT']);
    TestBed.configureTestingModule({
      imports: [ChatComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: auth },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['error', 'warning', 'success', 'info']),
        },
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { queryParamMap: convertToParamMap(params) } },
        },
      ],
    });
    const httpMock = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(ChatComponent);
    fixture.detectChanges();
    httpMock.expectOne((r) => r.url === '/chat/conversations/user-self').flush([]);
    httpMock
      .expectOne((r) => r.url === '/me/patient/care-team')
      .flush({
        data: {
          primaryCareHistory: [],
          visitClinicians: [
            { userId: 'dr-9', displayName: 'Dr Issa Ouédraogo', hospitalName: 'CHU Yalgado' },
          ],
        },
      });
    httpMock.expectOne((r) => r.url === '/me/patient/appointments').flush({ data: [] });
    return { fixture, httpMock };
  }

  it('QA D6408 (r94): « Écrire » opens a conversation only with a clinician of the trusted list, under its name', () => {
    const { fixture, httpMock } = composeFixture({
      with: 'dr-9',
      compose: '1',
      name: 'Somebody Else',
    });
    const active = fixture.componentInstance.activeConversation();
    expect(active?.conversationUserId).toBe('dr-9');
    // The link's own `name` is never used.
    expect(active?.conversationUserName).toBe('Dr Issa Ouédraogo');
    expect(fixture.componentInstance.showNewConversation()).toBe(false);
    httpMock.match(() => true).forEach((req) => req.flush([]));
  });

  it('QA D6408 (r94): an id not in the trusted list opens the picker and no conversation', () => {
    const { fixture, httpMock } = composeFixture({
      with: 'not-my-clinician',
      compose: '1',
      name: 'Dr Faux',
    });
    expect(fixture.componentInstance.activeConversation()).toBeNull();
    expect(fixture.componentInstance.showNewConversation()).toBe(true);
    expect(
      fixture.componentInstance
        .conversations()
        .some((c) => c.conversationUserId === 'not-my-clinician'),
    ).toBe(false);
    httpMock.match(() => true).forEach((req) => req.flush([]));
  });
});
