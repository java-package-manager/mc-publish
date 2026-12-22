package dev.jpm.mcpublish;

import dev.jpm.api.json.Jsonc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * HTTP with the JDK's client: JSON, multipart forms, and errors that say which store refused what.
 */
public final class Http {
    /**
     * The User-Agent of every request; Modrinth requires one that names the client.
     */
    public static final String USER_AGENT = "java-package-manager/mc-publish/" + Main.VERSION;

    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .proxy(ProxySelector.getDefault())
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    /**
     * A response.
     *
     * @param status its status code
     * @param body its body as text
     */
    public record Response(int status, String body) {
        /**
         * @return whether the status is 2xx
         */
        public boolean ok() {
            return status / 100 == 2;
        }

        /**
         * @return the body parsed as JSON; an object as a map
         */
        @SuppressWarnings("unchecked")
        public Map<String, Object> json() {
            try {
                Object v = Jsonc.parse(body);
                if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
            } catch (Jsonc.ParseException ignored) {
                return Map.of();
            }
            return Map.of();
        }

        /**
         * @return the body parsed as JSON, whatever it is
         */
        public Object jsonValue() {
            try {
                return Jsonc.parse(body);
            } catch (Jsonc.ParseException e) {
                throw new McPublishException("Expected JSON, got: " + abbreviate(body));
            }
        }

        /**
         * @param what what the request was for, as in "Modrinth refused the upload"
         * @return this response, when it is 2xx
         */
        public Response expect(String what) {
            if (ok()) return this;
            String hint = status == 401 || status == 403 ? " (check the token)" : "";
            throw new McPublishException(
                    what + ": HTTP " + status + hint + (body.isBlank() ? "" : "\n" + abbreviate(body.strip())));
        }
    }

    static String abbreviate(String s) {
        return s.length() > 2000 ? s.substring(0, 2000) + "…" : s;
    }

    /**
     * @param url a URL
     * @return a request to it with the User-Agent set
     */
    public static HttpRequest.Builder request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(10)).header("User-Agent", USER_AGENT);
    }

    /**
     * Sends a request.
     *
     * @param request the request
     * @return its response
     */
    public Response send(HttpRequest request) {
        try {
            HttpResponse<String> r = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(r.statusCode(), r.body() == null ? "" : r.body());
        } catch (IOException e) {
            throw new McPublishException(request.method() + " " + request.uri() + " failed: " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new McPublishException("Interrupted");
        }
    }

    /**
     * @param value a map, list, string, number or boolean
     * @return a body that sends it as JSON
     */
    public static HttpRequest.BodyPublisher json(Object value) {
        return HttpRequest.BodyPublishers.ofString(Jsonc.write(value), StandardCharsets.UTF_8);
    }

    /**
     * A multipart/form-data body, built in memory (plugin jars are small).
     */
    public static final class Multipart {
        private final String boundary = "mc-publish-" + UUID.randomUUID();
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        /**
         * Adds a text part.
         *
         * @param name the part's name
         * @param contentType its content type
         * @param text its content
         * @return this
         */
        public Multipart text(String name, String contentType, String text) {
            head("Content-Disposition: form-data; name=\"" + name + "\"", contentType);
            out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
            out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
            return this;
        }

        /**
         * Adds a JSON part.
         *
         * @param name the part's name
         * @param value what it holds
         * @return this
         */
        public Multipart json(String name, Object value) {
            return text(name, "application/json", Jsonc.write(value));
        }

        /**
         * Adds a file part.
         *
         * @param name the part's name
         * @param file the file, sent with its file name
         * @return this
         */
        public Multipart file(String name, Path file) {
            head(
                    "Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + file.getFileName() + "\"",
                    "application/java-archive");
            try {
                out.writeBytes(Files.readAllBytes(file));
            } catch (IOException e) {
                throw new McPublishException("Cannot read " + file + ": " + e.getMessage());
            }
            out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
            return this;
        }

        private void head(String disposition, String contentType) {
            out.writeBytes(
                    ("--" + boundary + "\r\n" + disposition + "\r\nContent-Type: " + contentType + "\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
        }

        /**
         * @return the Content-Type header's value
         */
        public String contentType() {
            return "multipart/form-data; boundary=" + boundary;
        }

        /**
         * @return the body, with the closing boundary
         */
        public HttpRequest.BodyPublisher body() {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            all.writeBytes(out.toByteArray());
            all.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            return HttpRequest.BodyPublishers.ofByteArray(all.toByteArray());
        }
    }
}
