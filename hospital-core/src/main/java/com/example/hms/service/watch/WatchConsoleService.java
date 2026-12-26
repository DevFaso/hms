package com.example.hms.service.watch;

import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchSeverity;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.payload.dto.watch.WatchFindingDTO;
import com.example.hms.payload.dto.watch.WatchOverviewDTO;
import com.example.hms.payload.dto.watch.WatchOverviewDTO.FunctionState;
import com.example.hms.payload.dto.watch.WatchOverviewDTO.State;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.repository.watch.WatchFindingRepository.UseRow;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** What a super admin sees and does: the live state, the workbook, and marking a finding as fixed. */
@Service
@RequiredArgsConstructor
public class WatchConsoleService {

    private static final List<WatchFindingStatus> STANDING =
        List.of(WatchFindingStatus.REPORTED, WatchFindingStatus.CHECKING, WatchFindingStatus.CONFIRMED);
    private static final List<WatchFindingStatus> IN_WORKBOOK =
        List.of(WatchFindingStatus.CONFIRMED, WatchFindingStatus.RESOLVED);
    private static final List<String> COLUMNS = List.of("number", "function", "issue", "route", "responseCode",
        "reference", "occurrences", "checks", "firstSeen", "lastSeen", "status", "pullRequest");
    private static final double[] WIDTHS = {10, 22, 60, 48, 14, 40, 14, 12, 20, 20, 14, 14};

    private final WatchFindingRepository findings;
    private final ObjectProvider<WatchActivityLog> activityLogProvider;
    private final ObjectProvider<WatchDataCheckRunner> dataCheckRunnerProvider;
    private final Clock clock;

    @Transactional(readOnly = true)
    public WatchOverviewDTO overview() {
        WatchActivityLog activityLog = activityLogProvider.getIfAvailable();
        if (activityLog == null) {
            return new WatchOverviewDTO(false, null, List.of(), List.of(), List.of());
        }
        List<WatchFinding> standing = findings.findByStatusInOrderByFirstSeenAtAsc(STANDING);
        Map<WatchFunction, Long> usesToday = usesToday(activityLog);
        List<FunctionState> functions = Arrays.stream(WatchFunction.values())
            .map(function -> {
                long uses = usesToday.getOrDefault(function, 0L);
                return new FunctionState(function.agent(), function, state(function, standing, uses), uses);
            })
            .toList();
        Map<UUID, WatchFindingDTO> shown = new LinkedHashMap<>();
        standing.forEach(finding -> shown.put(finding.getId(), WatchFindingDTO.of(finding)));
        findings.findByLastSeenAtAfterOrderByLastSeenAtDescIdAsc(LocalDateTime.now(clock).minusDays(1))
            .forEach(finding -> shown.putIfAbsent(finding.getId(), WatchFindingDTO.of(finding)));
        return new WatchOverviewDTO(true, activityLog.startedAt(), functions, List.copyOf(shown.values()),
            WatchDataCheckStates.of(dataCheckRunnerProvider.getIfAvailable()));
    }

    /** The day's saved count, with what this instance has not added to it yet; read between two saves, never across one. */
    private Map<WatchFunction, Long> usesToday(WatchActivityLog activityLog) {
        return activityLog.whileUsesStand(() -> usesBetweenSaves(activityLog));
    }

    private Map<WatchFunction, Long> usesBetweenSaves(WatchActivityLog activityLog) {
        LocalDate today = LocalDate.now(clock);
        Map<WatchFunction, Long> uses = new EnumMap<>(WatchFunction.class);
        activityLog.unsavedUses().forEach((use, count) -> {
            if (use.day().equals(today)) {
                uses.merge(use.function(), count.longValue(), Long::sum);
            }
        });
        Map<String, Long> saved = findings.usesOn(today).stream()
            .collect(Collectors.toMap(UseRow::getFunctionCode, UseRow::getUses));
        for (WatchFunction function : WatchFunction.values()) {
            uses.merge(function, saved.getOrDefault(function.name(), 0L), Long::sum);
        }
        return uses;
    }

