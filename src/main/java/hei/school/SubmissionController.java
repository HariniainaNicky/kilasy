package hei.school;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SubmissionController {

    private final SmsSender smsSender = new SimulatedSmsSender();

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JavaMailSender mailSender;

    @PostMapping("/exercises/{id}/start")
    public ResponseEntity<?> start(@PathVariable long id, @RequestBody Map<String, Object> body) {
        if (body.get("studentId") == null || !(body.get("studentId") instanceof Number)) {
            return ResponseEntity.badRequest().body(Map.of("error", "studentId est obligatoire"));
        }
        long studentId = ((Number) body.get("studentId")).longValue();

        List<Map<String, Object>> exercises = jdbcTemplate.queryForList(
                "SELECT duration_minutes FROM exercise WHERE id = ?", id);
        if (exercises.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Exercice introuvable"));
        }
        Integer durationMinutes = (Integer) exercises.get(0).get("duration_minutes");
        if (durationMinutes == null) {
            return ResponseEntity.unprocessableEntity().body(Map.of("error", "Cet exercice n'est pas minuté"));
        }
        Integer studentCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM student WHERE id = ?", Integer.class, studentId);
        if (studentCount == null || studentCount == 0) {
            return ResponseEntity.status(404).body(Map.of("error", "Étudiant introuvable"));
        }
        Integer existingSubmission = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM submission WHERE exercise_id = ? AND student_id = ?", Integer.class, id, studentId);
        if (existingSubmission != null && existingSubmission > 0) {
            return ResponseEntity.status(409).body(Map.of("error", "Cet étudiant a déjà soumis cet exercice"));
        }

        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO exercise_start (exercise_id, student_id, started_at) VALUES (?, ?, ?) ON CONFLICT (exercise_id, student_id) DO NOTHING",
                id, studentId, Timestamp.valueOf(now));
        Timestamp startedAt = jdbcTemplate.queryForObject(
                "SELECT started_at FROM exercise_start WHERE exercise_id = ? AND student_id = ?",
                Timestamp.class, id, studentId);
        LocalDateTime startTime = startedAt.toLocalDateTime();

        Map<String, Object> result = new HashMap<>();
        result.put("exerciseId", id);
        result.put("startedAt", startTime);
        result.put("expiresAt", startTime.plusMinutes(durationMinutes));
        result.put("durationMinutes", durationMinutes);
        return ResponseEntity.ok(result);
    }

    @PostMapping("/exercises/{id}/submissions")
    public ResponseEntity<?> submit(@PathVariable long id, @RequestBody Map<String, Object> body) {
        if (body.get("studentId") == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "studentId est obligatoire"));
        }
        long studentId = ((Number) body.get("studentId")).longValue();
        String content = (String) body.get("content");
        String repoUrl = (String) body.get("repoUrl");
        if ((content == null || content.isBlank()) && (repoUrl == null || repoUrl.isBlank())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Il faut du code ou un lien vers un dépôt GitHub"));
        }
        if (repoUrl != null && !repoUrl.isBlank() && !repoUrl.startsWith("https://github.com/")) {
            return ResponseEntity.badRequest().body(Map.of("error", "Le lien doit pointer vers GitHub"));
        }

        List<Map<String, Object>> exercises = jdbcTemplate.queryForList("SELECT * FROM exercise WHERE id = ?", id);
        if (exercises.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Exercice introuvable"));
        }
        List<Map<String, Object>> students = jdbcTemplate.queryForList("SELECT * FROM student WHERE id = ?", studentId);
        if (students.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Étudiant introuvable"));
        }
        Integer already = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM submission WHERE exercise_id = ? AND student_id = ?", Integer.class, id, studentId);
        if (already != null && already > 0) {
            return ResponseEntity.status(409).body(Map.of("error", "Cet étudiant a déjà soumis cet exercice"));
        }

        LocalDateTime now = LocalDateTime.now();
        Integer durationMinutes = (Integer) exercises.get(0).get("duration_minutes");
        if (durationMinutes != null) {
            List<Timestamp> starts = jdbcTemplate.query(
                    "SELECT started_at FROM exercise_start WHERE exercise_id = ? AND student_id = ?",
                    (rs, rowNum) -> rs.getTimestamp("started_at"), id, studentId);
            if (starts.isEmpty()) {
                return ResponseEntity.unprocessableEntity().body(Map.of("error", "Démarrez le minuteur avant de soumettre cet exercice"));
            }
            LocalDateTime startedAt = starts.get(0).toLocalDateTime();
            LocalDateTime expiresAt = startedAt.plusMinutes(durationMinutes);
            if (!now.isBefore(expiresAt)) {
                return ResponseEntity.unprocessableEntity().body(Map.of(
                        "error", "Le temps imparti de " + durationMinutes + " minutes est écoulé; la soumission est refusée"));
            }
        }

        java.sql.Date sqlDeadline = (java.sql.Date) exercises.get(0).get("deadline");
        LocalDate deadline = sqlDeadline == null ? null : sqlDeadline.toLocalDate();
        boolean late = deadline != null && lateDays(deadline, now) > 0;

        jdbcTemplate.update(
                "INSERT INTO submission (exercise_id, student_id, content, repo_url, submitted_at) VALUES (?, ?, ?, ?, ?)",
                id, studentId, content, repoUrl, Timestamp.valueOf(now));
        Long submissionId = jdbcTemplate.queryForObject("SELECT max(id) FROM submission", Long.class);

        Map<String, Object> result = new HashMap<>();
        result.put("id", submissionId);
        result.put("submittedAt", now);
        result.put("late", late);
        result.put("message", late ? "Soumission enregistrée, mais en retard" : "Soumission enregistrée");
        return ResponseEntity.status(201).body(result);
    }

    @GetMapping("/submissions/{id}")
    public ResponseEntity<?> get(@PathVariable long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT s.*, e.title, e.deadline, e.max_points FROM submission s JOIN exercise e ON e.id = s.exercise_id WHERE s.id = ?",
                id);
        if (rows.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Soumission introuvable"));
        }
        Map<String, Object> row = rows.get(0);
        java.sql.Date sqlDeadline = (java.sql.Date) row.get("deadline");
        LocalDate deadline = sqlDeadline == null ? null : sqlDeadline.toLocalDate();
        LocalDateTime submittedAt = ((Timestamp) row.get("submitted_at")).toLocalDateTime();
        int lateDays = deadline == null ? 0 : lateDays(deadline, submittedAt);

        Map<String, Object> result = new HashMap<>();
        result.put("id", row.get("id"));
        result.put("exercise", row.get("title"));
        result.put("studentId", row.get("student_id"));
        result.put("content", row.get("content"));
        result.put("repoUrl", row.get("repo_url"));
        result.put("submittedAt", submittedAt);
        result.put("late", lateDays > 0);
        result.put("lateDays", lateDays);
        result.put("penaltyPercent", penaltyPercent(lateDays));
        if (row.get("raw_points") != null) {
            BigDecimal raw = (BigDecimal) row.get("raw_points");
            BigDecimal max = (BigDecimal) row.get("max_points");
            result.put("rawPoints", raw.doubleValue());
            result.put("rawGrade", gradeOutOf20(raw, max));
            result.put("grade", finalGrade(raw, max, lateDays));
            result.put("feedback", row.get("feedback"));
        }
        return ResponseEntity.ok(result);
    }

    @PutMapping("/submissions/{id}/grade")
    public ResponseEntity<?> grade(@PathVariable long id, @RequestBody Map<String, Object> body) {
        if (body.get("points") == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "points est obligatoire"));
        }
        double points = ((Number) body.get("points")).doubleValue();
        String feedback = (String) body.get("feedback");

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT s.*, e.title, e.deadline, e.max_points, st.full_name, st.email, st.phone "
                        + "FROM submission s JOIN exercise e ON e.id = s.exercise_id JOIN student st ON st.id = s.student_id "
                        + "WHERE s.id = ?",
                id);
        if (rows.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Soumission introuvable"));
        }
        Map<String, Object> row = rows.get(0);
        BigDecimal maxPoints = (BigDecimal) row.get("max_points");
        double max = maxPoints.doubleValue();
        if (points < 0 || points > max) {
            return ResponseEntity.badRequest().body(Map.of("error", "Les points doivent être entre 0 et " + max));
        }

        jdbcTemplate.update("UPDATE submission SET raw_points = ?, feedback = ?, graded_at = now() WHERE id = ?",
                points, feedback, id);

        java.sql.Date sqlDeadline = (java.sql.Date) row.get("deadline");
        LocalDate deadline = sqlDeadline == null ? null : sqlDeadline.toLocalDate();
        LocalDateTime submittedAt = ((Timestamp) row.get("submitted_at")).toLocalDateTime();
        int lateDays = deadline == null ? 0 : lateDays(deadline, submittedAt);
        int penalty = penaltyPercent(lateDays);
        BigDecimal rawPoints = BigDecimal.valueOf(points);
        BigDecimal rawGrade = gradeOutOf20(rawPoints, maxPoints);
        BigDecimal grade = finalGrade(rawPoints, maxPoints, lateDays);

        // notify the student by email
        String fullName = (String) row.get("full_name");
        String firstName = fullName.split(" ")[0];
        String title = (String) row.get("title");
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom("notes@kilasy.test");
        message.setTo((String) row.get("email"));
        message.setSubject("Kilasy : nouvelle note pour " + title);
        String text = "Bonjour " + firstName + ",\n\n"
                + "Ta note pour « " + title + " » est disponible : " + formatGrade(grade) + "/20.\n";
        if (lateDays > 0) {
            text += "Retard de " + lateDays + (lateDays > 1 ? " jours" : " jour")
                    + " : pénalité de " + penalty + " % (note brute " + formatGrade(rawGrade) + "/20).\n";
        }
        if (feedback != null && !feedback.isBlank()) {
            text += "\nCommentaire de l'enseignant : " + feedback + "\n";
        }
        text += "\nL'équipe Kilasy";
        message.setText(text);
        mailSender.send(message);
        System.out.println("Email de note envoyé à " + row.get("email"));

        try {
            smsSender.send((String) row.get("phone"), "Votre note pour « " + title
                    + " » est disponible : " + formatGrade(grade) + "/20.");
        } catch (Exception ex) {
            System.err.println("Échec de l'envoi du SMS à " + row.get("phone") + " : " + ex.getMessage());
        }

        Map<String, Object> result = new HashMap<>();
        result.put("id", id);
        result.put("rawPoints", points);
        result.put("maxPoints", max);
        result.put("rawGrade", rawGrade);
        result.put("grade", grade);
        result.put("late", lateDays > 0);
        result.put("lateDays", lateDays);
        result.put("penaltyPercent", penalty);
        result.put("feedback", feedback);
        return ResponseEntity.ok(result);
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

    private interface SmsSender {
        void send(String phone, String text);
    }

    private static class SimulatedSmsSender implements SmsSender {
        @Override
        public void send(String phone, String text) {
            System.out.println("[SMS] " + phone + " : " + text);
        }
    }
}
