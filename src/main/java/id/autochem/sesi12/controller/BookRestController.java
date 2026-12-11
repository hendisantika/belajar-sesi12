package id.autochem.sesi12.controller;

import id.autochem.sesi12.entity.Book;
import id.autochem.sesi12.repository.BookRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;

/**
 * Created by IntelliJ IDEA.
 * Project : belajar-sesi12
 * User: hendisantika
 * Email: hendisantika@gmail.com
 * Telegram : @hendisantika34
 * Link : s.id/hendisantika
 * Date: 18/01/19
 * Time: 22.07
 */
@Tag(name = "Books", description = "CRUD buku")
@RestController
@RequestMapping("/api/books")
public class BookRestController {

    private static final Logger log = LoggerFactory.getLogger(BookRestController.class);

    private final BookRepository repository;
    private final Counter booksAdded;
    private final Counter booksRemoved;

    public BookRestController(BookRepository repository, MeterRegistry meterRegistry) {
        this.repository = repository;
        // Metrics bisnis (Counter: nilai yang hanya naik) -> books_added_total di (hindari suffix "_created", reserved di OpenMetrics) /actuator/prometheus
        this.booksAdded = Counter.builder("books.added")
                .description("Jumlah buku yang berhasil dibuat")
                .register(meterRegistry);
        this.booksRemoved = Counter.builder("books.removed")
                .description("Jumlah buku yang dihapus")
                .register(meterRegistry);
    }

    @Operation(summary = "Tambah buku")
    @PostMapping
    public ResponseEntity<Book> addBook(@RequestBody Book book) {
        Book saved = repository.save(book);
        booksAdded.increment();
        log.info("Book created id={} name={}", saved.getId(), saved.getName());
        return new ResponseEntity<>(saved, HttpStatus.CREATED);
    }

    /**
     * Satu handler untuk {@code GET /api/books} dan {@code GET /api/books?name=...}:
     * OpenAPI hanya mengizinkan satu operasi per path + method.
     */
    @Operation(summary = "Daftar buku", description = "Tanpa parameter: semua buku. Dengan `name`: buku dengan nama persis sama.")
    @GetMapping
    public ResponseEntity<Collection<Book>> getBooks(
            @Parameter(description = "Filter nama buku (opsional)", example = "Naruto")
            @RequestParam(value = "name", required = false) String name) {
        return ResponseEntity.ok(name == null ? repository.findAll() : repository.findByName(name));
    }

    @Operation(summary = "Detail buku berdasarkan id (404 bila tidak ada)")
    @GetMapping("/{id}")
    public ResponseEntity<Book> getBookWithId(@PathVariable Long id) {
        return ResponseEntity.ok(findOrThrow(id));
    }

    @Operation(summary = "Ubah buku")
    @PutMapping("/{id}")
    public ResponseEntity<Book> updateBookFromDB(@PathVariable("id") long id, @RequestBody Book book) {
        Book currentBook = findOrThrow(id);
        currentBook.setName(book.getName());
        currentBook.setDescription(book.getDescription());
        currentBook.setTags(book.getTags());
        log.info("Book updated id={}", id);
        return ResponseEntity.ok(repository.save(currentBook));
    }

    @Operation(summary = "Hapus buku berdasarkan id")
    @DeleteMapping("/{id}")
    public void deleteBookWithId(@PathVariable Long id) {
        repository.deleteById(id);
        booksRemoved.increment();
        log.info("Book deleted id={}", id);
    }

    @Operation(summary = "Hapus semua buku")
    @DeleteMapping
    public void deleteAllBooks() {
        long count = repository.count();
        repository.deleteAll();
        booksRemoved.increment(count);
        log.warn("All books deleted count={}", count);
    }

    private Book findOrThrow(Long id) {
        return repository.findById(id).orElseThrow(() -> {
            log.warn("Book not found id={}", id);
            return new ResponseStatusException(HttpStatus.NOT_FOUND, "Book " + id + " not found");
        });
    }
}
