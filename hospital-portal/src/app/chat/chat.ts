import { PortalWriteDirective } from '../patient-portal/portal-write.directive';
import { textMatches } from '../shared/person-search';
import {
  Component,
  ElementRef,
  Injector,
  afterNextRender,
  inject,
  OnDestroy,
  OnInit,
  signal,
  computed,
  ChangeDetectionStrategy,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import {
  ChatService,
  ChatConversation,
  ChatMessage,
  ChatSendRequest,
  ChatAttachment,
} from '../services/chat.service';
import { ChatRecipient, UserService } from '../services/user.service';
import { MessageableClinician, PatientPortalService } from '../services/patient-portal.service';
import { AuthService } from '../auth/auth.service';
import { ActivatedRoute } from '@angular/router';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { Observable, catchError, forkJoin, of } from 'rxjs';

import { currentLocale } from '../shared/i18n/app-locale';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { serverInstant } from '../shared/date-utils';
import { refusalReason } from '../shared/refusal-reason';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { captureOpener, restoreFocus } from '../shared/a11y/focus-return';
import { FocusOnRenderDirective } from '../shared/a11y/focus-on-render.directive';
import { inHospitalZone } from '../shared/hospital-clock';
/** Maps each role to the set of roles it is allowed to message. */
const ALLOWED_MESSAGE_TARGETS: Record<string, Set<string>> = {
  ROLE_SUPER_ADMIN: new Set([
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_LAB_SCIENTIST',
    'ROLE_STAFF',
    'ROLE_PATIENT',
  ]),
  ROLE_HOSPITAL_ADMIN: new Set([
    'ROLE_SUPER_ADMIN',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_LAB_SCIENTIST',
    'ROLE_STAFF',
    'ROLE_PATIENT',
  ]),
  ROLE_DOCTOR: new Set([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_LAB_SCIENTIST',
    'ROLE_STAFF',
    'ROLE_PATIENT',
  ]),
  ROLE_NURSE: new Set([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_LAB_SCIENTIST',
    'ROLE_STAFF',
    'ROLE_PATIENT',
  ]),
  ROLE_MIDWIFE: new Set([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_LAB_SCIENTIST',
    'ROLE_STAFF',
    'ROLE_PATIENT',
  ]),
  ROLE_RECEPTIONIST: new Set([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_LAB_SCIENTIST',
    'ROLE_STAFF',
  ]),
  ROLE_LAB_SCIENTIST: new Set([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_LAB_SCIENTIST',
    'ROLE_STAFF',
  ]),
  ROLE_STAFF: new Set([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_LAB_SCIENTIST',
    'ROLE_STAFF',
  ]),
  ROLE_PATIENT: new Set(['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE']),
};

/** One row of the new-conversation picker, whichever list it came from. */
export interface ChatTarget {
  /** User id — the chat send API's `recipientId`. */
  id: string;
  name: string;
  /** Staff directory rows carry a role; a patient's clinicians do not. */
  roleName?: string;
  /**
   * Staff directory rows without a role fall back to the raw account type, as
   * before (a pinned raw-enum render); kept apart from `subtitle` so the
   * raw-enum gate still sees it.
   */
  profileType?: string;
  /** A patient's clinicians: the hospital they were seen at. Free text, not an enum. */
  subtitle?: string;
  /** Values the picker's search box matches against. */
  searchFields: (string | null | undefined)[];
}

function staffTarget(u: ChatRecipient): ChatTarget {
  return {
    id: u.id,
    name: `${u.firstName ?? ''} ${u.lastName ?? ''}`.trim(),
    roleName: u.roleName || undefined,
    profileType: u.profileType ?? undefined,
    searchFields: [u.firstName, u.lastName],
  };
}

function clinicianTarget(c: MessageableClinician): ChatTarget {
  return {
    id: c.userId,
    name: c.name,
    subtitle: c.hospitalName ?? undefined,
    searchFields: [c.name, c.hospitalName],
  };
}

@Component({
  selector: 'app-chat',
  standalone: true,
  imports: [
    PortalWriteDirective,
    SubmitGuardDirective,
    FormsModule,
    TranslateModule,
    RoleLabelPipe,
    FocusOnRenderDirective,
  ],
  templateUrl: './chat.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './chat.scss',
})
export class ChatComponent implements OnInit, OnDestroy {
  private readonly chatService = inject(ChatService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);
  private readonly userService = inject(UserService);
  private readonly patientPortal = inject(PatientPortalService);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  /** QA D983: a chat notification opens here with ?open=unread. */
  private readonly route = inject(ActivatedRoute, { optional: true });

  conversations = signal<ChatConversation[]>([]);
  messages = signal<ChatMessage[]>([]);
  loading = signal(true);
  error = signal<string | null>(null);

  activeConversation = signal<ChatConversation | null>(null);
  readonly mobileListVisible = signal(true);
  private newConversationFromList = true;
  messageText = '';
  sendingMessage = signal(false);

  /** Attachments queued by the user for the next chat send. */
  pendingAttachments = signal<ChatAttachment[]>([]);
  uploadingPhoto = signal(false);
  recordingAudio = signal(false);
  uploadingAudio = signal(false);
  recordingElapsed = signal(0);
  attachmentError = signal<string | null>(null);

  private mediaRecorder: MediaRecorder | null = null;
  private recordedChunks: Blob[] = [];
  private recordingStartedAt = 0;

  /* Attachment bytes stream through the authenticated, participant-checked
     download endpoint (the permitAll /uploads/** hole is closed), and a
     bare <img src>/<audio src> carries no bearer token — so each
     attachment is fetched as a blob and rendered via an object URL. */
  attachmentUrls = signal<Record<string, string>>({});
  private readonly fetchingAttachmentIds = new Set<string>();

  attachmentUrl(att: ChatAttachment): string | null {
    return att.id ? (this.attachmentUrls()[att.id] ?? null) : null;
  }

  private hydrateAttachments(msgs: ChatMessage[]): void {
    for (const msg of msgs) {
      for (const att of msg.attachments ?? []) {
        const id = att.id;
        if (!id || this.attachmentUrls()[id] || this.fetchingAttachmentIds.has(id)) continue;
        this.fetchingAttachmentIds.add(id);
        this.chatService.getAttachmentBlob(id).subscribe({
          next: (blob) => {
            this.fetchingAttachmentIds.delete(id);
            this.attachmentUrls.update((m) => ({ ...m, [id]: URL.createObjectURL(blob) }));
          },
          error: () => this.fetchingAttachmentIds.delete(id),
          // Cancelled (session-document.interceptor.ts): no value; the next render may ask again.
          complete: () => this.fetchingAttachmentIds.delete(id),
        });
      }
    }
  }

  ngOnDestroy(): void {
    for (const url of Object.values(this.attachmentUrls())) {
      URL.revokeObjectURL(url);
    }
  }
  private recordingTimerId: ReturnType<typeof setInterval> | null = null;

  /** Browser's recorded MIME type for the active session (decided at start). */
  private recordedMimeType = '';

  currentUserId = '';

  /* ── New Conversation panel ── */
  showNewConversation = signal(false);
  userSearchTerm = signal('');
  availableUsers = signal<ChatTarget[]>([]);
  loadingUsers = signal(false);
  /**
   * A patient's picker loaded cleanly and holds nobody: they have no care
   * team and no appointment yet, which is not an error.
   */
  noRecipientsYet = signal(false);

  /* ── Sidebar search ── */
  convSearchTerm = signal('');

  filteredConversations = computed(() => {
    const term = this.convSearchTerm().toLowerCase().trim();
    const all = this.conversations();
    if (!term) return all;
    return all.filter(
      (c) =>
        textMatches(c.conversationUserName, term) ||
        c.lastMessageContent?.toLowerCase().includes(term),
    );
  });

  ngOnInit(): void {
    this.currentUserId = this.auth.getUserId() ?? this.auth.getUserProfile()?.id ?? '';

    if (this.currentUserId) {
      this.loadConversations();
    } else {
      this.loading.set(false);
      this.error.set(this.translate.instant('CHAT.NO_USER_IDENTITY'));
    }
  }

  loadConversations(): void {
    this.loading.set(true);
    this.error.set(null);
    this.chatService.getConversations(this.currentUserId).subscribe({
      next: (list) => {
        this.conversations.set(list ?? []);
        this.loading.set(false);
        this.openFromNotification(list ?? []);
      },
      error: (err) => {
        this.loading.set(false);
        const status = err?.status;
        if (status === 403) {
          this.error.set(this.translate.instant('CHAT.ACCESS_DENIED'));
        } else {
          this.error.set(this.translate.instant('CHAT.CONVERSATIONS_LOAD_FAILED'));
        }
      },
    });
  }

  /**
   * QA D983: arriving from a "new message" notification opens the
   * conversation that has the unread message (the most recent one first),
   * instead of the bare list.
   */
  private openFromNotification(list: ChatConversation[]): void {
    if (this.activeConversation()) return;
    // QA D4086: an inbox item opens the conversation with its sender.
    const withUser = this.route?.snapshot?.queryParamMap?.get('with');
    if (withUser) {
      const conversation = list.find((c) => c.conversationUserId === withUser);
      if (conversation) {
        this.selectConversation(conversation);
        return;
      }
      // QA D6408 (r94): « Écrire » on the care team asks for a new conversation with that clinician. Nothing of
      // the link is trusted but the id: the picker loads the caller's own recipient list (the care team and the
      // clinicians of their visits and appointments) and the conversation opens only when the id is in it, under
      // the name that list gives. An id not in it leaves the picker open.
      // An inbox link (no `compose`) keeps its old behaviour below.
      if (this.route?.snapshot?.queryParamMap?.get('compose') === '1') {
        this.pendingRecipientId = withUser;
        this.openNewConversation();
        return;
      }
    }
    if (this.route?.snapshot?.queryParamMap?.get('open') !== 'unread') {
      return;
    }
    const unread = list.find((c) => (c.unreadCount ?? 0) > 0);
    if (unread) this.selectConversation(unread);
  }

  showConversationList(): void {
    this.mobileListVisible.set(true);
    this.focusVisibleChatControl('.conv-item.active');
  }

  private focusVisibleChatControl(selector: string): void {
    afterNextRender(
      () => {
        const host = this.host.nativeElement;
        const target =
          host.querySelector<HTMLElement>(selector) ??
          host.querySelector<HTMLElement>('.conv-sidebar');
        if (target?.getClientRects().length) target.focus();
      },
      { injector: this.injector },
    );
  }

  selectConversation(conv: ChatConversation): void {
    // A draft belongs to the conversation it was typed in: switching to another person must never
    // carry the text or the attachments over, or they would go to the wrong recipient.
    if (this.activeConversation()?.conversationUserId !== conv.conversationUserId) {
      this.messageText = '';
      this.pendingAttachments.set([]);
      this.attachmentError.set(null);
    }
    this.mobileListVisible.set(false);
    this.focusVisibleChatControl('.mobile-conv-back');
    this.activeConversation.set(conv);
    this.showNewConversation.set(false);
    this.messages.set([]);
    this.chatService.getHistory(this.currentUserId, conv.conversationUserId).subscribe({
      next: (msgs) => {
        this.messages.set(msgs ?? []);
        this.hydrateAttachments(msgs ?? []);
        this.chatService
          .markRead(conv.conversationUserId, this.currentUserId)
          .subscribe({ error: (_e) => _e });
        // Update unread count in sidebar
        this.conversations.update((list) =>
          list.map((c) =>
            c.conversationUserId === conv.conversationUserId ? { ...c, unreadCount: 0 } : c,
          ),
        );
      },
    });
  }

  sendMessage(): void {
    const conv = this.activeConversation();
    const attachments = this.pendingAttachments();
    if (!conv) return;
    if (!this.messageText.trim() && attachments.length === 0) return;

    this.sendingMessage.set(true);
    // Backend derives sender from SecurityContext; the senderId field on
    // the request DTO has been deprecated since v1.0 and is removed in
    // chore/remove-deprecated-2025.
    const req: ChatSendRequest = {
      recipientId: conv.conversationUserId,
      content: this.messageText.trim(),
      attachments: attachments.length > 0 ? attachments : undefined,
    };

    this.chatService.sendMessage(req).subscribe({
      next: (msg) => {
        this.messages.update((list) => [...list, msg]);
        this.hydrateAttachments([msg]);
        this.messageText = '';
        this.pendingAttachments.set([]);
        this.attachmentError.set(null);
        this.sendingMessage.set(false);
        // Update the conversation preview in sidebar
        this.conversations.update((list) =>
          list.map((c) =>
            c.conversationUserId === conv.conversationUserId
              ? { ...c, lastMessageContent: msg.content, lastMessageTimestamp: msg.timestamp }
              : c,
          ),
        );
      },
      error: (err) => {
        // QA D877: the server's reason (a message to oneself, an empty
        // message), now in the sender's language, rather than a generic failure.
        this.toast.error(refusalReason(err) ?? this.translate.instant('CHAT.SEND_FAILED'));
        this.sendingMessage.set(false);
      },
    });
  }

  /* ── Telehealth low-bandwidth attachments ── */

  /** Maximum attachments per message — mirrors the backend cap. */
  static readonly MAX_ATTACHMENTS_PER_MESSAGE = 4;
  /** Voice memo cap (mirrors backend audio duration constraint). */
  static readonly MAX_VOICE_MEMO_SECONDS = 90;

  /** Template-accessible alias for {@link MAX_VOICE_MEMO_SECONDS}. */
  readonly maxVoiceMemoSeconds = ChatComponent.MAX_VOICE_MEMO_SECONDS;

  onPhotoSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    if (this.pendingAttachments().length >= ChatComponent.MAX_ATTACHMENTS_PER_MESSAGE) {
      this.attachmentError.set(this.translate.instant('CHAT.ATTACHMENT_LIMIT_REACHED'));
      return;
    }
    if (file.size > 10 * 1024 * 1024) {
      this.attachmentError.set(this.translate.instant('CHAT.PHOTO_TOO_LARGE'));
      return;
    }
    this.uploadingPhoto.set(true);
    this.attachmentError.set(null);
    this.chatService.uploadChatAttachment(file, 'PHOTO', file.name).subscribe({
      next: (att) => {
        this.pendingAttachments.update((list) => [...list, att]);
        this.uploadingPhoto.set(false);
      },
      error: (err) => {
        this.uploadingPhoto.set(false);
        const detail = err?.error?.message ?? this.translate.instant('CHAT.PHOTO_UPLOAD_FAILED');
        this.attachmentError.set(detail);
      },
    });
  }

  removePendingAttachment(index: number): void {
    this.pendingAttachments.update((list) => list.filter((_, i) => i !== index));
  }

  async toggleVoiceMemo(): Promise<void> {
    if (this.recordingAudio()) {
      this.stopVoiceMemo();
      return;
    }
    if (this.pendingAttachments().length >= ChatComponent.MAX_ATTACHMENTS_PER_MESSAGE) {
      this.attachmentError.set(this.translate.instant('CHAT.ATTACHMENT_LIMIT_REACHED'));
      return;
    }
    if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
      this.attachmentError.set(this.translate.instant('CHAT.VOICE_MEMO_NOT_SUPPORTED'));
      return;
    }
    try {
      this.attachmentError.set(null);
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      this.recordedMimeType = this.pickRecorderMimeType();
      this.mediaRecorder = new MediaRecorder(
        stream,
        this.recordedMimeType ? { mimeType: this.recordedMimeType } : undefined,
      );
      this.recordedChunks.length = 0;
      this.recordingStartedAt = Date.now();
      this.recordingElapsed.set(0);
      this.mediaRecorder.ondataavailable = (e) => {
        if (e.data && e.data.size > 0) this.recordedChunks.push(e.data);
      };
      this.mediaRecorder.onstop = () => {
        stream.getTracks().forEach((t) => t.stop());
        this.finalizeVoiceMemo();
      };
      this.mediaRecorder.start();
      this.recordingAudio.set(true);
      this.recordingTimerId = setInterval(() => {
        const seconds = Math.floor((Date.now() - this.recordingStartedAt) / 1000);
        this.recordingElapsed.set(seconds);
        if (seconds >= ChatComponent.MAX_VOICE_MEMO_SECONDS) {
          this.stopVoiceMemo();
        }
      }, 250);
    } catch {
      this.recordingAudio.set(false);
      this.attachmentError.set(this.translate.instant('CHAT.MICROPHONE_DENIED'));
    }
  }

  stopVoiceMemo(): void {
    if (this.recordingTimerId) {
      clearInterval(this.recordingTimerId);
      this.recordingTimerId = null;
    }
    if (this.mediaRecorder && this.mediaRecorder.state !== 'inactive') {
      this.mediaRecorder.stop();
    }
    this.recordingAudio.set(false);
  }

  private pickRecorderMimeType(): string {
    const candidates = [
      'audio/webm;codecs=opus',
      'audio/webm',
      'audio/ogg;codecs=opus',
      'audio/ogg',
      'audio/mp4',
    ];
    for (const c of candidates) {
      if (typeof MediaRecorder !== 'undefined' && MediaRecorder.isTypeSupported(c)) return c;
    }
    return '';
  }

  private finalizeVoiceMemo(): void {
    const mimeType = this.recordedMimeType || 'audio/webm';
    const durationSeconds = Math.max(
      1,
      Math.min(
        ChatComponent.MAX_VOICE_MEMO_SECONDS,
        Math.round((Date.now() - this.recordingStartedAt) / 1000),
      ),
    );
    const blob = new Blob(this.recordedChunks, { type: mimeType });
    if (blob.size === 0) {
      this.attachmentError.set(this.translate.instant('CHAT.VOICE_MEMO_EMPTY'));
      return;
    }
    const ext = mimeType.includes('ogg') ? 'ogg' : mimeType.includes('mp4') ? 'm4a' : 'webm';
    const fileName = `voice_memo_${Date.now()}.${ext}`;
    this.uploadingAudio.set(true);
    this.chatService.uploadChatAttachment(blob, 'AUDIO', fileName, durationSeconds).subscribe({
      next: (att) => {
        this.pendingAttachments.update((list) => [...list, att]);
        this.uploadingAudio.set(false);
      },
      error: (err) => {
        this.uploadingAudio.set(false);
        const detail =
          err?.error?.message ?? this.translate.instant('CHAT.VOICE_MEMO_UPLOAD_FAILED');
        this.attachmentError.set(detail);
      },
    });
  }

  formatRecordingTime(seconds: number): string {
    const m = Math.floor(seconds / 60)
      .toString()
      .padStart(1, '0');
    const s = Math.floor(seconds % 60)
      .toString()
      .padStart(2, '0');
    return `${m}:${s}`;
  }

  /* ── New Conversation actions ── */
  /** QA D1230: the control that opened the panel, given the keyboard back on close. */
  private newConversationOpener: HTMLElement | null = null;

  openNewConversation(): void {
    this.newConversationFromList = this.mobileListVisible();
    this.mobileListVisible.set(false);
    this.newConversationOpener = captureOpener();
    this.showNewConversation.set(true);
    this.userSearchTerm.set('');
    this.availableUsers.set([]);
    this.loadUsers();
  }

  /**
   * QA D1230 (round 24): Fermer and Escape close the panel and give the
   * keyboard back to "Nouvelle conversation" (Escape did nothing and focus
   * was left on the message area).
   */
  closeNewConversation(): void {
    this.mobileListVisible.set(this.newConversationFromList);
    this.showNewConversation.set(false);
    const opener = this.newConversationOpener;
    this.newConversationOpener = null;
    setTimeout(() => restoreFocus(opener), 0);
  }

  /** QA D6408: the recipient a deep link asked for, opened once the trusted recipient list holds it. */
  private pendingRecipientId: string | null = null;

  /** Opens the conversation a deep link asked for, if the caller's own recipient list holds that id. */
  private openPendingRecipient(): void {
    const id = this.pendingRecipientId;
    this.pendingRecipientId = null;
    if (!id) return;
    const target = this.availableUsers().find((u) => u.id === id);
    if (target) this.startConversationWith(target);
  }

  loadUsers(): void {
    this.loadingUsers.set(true);
    this.noRecipientsYet.set(false);
    if (this.isPatientCaller()) {
      this.loadPatientRecipients();
      return;
    }
    // QA D790: the colleague list, not the administrators' directory.
    this.userService.chatRecipients().subscribe({
      next: (recipients) => {
        // Filter out current user and already-conversing users
        const existingIds = new Set(this.conversations().map((c) => c.conversationUserId));

        // Determine which roles the current user may message
        const myRoles = this.auth.getRoles();
        const allowedTargets = new Set<string>();
        for (const role of myRoles) {
          const targets = ALLOWED_MESSAGE_TARGETS[role];
          if (targets) {
            targets.forEach((t) => allowedTargets.add(t));
          }
        }

        const filtered = (recipients ?? []).filter((u) => {
          if (u.id === this.currentUserId || existingIds.has(u.id)) return false;
          // Normalise the user's roleName for comparison (may or may not have ROLE_ prefix)
          const userRole = u.roleName?.startsWith('ROLE_') ? u.roleName : 'ROLE_' + u.roleName;
          return allowedTargets.has(userRole);
        });
        this.availableUsers.set(filtered.map(staffTarget));
        this.loadingUsers.set(false);
        this.openPendingRecipient();
      },
      error: () => {
        this.toast.error(this.translate.instant('CHAT.USERS_LOAD_FAILED'));
        this.loadingUsers.set(false);
        this.pendingRecipientId = null;
      },
    });
  }

  /**
   * `GET /users` is the staff directory and answers 403 to a patient (#776),
   * so a patient cannot pick from it. Acting as a patient — the role picked at
   * sign-in, or the only role held — means the patient picker.
   */
  /** QA D257: a patient writes to their care team, not to "colleagues". */
  get subtitleKey(): string {
    return this.isPatientCaller() ? 'CHAT.SUBTITLE_PATIENT' : 'CHAT.SUBTITLE';
  }

  private isPatientCaller(): boolean {
    if (this.roleContext.activeRole === 'ROLE_PATIENT') return true;
    const roles = this.auth.getRoles();
    return roles.length > 0 && roles.every((r) => r === 'ROLE_PATIENT');
  }

  /**
   * A patient writes to their care team and to the clinicians of their
   * appointments — the list the native apps offer. The two sources load
   * independently: one failing still shows the other, with a warning that
   * the list may be incomplete.
   */
  private loadPatientRecipients(): void {
    let failures = 0;
    const tolerant = (source: Observable<MessageableClinician[]>) =>
      source.pipe(
        catchError(() => {
          failures++;
          return of<MessageableClinician[]>([]);
        }),
      );
    forkJoin([
      tolerant(this.patientPortal.getMyCareTeamClinicians()),
      tolerant(this.patientPortal.getMyAppointmentClinicians()),
    ]).subscribe(([careTeam, appointments]) => {
      const seen = new Set<string>([this.currentUserId]);
      const targets = [...careTeam, ...appointments]
        .filter((c) => {
          if (seen.has(c.userId)) return false;
          seen.add(c.userId);
          return true;
        })
        .map(clinicianTarget);
      this.availableUsers.set(targets);
      this.loadingUsers.set(false);
      this.openPendingRecipient();
      if (failures === 2) {
        this.toast.error(this.translate.instant('CHAT.RECIPIENTS_LOAD_FAILED'));
      } else if (failures === 1) {
        this.toast.warning(this.translate.instant('CHAT.RECIPIENTS_PARTIAL_LOAD'));
      } else if (targets.length === 0) {
        this.noRecipientsYet.set(true);
      }
    });
  }

  filteredUsers(): ChatTarget[] {
    const term = this.userSearchTerm().toLowerCase().trim();
    const users = this.availableUsers();
    if (!term) return users;
    return users.filter((u) => u.searchFields.some((f) => f?.toLowerCase().includes(term)));
  }

  startConversationWith(user: ChatTarget): void {
    // Create a synthetic conversation and select it
    const conv: ChatConversation = {
      conversationUserId: user.id,
      conversationUserName: user.name,
      lastMessageContent: '',
      lastMessageTimestamp: '',
      lastMessageRead: true,
      unreadCount: 0,
    };
    // Add to conversations if not already there
    const exists = this.conversations().find((c) => c.conversationUserId === user.id);
    if (!exists) {
      this.conversations.update((list) => [conv, ...list]);
    }
    this.selectConversation(conv);
  }

  /* ── Message header actions ── */
  refreshMessages(): void {
    const conv = this.activeConversation();
    if (!conv) return;
    this.chatService.getHistory(this.currentUserId, conv.conversationUserId).subscribe({
      next: (msgs) => {
        this.messages.set(msgs ?? []);
        this.hydrateAttachments(msgs ?? []);
        this.toast.success(this.translate.instant('CHAT.MESSAGES_REFRESHED'));
      },
    });
  }

  /* ── Helpers ── */
  getInitials(name: string): string {
    if (!name) return '?';
    const parts = name.split(' ');
    return parts
      .map((p) => p.charAt(0))
      .join('')
      .toUpperCase()
      .substring(0, 2);
  }

  isOwnMessage(msg: ChatMessage): boolean {
    return msg.senderId === this.currentUserId;
  }

  formatTime(timestamp: string): string {
    if (!timestamp) return '';
    const d = serverInstant(timestamp);
    return d.toLocaleTimeString(
      currentLocale(),
      inHospitalZone({ hour: '2-digit', minute: '2-digit' }),
    );
  }
}
