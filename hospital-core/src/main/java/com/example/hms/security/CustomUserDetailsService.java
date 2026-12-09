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
        return new PasswordLoginUserDetailsService(userRepository, this::detailsFor)
            .loadUserByUsername(identifier);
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
