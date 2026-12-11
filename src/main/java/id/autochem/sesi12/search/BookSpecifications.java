package id.autochem.sesi12.search;

import id.autochem.sesi12.entity.Book;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
 * Dynamic query: menyusun WHERE hanya dari filter yang diisi.
 */
public final class BookSpecifications {

    private static final char ESCAPE = '\\';

    private BookSpecifications() {
    }

    public static Specification<Book> matches(BookSearchCriteria criteria) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (StringUtils.hasText(criteria.name())) {
                predicates.add(containsIgnoreCase(cb, root.get("name"), criteria.name()));
            }
            if (StringUtils.hasText(criteria.description())) {
                predicates.add(containsIgnoreCase(cb, root.get("description"), criteria.description()));
            }
            if (StringUtils.hasText(criteria.tag())) {
                // EXISTS subquery -> tidak menggandakan baris & count tetap benar saat paging
                Subquery<Long> tagged = query.subquery(Long.class);
                Root<Book> book = tagged.from(Book.class);
                Join<Book, String> tags = book.join("tags");
                tagged.select(book.get("id")).where(
                        cb.equal(book.get("id"), root.get("id")),
                        cb.equal(cb.lower(tags), criteria.tag().trim().toLowerCase(Locale.ROOT)));
                predicates.add(cb.exists(tagged));
            }
            if (criteria.createdFrom() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.<Instant>get("createdAt"), criteria.createdFrom()));
            }
            if (criteria.createdTo() != null) {
                predicates.add(cb.lessThan(root.<Instant>get("createdAt"), criteria.createdTo()));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    private static Predicate containsIgnoreCase(CriteriaBuilder cb, Expression<String> field, String value) {
        String escaped = value.trim().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return cb.like(cb.lower(field), "%" + escaped + "%", ESCAPE);
    }
}
