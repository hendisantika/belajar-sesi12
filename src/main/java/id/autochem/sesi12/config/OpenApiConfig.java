package id.autochem.sesi12.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Created by IntelliJ IDEA.
 * Project : belajar-sesi12
 * User: hendisantika
 * Email: hendisantika@gmail.com
 * Telegram : @hendisantika34
 * Link : s.id/hendisantika
 * Date: 11/12/26
 * Time: 09.45
 * <p>
 * Metadata OpenAPI untuk Swagger UI ({@code /swagger-ui/index.html}).
 * Server URL relatif ("/") agar "Try it out" tetap benar di belakang gateway
 * (mis. diakses lewat port 8080 nginx, bukan port aplikasi).
 */
@Configuration
public class OpenApiConfig {

    /**
     * Versi = {@code app.version} (GitHub run number image, dari env {@code APP_VERSION});
     * bila kosong (jalan dari IDE) fallback ke versi build Maven.
     */
    @Bean
    OpenAPI bookServiceOpenApi(@Value("${app.version:}") String appVersion,
                               ObjectProvider<BuildProperties> buildProperties) {
        String version = !appVersion.isBlank()
                ? appVersion
                : buildProperties.stream().map(BuildProperties::getVersion).findFirst().orElse("dev");
        return new OpenAPI()
                .info(new Info()
                        .title("Book Service API")
                        .version(version)
                        .description("Book REST API - Sesi 12: Docker, CI/CD & Production Observability. "
                                + "Kirim header X-Correlation-Id untuk menelusuri request di log.")
                        .contact(new Contact().name("hendisantika").url("https://s.id/hendisantika"))
                        .license(new License().name("Apache 2.0").url("https://www.apache.org/licenses/LICENSE-2.0")))
                .servers(List.of(new Server().url("/").description("Server saat ini (lewat gateway)")));
    }
}
