package id.autochem.sesi12.search;

import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.Instant;

/**
 * Created by IntelliJ IDEA.
 * Project : belajar-sesi12
 * User: hendisantika
 * Email: hendisantika@gmail.com
 * Telegram : @hendisantika34
 * Link : s.id/hendisantika
 * Date: 11/12/26
 * Time: 12.50
 * <p>
 * Filter dinamis untuk {@code GET /api/books}. Semua field opsional dan bisa dikombinasikan (AND).
 */
public record BookSearchCriteria(
        @Parameter(description = "Nama buku mengandung teks ini (case-insensitive)", example = "naru")
        String name,

        @Parameter(description = "Deskripsi mengandung teks ini (case-insensitive)", example = "story")
        String description,

        @Parameter(description = "Punya tag ini (persis, case-insensitive)", example = "manga")
        String tag,

        @Parameter(description = "Dibuat pada/sesudah waktu ini (ISO-8601)", example = "2026-01-01T00:00:00Z")
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        Instant createdFrom,

        @Parameter(description = "Dibuat sebelum waktu ini (ISO-8601)", example = "2027-01-01T00:00:00Z")
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        Instant createdTo) {
}
