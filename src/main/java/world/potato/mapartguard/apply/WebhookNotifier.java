package world.potato.mapartguard.apply;

import com.google.gson.Gson;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import world.potato.mapartguard.PotatoMapArtGuard;
import world.potato.mapartguard.region.Application;

public final class WebhookNotifier implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private static final int[] RETRY_SECONDS = {5, 10, 30};
    private static final long MAX_INLINE_IMAGE = 8 * 1024 * 1024;
    private final PotatoMapArtGuard plugin;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final java.util.concurrent.ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("pmag-webhook").factory());

    public WebhookNotifier(PotatoMapArtGuard plugin) {
        this.plugin = plugin;
    }

    public void previewReady(Application app, Path directory) {
        if (app == null || !app.status().equals("pending") || retries.isShutdown()) return;
        var settings = plugin.settings();
        var config = settings.webhook();
        if (config.url().isBlank()) return;
        if (config.secret().isBlank()) {
            plugin.getLogger().warning("QQ webhook has a URL but no signing secret");
            return;
        }
        try {
            var bounds = app.bounds();
            var payload = new LinkedHashMap<String, Object>();
            payload.put("type", "mapart_review");
            payload.put("application_id", app.id());
            payload.put("applicant", app.applicantName());
            payload.put("applicant_uuid", app.owner().toString());
            payload.put("world", app.world());
            payload.put("region", Map.of("min_x", bounds.minX(), "min_z", bounds.minZ(),
                    "max_x", bounds.maxX(), "max_z", bounds.maxZ()));
            payload.put("applied_at", Instant.ofEpochMilli(app.appliedAt()).toString());
            if (settings.web().enabled()) {
                long expires = Instant.now().plus(Duration.ofDays(1)).getEpochSecond();
                payload.put("image_url", settings.web().baseUrl() + "/api/applications/" + app.id() + "/image?expires="
                        + expires + "&signature=" + WebAuth.imageSignature(settings.web().token(), app.id(), expires));
            }
            if (config.includeImage()) {
                Path file = directory.resolve(app.preview().image());
                if (Files.size(file) <= MAX_INLINE_IMAGE) {
                    payload.put("image_base64", "data:image/png;base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(file)));
                } else {
                    plugin.getLogger().warning("QQ webhook image for #" + app.id() + " exceeded 8 MiB");
                }
            }
            byte[] body = JSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
            var request = HttpRequest.newBuilder(URI.create(config.url())).timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("X-PMag-Signature", WebAuth.sign(config.secret(), body))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            send(app.id(), request, 0);
        } catch (IOException | RuntimeException error) {
            plugin.getLogger().warning("Could not prepare QQ webhook for #" + app.id() + " (" + error.getClass().getSimpleName() + ")");
        }
    }

    private void send(long id, HttpRequest request, int attempt) {
        if (retries.isShutdown()) return;
        client.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((response, failure) -> {
            if (failure == null && response.statusCode() >= 200 && response.statusCode() < 300) return;
            if (attempt == RETRY_SECONDS.length) {
                plugin.getLogger().warning("QQ webhook delivery exhausted retries for #" + id);
                return;
            }
            try {
                retries.schedule(() -> send(id, request, attempt + 1), RETRY_SECONDS[attempt], TimeUnit.SECONDS);
            } catch (RejectedExecutionException closed) {
                // Plugin shutdown stops pending retries.
            }
        });
    }

    @Override
    public void close() {
        retries.shutdownNow();
        client.shutdownNow();
    }
}
