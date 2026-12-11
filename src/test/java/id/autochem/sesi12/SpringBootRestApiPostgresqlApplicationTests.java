package id.autochem.sesi12;

import id.autochem.sesi12.entity.Book;
import id.autochem.sesi12.repository.BookRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

@Testcontainers
@SpringBootTest(webEnvironment = RANDOM_PORT, properties = "APP_VERSION=42")
class SpringBootRestApiPostgresqlApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:19-alpine3.24");

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private BookRepository bookRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void contextLoads() {
        assertThat(postgres.isRunning()).isTrue();
    }

    @Test
    void flywayShouldApplyAllMigrationsWithTimestampNaming() {
        List<String> scripts = jdbcTemplate.queryForList(
                "select script from flyway_schema_history where success order by installed_rank", String.class);

        assertThat(scripts).containsExactly(
                "V1_11122026_0645__create_book_and_tag_table.sql",
                "V2_11122026_0646__add_audit_columns_and_name_index.sql",
                "V3_11122026_0647__insert_sample_books.sql");
        assertThat(bookRepository.findByName("One Piece")).singleElement()
                .satisfies(b -> assertThat(b.getTags()).containsExactlyInAnyOrder("manga", "pirate"));
    }

    @Test
    void shouldSaveAndFindBookByName() {
        bookRepository.save(new Book("Boruto", "Next generation", List.of("manga", "ninja")));

        List<Book> books = bookRepository.findByName("Boruto");

        assertThat(books).hasSize(1);
        assertThat(books.getFirst().getId()).isNotNull();
        assertThat(books.getFirst().getCreatedAt()).isNotNull();
        assertThat(books.getFirst().getTags()).containsExactly("manga", "ninja");
    }

    @Test
    void shouldPropagateIncomingCorrelationId() throws Exception {
        HttpResponse<String> response = get("/api/books", "7f3a91");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Correlation-Id")).hasValue("7f3a91");
    }

    @Test
    void shouldGenerateCorrelationIdWhenMissingOrUnsafe() throws Exception {
        HttpResponse<String> response = get("/api/books", "<script>alert(1)</script> ".repeat(5));

        assertThat(response.headers().firstValue("X-Correlation-Id"))
                .hasValueSatisfying(id -> assertThat(id).matches("[a-f0-9]{12}"));
    }

    @Test
    void shouldReturn404ForUnknownBook() throws Exception {
        assertThat(get("/api/books/999999", null).statusCode()).isEqualTo(404);
    }

    @Test
    void actuatorHealthProbesAndPrometheusShouldBeExposed() throws Exception {
        assertThat(get("/actuator/health", null).body()).contains("\"status\":\"UP\"");
        assertThat(get("/actuator/health/liveness", null).statusCode()).isEqualTo(200);
        assertThat(get("/actuator/health/readiness", null).statusCode()).isEqualTo(200);

        HttpResponse<String> prometheus = get("/actuator/prometheus", null);
        assertThat(prometheus.statusCode()).isEqualTo(200);
        assertThat(get("/actuator/info", null).body()).contains("\"version\":\"42\"");
        assertThat(prometheus.body())
                .contains("books_added_total")
                .contains("application=\"book-service\"");
    }

    @Test
    void openApiDocsShouldDescribeOnlyBookApi() throws Exception {
        HttpResponse<String> docs = get("/v3/api-docs", null);

        assertThat(docs.statusCode()).isEqualTo(200);
        assertThat(docs.body())
                .contains("\"title\":\"Book Service API\"")
                .contains("\"version\":\"42\"")
                .contains("\"url\":\"/\"")
                .contains("\"/api/books\"")
                .contains("\"/api/books/{id}\"")
                .doesNotContain("\"/actuator");
    }

    @Test
    void getBooksShouldListAllOrFilterByOptionalName() throws Exception {
        assertThat(get("/api/books", null).body()).contains("\"Naruto\"").contains("\"One Piece\"");

        HttpResponse<String> filtered = get("/api/books?name=Naruto", null);
        assertThat(filtered.statusCode()).isEqualTo(200);
        assertThat(filtered.body()).contains("\"Naruto\"").doesNotContain("\"One Piece\"");
    }

    @Test
    void openApiNameParameterShouldBeOptional() throws Exception {
        String docs = get("/v3/api-docs", null).body();

        assertThat(docs).contains("\"operationId\":\"getBooks\"");
        assertThat(docs).containsPattern("\"name\":\"name\",\"in\":\"query\",[^}]*\"required\":false");
    }

    @Test
    void swaggerUiShouldBeServed() throws Exception {
        HttpResponse<String> ui = get("/swagger-ui/index.html", null);

        assertThat(ui.statusCode()).isEqualTo(200);
        assertThat(ui.body()).containsIgnoringCase("swagger");
    }

    @Test
    void sensitiveActuatorEndpointsShouldNotBeExposed() throws Exception {
        assertThat(get("/actuator/env", null).statusCode()).isEqualTo(404);
        assertThat(get("/actuator/heapdump", null).statusCode()).isEqualTo(404);
    }

    private HttpResponse<String> get(String path, String correlationId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (correlationId != null) {
            builder.header("X-Correlation-Id", correlationId);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
