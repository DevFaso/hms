package com.example.hms.security;

import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class CustomUserDetailsService implements HospitalUserDetailsService {

    private final UserRepository userRepository;
    private final UserRoleHospitalAssignmentRepository userRoleHospitalAssignmentRepository;

    /** A token subject is a canonical username; contacts never resolve a token's principal. */
    @Override
    @Transactional
    public HospitalUserDetails loadUserByUsername(String username) {
        User user = userRepository.findByUsernameIgnoreCase(username)
            .orElseThrow(() -> new UsernameNotFoundException("User not found."));
        return detailsFor(user);
    }

    @Override
    @Transactional
    public HospitalUserDetails loadForPasswordLogin(String identifier) {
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
        HospitalUserDetails details = detailsFor(user);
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

    private HospitalUserDetails detailsFor(User user) {
        var assignments = userRoleHospitalAssignmentRepository.findByUser(user);
        Set<SimpleGrantedAuthority> authorities = EffectiveRoles.codes(user, assignments).stream()
            .map(SimpleGrantedAuthority::new)
            .collect(Collectors.toSet());
        log.debug("Granted {} authorities (active={})", authorities.size(), user.isActive());
        return new CustomUserDetails(user, authorities);
    }
}
