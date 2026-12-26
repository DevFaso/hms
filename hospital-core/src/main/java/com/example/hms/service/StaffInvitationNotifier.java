package com.example.hms.service;

import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.StaffInvitation;
import com.example.hms.model.User;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffInvitationRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.i18n.NotificationLocalizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * V755: tells an invited person about a new invitation, from a sweep, never on the admin's request thread (the
 * admin's answer must not take longer when an account matched). In the portal always; by e-mail and SMS through
 * the platform's own services, which apply the deployment's recipient allowlists. The message names the inviting
 * hospital and the role only.
 *
 * <p>Each notice is claimed once ({@code notified_at}) in its own transaction before anything is sent, so two
 * instances never send it twice. The in-app notice is written in that same transaction: if it cannot be, the claim is
 * undone and the next sweep tries again. An e-mail or an SMS that fails is logged and not retried: the portal is where
 * the person answers, whatever reached them.
 */
@Slf4j
@Component
public class StaffInvitationNotifier {

    static final String NOTICE_KEY = "staffInvitation.notice";
    /** The in-app notification type of an invitation. */
    static final String NOTIFICATION_TYPE = "STAFF_INVITATION";
    static final int BATCH = 100;
    /** The notices one person gets about one hospital's invitations in {@link #NOTICE_WINDOW_DAYS} days. */
    static final int MAX_NOTICES = 3;
    static final int NOTICE_WINDOW_DAYS = 30;

    private final StaffInvitationRepository invitations;
    private final UserRepository userRepository;
    private final HospitalRepository hospitalRepository;
    private final RoleRepository roleRepository;
    private final NotificationService notificationService;
    private final EmailService emailService;
    private final SmsService smsService;
    private final MessageSource messageSource;
    private final TransactionTemplate tx;

    public StaffInvitationNotifier(StaffInvitationRepository invitations, UserRepository userRepository,
                                   HospitalRepository hospitalRepository, RoleRepository roleRepository,
                                   NotificationService notificationService, EmailService emailService,
                                   SmsService smsService, MessageSource messageSource,
                                   PlatformTransactionManager transactionManager) {
        this.invitations = invitations;
        this.userRepository = userRepository;
        this.hospitalRepository = hospitalRepository;
        this.roleRepository = roleRepository;
        this.notificationService = notificationService;
        this.emailService = emailService;
        this.smsService = smsService;
        this.messageSource = messageSource;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** @return how many notices this run sent (boxed: called from a locked scheduled job) */
    public Integer notifyPending() {
        List<UUID> ids = tx.execute(status ->
            invitations.findIdsAwaitingNotice(LocalDateTime.now(), PageRequest.of(0, BATCH)));
        int sent = 0;
        for (UUID id : ids == null ? List.<UUID>of() : ids) {
            try {
                Notice notice = tx.execute(status -> claim(id));
                if (notice != null) {
                    deliver(notice);
                    sent++;
                }
            } catch (RuntimeException ex) {
                log.warn("[staff-invitation] notice for invitation {} failed: {}", id, ex.getClass().getSimpleName());
            }
        }
        return sent;
    }

    /** What one notice says and where it goes, read in the claiming transaction. */
    record Notice(UUID invitationId, String username, String email, String phone, String hospitalName,
                  String roleKey, String roleFallback) { }

    private Notice claim(UUID id) {
        LocalDateTime now = LocalDateTime.now();
        if (invitations.claimNotice(id, now) != 1) {
            return null;
        }
        StaffInvitation invitation = invitations.findById(id).orElse(null);
        if (invitation == null || invitation.getInviteeUserId() == null || !invitation.isOpenAt(now)) {
            return null;
        }
        User user = userRepository.findById(invitation.getInviteeUserId()).orElse(null);
        if (user == null || !user.isActive() || user.isDeleted()) {
            return null;
        }
        // A few a month from one hospital, then none: the invitation still waits in the person's pages, and its sender is
        // told nothing either way.
        if (invitations.countByInviteeUserIdAndHospitalIdAndNotifiedAtAfter(user.getId(), invitation.getHospitalId(),
                now.minusDays(NOTICE_WINDOW_DAYS)) > MAX_NOTICES) {
            return null;
        }
        String hospitalName = hospitalRepository.findById(invitation.getHospitalId()).map(Hospital::getName)
            .orElse("");
        String roleCode = roleRepository.findById(invitation.getRoleId()).map(Role::getCode).orElse("");
        String bare = roleCode.toUpperCase(Locale.ROOT).startsWith("ROLE_") ? roleCode.substring(5) : roleCode;
        String roleKey = "email.role.label." + bare.toUpperCase(Locale.ROOT);
        Notice notice = new Notice(id, user.getUsername(), user.getEmail(), user.getPhoneNumber(), hospitalName,
            roleKey, humanise(bare));
        notifyInPortal(notice);
        return notice;
    }

    private void notifyInPortal(Notice notice) {
        if (notice.username() == null) {
            return;
        }
        Object role = messageSource.getMessage(notice.roleKey(), null, null, EmailService.DEFAULT_RECIPIENT_LOCALE) != null
            ? NotificationLocalizer.key(notice.roleKey()) : notice.roleFallback();
        notificationService.createNotification(NOTICE_KEY, new Object[]{notice.hospitalName(), role}, notice.username(),
            NOTIFICATION_TYPE, notice.invitationId());
    }

    private void deliver(Notice notice) {
        Locale locale = EmailService.DEFAULT_RECIPIENT_LOCALE;
        String role = messageSource.getMessage(notice.roleKey(), null, notice.roleFallback(), locale);
        if (notice.email() != null && !notice.email().isBlank()) {
            try {
                String subject = messageSource.getMessage("email.staffInvitation.subject", null, locale);
                String body = "<p>" + messageSource.getMessage("email.staffInvitation.body",
                    new Object[]{HtmlUtils.htmlEscape(notice.hospitalName()), HtmlUtils.htmlEscape(role)}, locale)
                    + "</p><p style='color:#888;font-size:12px'>"
                    + messageSource.getMessage("email.common.footer.automated", null, locale) + "</p>";
                emailService.sendHtml(List.of(notice.email()), List.of(), List.of(), subject, body);
            } catch (RuntimeException ex) {
                log.warn("[staff-invitation] e-mail notice for {} failed: {}", notice.invitationId(),
                    ex.getClass().getSimpleName());
            }
        }
        if (notice.phone() != null && !notice.phone().isBlank() && smsService.deliversRealSms()) {
            try {
                String text = messageSource.getMessage("sms.staffInvitation",
                    new Object[]{notice.hospitalName(), role}, locale);
                smsService.send(notice.phone(), text == null ? null : text.strip());
            } catch (RuntimeException ex) {
                log.warn("[staff-invitation] SMS notice for {} failed: {}", notice.invitationId(),
                    ex.getClass().getSimpleName());
            }
        }
    }

    private static String humanise(String bare) {
        StringBuilder out = new StringBuilder();
        for (String word : bare.split("_")) {
            if (word.isEmpty()) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append(word.charAt(0)).append(word.substring(1).toLowerCase(Locale.ROOT));
        }
        return out.toString();
    }
}
