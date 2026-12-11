package id.autochem.sesi12;

import id.autochem.sesi12.entity.Book;
import id.autochem.sesi12.repository.BookRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

@Testcontainers
@SpringBootTest(webEnvironment = RANDOM_PORT, properties = {
        "APP_VERSION=42",
        "GIT_COMMIT=0123456789abcdef0123456789abcdef01234567",
        "GIT_BRANCH=main",
        "APP_ORGANIZATION=Autochem Test"})
class SpringBootRestApiPostgresqlApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:19-alpine3.24");

    private static final String JSON_ACCEPT = "application/json";

    private static final JsonMapper JSON = JsonMapper.builder().build();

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
                "V3_11122026_0647__insert_sample_books.sql",
                "V4_11122026_1250__add_trigram_index_for_book_search.sql");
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
    void getBooksShouldReturnSpringDataPage() throws Exception {
        HttpResponse<String> response = get("/api/books?size=1&sort=name,asc", null, JSON_ACCEPT);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                ct -> assertThat(ct).startsWith("application/json"));
        assertThat(compact(response.body()))
                .startsWith("{\"content\":[{")
                .contains("\"id\":")
                .contains("\"page\":{")
                .contains("\"size\":1,")
                .contains("\"number\":0")
                .contains("\"totalPages\":")
                .doesNotContain("_embedded")
                .doesNotContain("_links");
    }

    @Test
    void getBooksShouldCapPageSizeAndRejectUnknownSort() throws Exception {
        assertThat(json("/api/books?size=1000")).contains("\"size\":100,");
        assertThat(get("/api/books?sort=tags,asc", null, JSON_ACCEPT).statusCode()).isEqualTo(400);
        assertThat(get("/api/books?createdFrom=bukan-tanggal", null, JSON_ACCEPT).statusCode()).isEqualTo(400);
    }

    @Test
    void getBooksShouldSupportDynamicQuery() throws Exception {
        // name: contains + case-insensitive
        assertThat(json("/api/books?name=NARU"))
                .contains("\"Naruto\"").doesNotContain("\"One Piece\"");
        // tag: persis, case-insensitive
        assertThat(json("/api/books?tag=PIRATE"))
                .contains("\"One Piece\"").doesNotContain("\"Naruto\"");
        // kombinasi (AND) -> tidak ada yang cocok -> _embedded.books kosong, bukan hilang
        String none = json("/api/books?name=naruto&tag=pirate");
        assertThat(none).contains("\"content\":[]").contains("\"totalElements\":0");
        // rentang waktu dibuat
        assertThat(json("/api/books?createdTo=2000-01-01T00:00:00Z"))
                .contains("\"totalElements\":0");
        assertThat(json("/api/books?createdFrom=2000-01-01T00:00:00Z&name=one"))
                .contains("\"One Piece\"");
        // wildcard LIKE di-escape: "%" dicari sebagai karakter biasa
        assertThat(json("/api/books?name=%25")).contains("\"totalElements\":0");
    }

    @Test
    void openApiShouldDocumentFilterAndPagingParameters() throws Exception {
        String docs = get("/v3/api-docs", null).body();

        assertThat(docs).contains("\"operationId\":\"getBooks\"");
        for (String param : List.of("name", "description", "tag", "createdFrom", "createdTo", "page", "size", "sort")) {
            assertThat(docs).contains("\"name\":\"" + param + "\",\"in\":\"query\"");
        }
        assertThat(docs).doesNotContainPattern("\"name\":\"name\",\"in\":\"query\",[^}]*\"required\":true");
    }

    @Test
    void swaggerUiShouldBeServed() throws Exception {
        HttpResponse<String> ui = get("/swagger-ui/index.html", null);

        assertThat(ui.statusCode()).isEqualTo(200);
        assertThat(ui.body()).containsIgnoringCase("swagger");
    }

    @Test
    void actuatorInfoShouldShowCommitSpringBootJvmAndOrganization() throws Exception {
        String info = compact(get("/actuator/info", null).body());

        assertThat(info)
                .contains("\"organization\":{\"name\":\"Autochem Test\"}")
                .contains("\"branch\":\"main\"")
                .contains("\"id\":\"0123456789abcdef0123456789abcdef01234567\"")
                .contains("\"idAbbrev\":\"0123456\"")
                .contains("\"spring-boot\":{\"version\":\"" + SpringBootVersion.getVersion() + "\"}")
                .contains("\"jvm\":{\"type\":\"HotSpot\"")
                .contains("\"garbageCollectors\":[");
    }

    @Test
    void publicHealthGroupShouldShowStatusWithoutDetails() throws Exception {
        HttpResponse<String> response = get("/actuator/health/public", null);
        var health = JSON.readTree(response.body());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(health.path("status").asString()).isEqualTo("UP");
        for (String component : List.of("db", "livenessState", "readinessState")) {
            assertThat(health.path("components").path(component).path("status").asString()).isEqualTo("UP");
        }
        // tanpa detail internal (versi DB, query validasi, disk)
        assertThat(response.body()).doesNotContain("\"details\"").doesNotContain("PostgreSQL").doesNotContain("diskSpace");
    }

    @Test
    void sensitiveActuatorEndpointsShouldNotBeExposed() throws Exception {
        assertThat(get("/actuator/env", null).statusCode()).isEqualTo(404);
        assertThat(get("/actuator/heapdump", null).statusCode()).isEqualTo(404);
    }

    private HttpResponse<String> get(String path, String correlationId) throws Exception {
        return get(path, correlationId, null);
    }

    /** GET JSON, body dipadatkan agar mudah di-assert. */
    private String json(String path) throws Exception {
        return compact(get(path, null, JSON_ACCEPT).body());
    }

    private static String compact(String json) {
        return JSON.readTree(json).toString();
    }

    private HttpResponse<String> get(String path, String correlationId, String accept) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (accept != null) {
            builder.header("Accept", accept);
        }
        if (correlationId != null) {
            builder.header("X-Correlation-Id", correlationId);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