    /** A confirmed issue outranks one being checked: it is known to be there. */
    private static State state(WatchFunction function, List<WatchFinding> standing, long usesToday) {
        List<WatchFindingStatus> statuses = standing.stream()
            .filter(finding -> finding.getFunction() == function).map(WatchFinding::getStatus).toList();
        if (statuses.contains(WatchFindingStatus.CONFIRMED)) {
            return State.ISSUE;
        }
        if (!statuses.isEmpty()) {
            return State.CHECKING;
        }
        return usesToday > 0 ? State.WORKING : State.NOT_USED;
    }

    /**
     * Marks a confirmed finding as fixed. A failing or slow request that returns opens a new one; a payment or a
     * dispense is reported once only, so its record is corrected before.
     *
     * @param pullRequest the pull request that fixed it, or null
     */
    @Transactional
    public WatchFindingDTO resolve(UUID id, Integer pullRequest) {
        WatchFinding finding = findings.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("watch.finding.notFound"));
        if (finding.getStatus() != WatchFindingStatus.CONFIRMED) {
            throw new BusinessException("watch.finding.notConfirmed");
        }
        finding.setStatus(WatchFindingStatus.RESOLVED);
        finding.setResolvedAt(WatchActivityLog.now(clock));
        finding.setFixedInPullRequest(pullRequest);
        return WatchFindingDTO.of(findings.save(finding));
    }

    /** The confirmed findings as an Excel workbook: one sheet per severity, most serious first, empty ones included. */
    @Transactional(readOnly = true)
    public byte[] workbook(Locale locale) {
        List<WatchFinding> confirmed = findings.findByStatusInOrderByFirstSeenAtAsc(IN_WORKBOOK);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (Workbook workbook = new Workbook(out, "HMS", "1.0")) {
            for (WatchSeverity severity : WatchSeverity.values()) {
                Worksheet sheet = workbook.newWorksheet(MessageUtil.resolve(locale, "watch.severity." + severity.name()));
                writeHeader(sheet, locale);
                int row = 1;
                for (WatchFinding finding : confirmed) {
                    if (finding.getSeverity() == severity) {
                        writeRow(sheet, row++, finding, locale);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static void writeHeader(Worksheet sheet, Locale locale) {
        for (int column = 0; column < COLUMNS.size(); column++) {
            sheet.value(0, column, MessageUtil.resolve(locale, "watch.column." + COLUMNS.get(column)));
            sheet.width(column, WIDTHS[column]);
        }
        sheet.range(0, 0, 0, COLUMNS.size() - 1).style().bold().fillColor("CCEBE4").set();
        sheet.freezePane(0, 1);
    }

    private static void writeRow(Worksheet sheet, int row, WatchFinding finding, Locale locale) {
        sheet.value(row, 0, "F-%03d".formatted(finding.getFindingNumber()));
        sheet.value(row, 1, MessageUtil.resolve(locale, "watch.function." + finding.getFunction().name()));
        sheet.value(row, 2, MessageUtil.resolve(locale, "watch.rule." + finding.getRule().name()));
        sheet.value(row, 3, finding.getRoute() == null ? "" : finding.getHttpMethod() + " " + finding.getRoute());
        if (finding.getResponseCode() != null) {
            sheet.value(row, 4, finding.getResponseCode());
        }
        sheet.value(row, 5, finding.getReferenceId() == null ? "" : finding.getReferenceId().toString());
        sheet.value(row, 6, finding.getOccurrences());
        sheet.value(row, 7, finding.getChecks());
        sheet.value(row, 8, finding.getFirstSeenAt());
        sheet.value(row, 9, finding.getLastSeenAt());
        sheet.range(row, 8, row, 9).style().format("yyyy-mm-dd hh:mm").set();
        sheet.value(row, 10, MessageUtil.resolve(locale, "watch.status." + finding.getStatus().name()));
        if (finding.getFixedInPullRequest() != null) {
            sheet.value(row, 11, finding.getFixedInPullRequest());
        }
    }
}
