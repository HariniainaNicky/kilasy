package hei.school;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Grades export for the registrar's office (opened in Excel, semicolon separator).
 */
@RestController
public class CsvExport {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @GetMapping("/exports/grades.csv")
    public ResponseEntity<String> export() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT st.reference, st.full_name, st.email, st.cohort, e.title, e.deadline, s.submitted_at, s.raw_points, e.max_points "
                        + "FROM submission s JOIN student st ON st.id = s.student_id JOIN exercise e ON e.id = s.exercise_id "
                        + "ORDER BY st.full_name, e.deadline");

        StringBuilder csv = new StringBuilder();
        csv.append("reference;etudiant;email;promotion;exercice;echeance;soumis_le;en_retard;note_sur_20\n");
        for (Map<String, Object> row : rows) {
            Date sqlDeadline = (Date) row.get("deadline");
            LocalDate deadline = sqlDeadline == null ? null : sqlDeadline.toLocalDate();
            LocalDateTime submittedAt = ((Timestamp) row.get("submitted_at")).toLocalDateTime();
            int lateDays = deadline == null ? 0 : lateDays(deadline, submittedAt);
            String note = "";
            if (row.get("raw_points") != null) {
                BigDecimal raw = (BigDecimal) row.get("raw_points");
                BigDecimal max = (BigDecimal) row.get("max_points");
                note = formatGrade(finalGrade(raw, max, lateDays));
            }
            csv.append(row.get("reference")).append(';')
                    .append(row.get("full_name")).append(';')
                    .append(row.get("email")).append(';')
                    .append(row.get("cohort")).append(';')
                    .append(row.get("title")).append(';')
                    .append(row.get("deadline")).append(';')
                    .append(row.get("submitted_at")).append(';')
                    .append(lateDays > 0 ? "oui" : "non").append(';')
                    .append(note).append('\n');
        }

        return ResponseEntity.ok()
                .header("Content-Type", "text/csv; charset=UTF-8")
                .header("Content-Disposition", "attachment; filename=\"notes-kilasy.csv\"")
                .body(csv.toString());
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

    private static String formatGrade(BigDecimal grade) {
        return grade.toPlainString().replace('.', ',');
    }
}
