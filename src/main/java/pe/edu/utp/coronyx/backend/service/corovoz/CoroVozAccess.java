package pe.edu.utp.coronyx.backend.service.corovoz;

import org.springframework.security.access.AccessDeniedException;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public final class CoroVozAccess {
    private static final Set<String> STAFF = Set.of("ODONTOLOGO", "RECEPCIONISTA", "ADMIN_CLINICA");
    private record Article(Set<String> roles, String route) {}
    private static final Map<String, Article> ARTICLES = loadArticles();

    private CoroVozAccess() {}

    public static void requireSession(UserPrincipal principal) {
        if (principal == null || !principal.hasOperativeClinic() || !isStaff(principal.getRol()))
            throw new AccessDeniedException("Sesión no autorizada para COROVOZ");
    }

    private static boolean isStaff(String role) {
        return role != null && STAFF.contains(role);
    }

    public static boolean canUseIntent(String intent, String role) {
        if (!isStaff(role) || intent == null) return false;
        Article article = ARTICLES.get(intent);
        return article != null && article.roles().contains(role);
    }

    static boolean canNavigate(String intent, String route, String role) {
        if ("UNKNOWN".equals(intent)) return isStaff(role) && "".equals(route);
        return canUseIntent(intent, role) && ARTICLES.get(intent).route().equals(route);
    }

    // Spring and the Python classifier read the same intent permissions and destinations.
    private static Map<String, Article> loadArticles() {
        var resource = CoroVozAccess.class.getResourceAsStream("/corovoz/knowledge.tsv");
        if (resource == null) throw new IllegalStateException("Falta el catálogo de CoroVoz");
        var articles = new HashMap<String, Article>();
        try (var reader = new BufferedReader(new InputStreamReader(resource, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] fields = line.split("\\|", 6);
                if (fields.length != 6) throw new IllegalStateException("Artículo de CoroVoz incompleto");
                Set<String> roles = "*".equals(fields[1]) ? STAFF : Set.of(fields[1].split(","));
                if (!STAFF.containsAll(roles) || articles.putIfAbsent(fields[0], new Article(roles, fields[2])) != null)
                    throw new IllegalStateException("Artículo de CoroVoz inválido: " + fields[0]);
            }
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo leer el catálogo de CoroVoz", e);
        }
        return Map.copyOf(articles);
    }
}
