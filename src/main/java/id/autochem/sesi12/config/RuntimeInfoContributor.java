package id.autochem.sesi12.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Created by IntelliJ IDEA.
 * Project : belajar-sesi12
 * User: hendisantika
 * Email: hendisantika@gmail.com
 * Telegram : @hendisantika34
 * Link : s.id/hendisantika
 * Date: 11/12/26
 * Time: 13.35
 * <p>
 * Menambah ke {@code /actuator/info}:
 * <ul>
 *   <li>{@code git}: commit & branch dari build-arg CI ({@code REVISION}, {@code BRANCH}) yang ditanam di image
 *       sebagai env {@code GIT_COMMIT} / {@code GIT_BRANCH} (tanpa folder .git / plugin di build image)</li>
 *   <li>{@code spring-boot.version}</li>
 *   <li>{@code jvm}: tipe JVM (HotSpot / OpenJ9 / GraalVM), nama, vendor, mode & garbage collector aktif</li>
 * </ul>
 */
@Component
public class RuntimeInfoContributor implements InfoContributor {

    private static final String UNKNOWN = "unknown";
    private static final int ABBREV_LENGTH = 7;

    private final String commit;
    private final String branch;

    public RuntimeInfoContributor(@Value("${GIT_COMMIT:}") String commit,
                                  @Value("${GIT_BRANCH:}") String branch) {
        this.commit = StringUtils.hasText(commit) ? commit.trim() : UNKNOWN;
        this.branch = StringUtils.hasText(branch) ? branch.trim() : UNKNOWN;
    }

    @Override
    public void contribute(Info.Builder builder) {
        Map<String, Object> commitInfo = new LinkedHashMap<>();
        commitInfo.put("id", commit);
        commitInfo.put("idAbbrev", commit.length() > ABBREV_LENGTH && !UNKNOWN.equals(commit)
                ? commit.substring(0, ABBREV_LENGTH) : commit);
        builder.withDetail("git", Map.of("branch", branch, "commit", commitInfo));

        builder.withDetail("spring-boot", Map.of("version", String.valueOf(SpringBootVersion.getVersion())));

        String vmName = System.getProperty("java.vm.name", "");
        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("type", jvmType(vmName));
        jvm.put("name", vmName);
        jvm.put("vendor", System.getProperty("java.vm.vendor", ""));
        jvm.put("version", System.getProperty("java.vm.version", ""));
        jvm.put("mode", System.getProperty("java.vm.info", ""));
        jvm.put("garbageCollectors", ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(GarbageCollectorMXBean::getName)
                .toList());
        builder.withDetail("jvm", jvm);
    }

    static String jvmType(String vmName) {
        String name = vmName.toLowerCase();
        for (Map.Entry<String, String> type : List.of(
                Map.entry("openj9", "OpenJ9"),
                Map.entry("substrate", "GraalVM Native Image"),
                Map.entry("graalvm", "GraalVM"),
                Map.entry("hotspot", "HotSpot"),
                Map.entry("server vm", "HotSpot"),
                Map.entry("client vm", "HotSpot"))) {
            if (name.contains(type.getKey())) {
                return type.getValue();
            }
        }
        return vmName.isBlank() ? UNKNOWN : vmName;
    }
}
