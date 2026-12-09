package com.example.hms.security;

import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/**
 * Password-only Spring callback. DaoAuthenticationProvider hides missing-user exceptions and
 * performs its dummy password comparison; JWT subjects use the canonical loader instead.
 */
@Slf4j
@RequiredArgsConstructor
final class PasswordLoginUserDetailsService implements UserDetailsService {
    private final UserRepository userRepository;
    private final Function<User, HospitalUserDetails> detailsFactory;

    @Override
    public HospitalUserDetails loadUserByUsername(String identifier) {
        var named = userRepository.findByUsernameIgnoreCase(identifier);
        boolean alias = named.isEmpty();
        User user = named.orElseGet(() -> {
            var matches = LoginIdentifiers.candidates(userRepository, identifier);
            if (matches.size() != 1) {
                log.debug("Sign-in refused: identifier has {} active matches", matches.size());
                throw new UsernameNotFoundException("User not found.");
            }
            return matches.getFirst();
        });
        HospitalUserDetails details = detailsFactory.apply(user);
        boolean staff = details.getAuthorities().stream().anyMatch(a -> a.getAuthority().startsWith("ROLE_")
            && !EffectiveRoles.ROLE_PATIENT.equalsIgnoreCase(a.getAuthority()));
        boolean patientAllowed = LoginIdentifiers.email(identifier) != null
            ? user.isLoginByEmail() && LoginIdentifiers.emailVerified(user)
            : user.isLoginByPhone() && LoginIdentifiers.phoneVerified(user);
        if (alias && !staff && !patientAllowed) {
            // DaoAuthenticationProvider performs its dummy password comparison for this branch too.
            throw new UsernameNotFoundException("User not found.");
        }
        return details;
    }
}
