package id.autochem.sesi12.controller;

import id.autochem.sesi12.entity.Book;
import id.autochem.sesi12.repository.BookRepository;
import id.autochem.sesi12.search.BookSearchCriteria;
import id.autochem.sesi12.search.BookSpecifications;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedResourcesAssembler;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.MediaTypes;
import org.springframework.hateoas.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;

import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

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

    static final String VND_HAL_JSON_VALUE = "application/vnd.hal+json";
    static final int DEFAULT_PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> SORTABLE = Set.of("id", "name", "description", "createdAt", "updatedAt");

    private static final Logger log = LoggerFactory.getLogger(BookRestController.class);

    private final BookRepository repository;
    private final PagedResourcesAssembler<Book> pagedAssembler;
    private final Counter booksAdded;
    private final Counter booksRemoved;

    public BookRestController(BookRepository repository, PagedResourcesAssembler<Book> pagedAssembler,
                              MeterRegistry meterRegistry) {
        this.repository = repository;
        this.pagedAssembler = pagedAssembler;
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
     * Pagination + dynamic query. Respons HAL ({@code _embedded.books}, {@code _links}, {@code page}).
     * Satu handler untuk semua kombinasi filter: OpenAPI hanya mengizinkan satu operasi per path + method.
     */
    @Operation(summary = "Daftar buku (pagination & dynamic query)",
            description = """
                    Semua filter opsional dan digabung dengan AND.
                    `name` / `description`: mengandung teks (case-insensitive); `tag`: tag persis (case-insensitive);
                    `createdFrom` / `createdTo`: rentang waktu dibuat (ISO-8601).
                    Pagination: `page` (mulai 0), `size` (default 20, maks 100),
                    `sort` (`id`, `name`, `description`, `createdAt`, `updatedAt`), mis. `sort=name,asc`.""")
    @GetMapping(produces = {MediaTypes.HAL_JSON_VALUE, VND_HAL_JSON_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public ResponseEntity<PagedModel<EntityModel<Book>>> getBooks(
            @ParameterObject BookSearchCriteria criteria,
            @ParameterObject @PageableDefault(size = DEFAULT_PAGE_SIZE, sort = "id") Pageable pageable) {
        Page<Book> page = repository.findAll(BookSpecifications.matches(criteria), sanitize(pageable));
        log.debug("Book search criteria={} page={} size={} total={}",
                criteria, page.getNumber(), page.getSize(), page.getTotalElements());
        PagedModel<EntityModel<Book>> model = page.isEmpty()
                ? emptyPage(page)
                : pagedAssembler.toModel(page, this::toModel);
        return ResponseEntity.ok(model);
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

    private EntityModel<Book> toModel(Book book) {
        return EntityModel.of(book, linkTo(methodOn(BookRestController.class).getBookWithId(book.getId())).withSelfRel());
    }

    @SuppressWarnings("unchecked")
    private PagedModel<EntityModel<Book>> emptyPage(Page<Book> page) {
        // _embedded.books = [] (bukan _embedded hilang) agar klien tidak perlu kasus khusus
        return (PagedModel<EntityModel<Book>>) (PagedModel<?>) pagedAssembler.toEmptyModel(page, Book.class);
    }

    /**
     * Batasi ukuran halaman & hanya izinkan sort pada kolom yang dikenal (selain itu 400, bukan 500).
     */
    private static Pageable sanitize(Pageable pageable) {
        for (Sort.Order order : pageable.getSort()) {
            if (!SORTABLE.contains(order.getProperty())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "sort '" + order.getProperty() + "' tidak didukung, pilih: " + SORTABLE);
            }
        }
        int size = Math.min(pageable.getPageSize(), MAX_PAGE_SIZE);
        return PageRequest.of(pageable.getPageNumber(), size, pageable.getSort());
    }

    private Book findOrThrow(Long id) {
        return repository.findById(id).orElseThrow(() -> {
            log.warn("Book not found id={}", id);
            return new ResponseStatusException(HttpStatus.NOT_FOUND, "Book " + id + " not found");
        });
    }
}
