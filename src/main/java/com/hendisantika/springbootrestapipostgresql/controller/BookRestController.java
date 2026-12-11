package com.hendisantika.springbootrestapipostgresql.controller;

import com.hendisantika.springbootrestapipostgresql.entity.Book;
import com.hendisantika.springbootrestapipostgresql.repository.BookRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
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

    @PostMapping
    public ResponseEntity<Book> addBook(@RequestBody Book book) {
        Book saved = repository.save(book);
        booksAdded.increment();
        log.info("Book created id={} name={}", saved.getId(), saved.getName());
        return new ResponseEntity<>(saved, HttpStatus.CREATED);
    }

    @GetMapping
    public ResponseEntity<Collection<Book>> getAllBooks() {
        return ResponseEntity.ok(repository.findAll());
    }

    @GetMapping("/{id}")
    public ResponseEntity<Book> getBookWithId(@PathVariable Long id) {
        return ResponseEntity.ok(findOrThrow(id));
    }

    @GetMapping(params = {"name"})
    public ResponseEntity<Collection<Book>> findBookWithName(@RequestParam(value = "name") String name) {
        return ResponseEntity.ok(repository.findByName(name));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Book> updateBookFromDB(@PathVariable("id") long id, @RequestBody Book book) {
        Book currentBook = findOrThrow(id);
        currentBook.setName(book.getName());
        currentBook.setDescription(book.getDescription());
        currentBook.setTags(book.getTags());
        log.info("Book updated id={}", id);
        return ResponseEntity.ok(repository.save(currentBook));
    }

    @DeleteMapping("/{id}")
    public void deleteBookWithId(@PathVariable Long id) {
        repository.deleteById(id);
        booksRemoved.increment();
        log.info("Book deleted id={}", id);
    }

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
