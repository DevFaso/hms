package com.example.hms.service;

import com.example.hms.payload.dto.AdminSignupRequest;
import com.example.hms.payload.dto.BootstrapSignupRequest;
import com.example.hms.payload.dto.BootstrapSignupResponse;
import com.example.hms.payload.dto.UpdateUserRequestDTO;
import com.example.hms.payload.dto.UserRequestDTO;
import com.example.hms.payload.dto.UserResponseDTO;
import com.example.hms.payload.dto.UserSummaryDTO;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;

import java.util.UUID;

public interface UserService {
    UserResponseDTO createUser(UserRequestDTO userRequestDTO);

    UserResponseDTO getUserById(UUID id);

    UserResponseDTO updateUser(UUID id, UpdateUserRequestDTO dto);

    void deleteUser(UUID id);

    void restoreUser(UUID id);

    /**
     * @param includeDeleted also return soft-deleted rows
     * @param onlyDeleted    return ONLY soft-deleted rows — the ghost
     *                       worklist, so the Deleted view pages server-side
     *                       instead of filtering one mixed page client-side.
     *                       Both flags are gated by the controller.
     */
    Page<UserSummaryDTO> getAllUsers(int page, int size, boolean includeDeleted,
                                     boolean onlyDeleted);

    Page<UserSummaryDTO> searchUsers(String name, String role, String email, int page, int size,
                                     boolean includeDeleted, boolean onlyDeleted);

    /**
     * QA D3058 (r68): the directory narrowed to ONE hospital (the onboarding
     * checklist opens /users?hospitalId=). Never wider than the caller's own
     * directory: a scoped caller gets the hospital only if it is in its scope,
     * otherwise an empty page. Live accounts only.
     */
    Page<UserSummaryDTO> getUsersAtHospital(java.util.UUID hospitalId, int page, int size);

    /**
     * QA D6302 (r94): the directory narrowed to one status, ACTIVE or INACTIVE
     * ({@code UserRepository.DIRECTORY_STATUS}), in the query: the page, its total and its pager are the filtered
     * set. Any other value (null, ALL) is the unfiltered list.
     */
    Page<UserSummaryDTO> getAllUsers(int page, int size, boolean includeDeleted, boolean onlyDeleted,
                                     String status);

    /** {@link #searchUsers} narrowed to one status (QA D6302). */
    @SuppressWarnings("java:S107")
    Page<UserSummaryDTO> searchUsers(String name, String role, String email, int page, int size,
                                     boolean includeDeleted, boolean onlyDeleted, String status);

    /** {@link #getUsersAtHospital} narrowed to one status (QA D6302). */
    Page<UserSummaryDTO> getUsersAtHospital(java.util.UUID hospitalId, int page, int size, String status);

    /**
     * QA D790: the chat's colleague picker. Active, live staff accounts at the
     * caller's hospitals (every one for a super-admin), id, name and role only.
     * Refused (403) for a caller with no active non-patient assignment.
     */
    java.util.List<com.example.hms.payload.dto.ChatRecipientDTO> listChatRecipients(int size);

    boolean verifyEmail(String email, String token);


    /** As {@link #verifyEmail}, by the token alone (the mailed link carries no address). */

    boolean verifyEmailByToken(String token);

    // ✅ Admin/staff/hospital-specific registration
    UserResponseDTO createUserWithRolesAndHospital(@Valid AdminSignupRequest adminSignupRequest);

    /**
     * QA D1592: the PATIENT account of a baby a recorded delivery registers, at
     * the delivering hospital only. Not a registration entry point: only
     * NewbornRegistrationService calls it (NewbornRegistrationGuardTest).
     */
    UserResponseDTO createNewbornPatientAccount(AdminSignupRequest request, java.util.UUID deliveringHospitalId);

    // ✅ Bootstrap first user (Super Admin) when system has no users
    BootstrapSignupResponse bootstrapFirstUser(BootstrapSignupRequest request);

    // Profile image management
    UUID getUserIdByUsername(String username);

    void updateProfileImage(UUID userId, String imageUrl);

    /**
     * Change a user's own password (self-service).
     * Clears {@code forcePasswordChange} and all rotation-related timestamps.
     *
     * @param userId      the user whose password is being changed
     * @param newPassword the new plaintext password (must be ≥ 8 chars, already validated by caller)
     */
    void changeOwnPassword(UUID userId, String newPassword);

    /**
     * Change a user's own username (self-service, typically on first login).
     * Clears {@code forceUsernameChange}.
     *
     * @param userId      the user whose username is being changed
     * @param newUsername  the desired new username (must be unique, already validated by caller)
     */
    void changeOwnUsername(UUID userId, String newUsername);

    /**
     * The forced first sign-in, in one transaction: the new username (when
     * given) and the new password (when given) are applied together, and each
     * forced-change flag clears only with its own change. Either both land or
     * neither does, so a rename can no longer end the session before the
     * password is changed (D17). The caller has already verified the current
     * password and validated both values.
     */
    void completeAccountSetup(UUID userId, String newUsername, String newPassword);
}
