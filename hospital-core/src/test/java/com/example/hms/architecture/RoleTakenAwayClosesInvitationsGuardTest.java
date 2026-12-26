package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1842: an invitation still open gave back a role an administrator had taken away after sending it. Every
 * method of the assignment service that retires, deletes or edits a row withdraws the invitations open to its role.
 */
class RoleTakenAwayClosesInvitationsGuardTest {

    private static final Path SERVICE =
        Path.of("src/main/java/com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java");
    private static final Pattern TAKES_AWAY = Pattern.compile(
        "(?<!boolean )\\bretire\\(|::retire\\b|assignmentRepository\\.delete\\w*\\(|mapper\\.updateEntity\\(");

    @Test
    void everyMethodThatTakesARoleAwayClosesItsInvitations() throws Exception {
        String source = SourceScan.stripComments(Files.readString(SERVICE));
        List<String> taking = java.util.Arrays.stream(source.split("(?m)^    }$"))
            .filter(method -> TAKES_AWAY.matcher(method).find())
            .toList();

        assertThat(taking).as("the scan finds the methods").hasSizeGreaterThanOrEqualTo(7);
        assertThat(taking).as("a method that takes a role away calls withdrawInvitationsTo first")
            .allSatisfy(method -> assertThat(method).contains("withdrawInvitationsTo("));
    }
}
