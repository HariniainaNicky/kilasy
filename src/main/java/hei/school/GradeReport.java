package hei.school;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Grade transcript of a student.
 */
@Component
public class GradeReport {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    public Map<String, Object> build(long studentId) {
        List<Map<String, Object>> students = jdbcTemplate.queryForList("SELECT * FROM student WHERE id = ?", studentId);
        if (students.isEmpty()) {
            return null;
        }
        Map<String, Object> student = students.get(0);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT e.title, e.deadline, e.max_points, e.duration_minutes, s.id AS submission_id, s.submitted_at, s.raw_points, s.feedback, es.started_at "
                        + "FROM exercise e LEFT JOIN submission s ON s.exercise_id = e.id AND s.student_id = ? "
                        + "LEFT JOIN exercise_start es ON es.exercise_id = e.id AND es.student_id = ? "
                        + "ORDER BY e.deadline NULLS LAST",
                studentId, studentId);

        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        int graded = 0;
        for (Map<String, Object> row : rows) {
            Map<String, Object> line = new LinkedHashMap<>();
            Date sqlDeadline = (Date) row.get("deadline");
            LocalDate deadline = sqlDeadline == null ? null : sqlDeadline.toLocalDate();
            Integer durationMinutes = (Integer) row.get("duration_minutes");
            Timestamp sqlStartedAt = (Timestamp) row.get("started_at");
            LocalDateTime startedAt = sqlStartedAt == null ? null : sqlStartedAt.toLocalDateTime();
            line.put("exercise", row.get("title"));
            line.put("deadline", deadline);
            if (durationMinutes != null) {
                line.put("durationMinutes", durationMinutes);
                line.put("startedAt", startedAt);
                if (startedAt == null) {
                    line.put("timeUsedMinutes", null);
                } else {
                    Timestamp submittedTimestamp = (Timestamp) row.get("submitted_at");
                    LocalDateTime timeEnd = submittedTimestamp == null ? LocalDateTime.now() : submittedTimestamp.toLocalDateTime();
                    long elapsedSeconds = Math.max(0, Duration.between(startedAt, timeEnd).getSeconds());
                    long usedSeconds = submittedTimestamp == null
                            ? Math.min(elapsedSeconds, durationMinutes * 60L)
                            : elapsedSeconds;
                    line.put("timeUsedMinutes", java.math.BigDecimal.valueOf(usedSeconds)
                            .divide(java.math.BigDecimal.valueOf(60), 1, RoundingMode.HALF_UP));
                }
            }

            if (row.get("submission_id") == null) {
                if (durationMinutes != null && startedAt != null) {
                    LocalDateTime expiresAt = startedAt.plusMinutes(durationMinutes);
                    line.put("status", LocalDateTime.now().isBefore(expiresAt) ? "EN COURS" : "TEMPS ÉCOULÉ");
                } else if (deadline != null && deadline.isBefore(LocalDate.now())) {
                    line.put("status", "NON RENDU");
                } else if (durationMinutes != null && startedAt == null) {
                    line.put("status", "À COMMENCER");
                } else {
                    line.put("status", "À RENDRE");
                }
                line.put("grade", null);
            } else {
                LocalDateTime submittedAt = ((Timestamp) row.get("submitted_at")).toLocalDateTime();
                int lateDays = deadline == null ? 0 : lateDays(deadline, submittedAt);
                line.put("submittedAt", submittedAt);
                line.put("late", lateDays > 0);
                line.put("lateDays", lateDays);
                line.put("penaltyPercent", penaltyPercent(lateDays));
                if (row.get("raw_points") == null) {
                    line.put("status", "EN ATTENTE DE CORRECTION");
                    line.put("grade", null);
                } else {
                    BigDecimal raw = (BigDecimal) row.get("raw_points");
                    BigDecimal max = (BigDecimal) row.get("max_points");
                    BigDecimal grade = finalGrade(raw, max, lateDays);
                    line.put("status", "CORRIGÉ");
                    line.put("rawGrade", gradeOutOf20(raw, max));
                    line.put("grade", grade);
                    line.put("feedback", row.get("feedback"));
                    total = total.add(grade);
                    graded++;
                }
            }
            lines.add(line);
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("reference", student.get("reference"));
        report.put("student", student.get("full_name"));
        report.put("email", student.get("email"));
        report.put("cohort", student.get("cohort"));
        report.put("exercises", lines);
        report.put("average", graded == 0 ? null : total.divide(new BigDecimal(graded), 2, RoundingMode.HALF_UP));
        return report;
    }

    private static int lateDays(LocalDate deadline, LocalDateTime submittedAt) {
        return (int) Math.max(0, ChronoUnit.DAYS.between(deadline, submittedAt.toLocalDate()));
    }

    private static int penaltyPercent(int lateDays) {
        return Math.min(50, 10 * lateDays);
    }

    private static BigDecimal gradeOutOf20(BigDecimal raw, BigDecimal max) {
        return raw.multiply(BigDecimal.valueOf(20)).divide(max, 1, RoundingMode.HALF_UP);
    }

    private static BigDecimal finalGrade(BigDecimal raw, BigDecimal max, int lateDays) {
        BigDecimal grade = gradeOutOf20(raw, max)
                .multiply(BigDecimal.valueOf(100 - penaltyPercent(lateDays)))
                .divide(BigDecimal.valueOf(100), 1, RoundingMode.HALF_UP);
        return grade.max(BigDecimal.ZERO);
    }
}
