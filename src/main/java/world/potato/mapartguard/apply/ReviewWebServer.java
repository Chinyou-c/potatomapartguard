package world.potato.mapartguard.apply;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import world.potato.mapartguard.Settings;
import world.potato.mapartguard.archive.ArchiveService;
import world.potato.mapartguard.db.Database;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.render.RenderService;

public final class ReviewWebServer implements AutoCloseable {
    private static final Gson JSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();
    private static final Pattern APPLICATION = Pattern.compile("/api/applications/([1-9][0-9]{0,17})(?:/([a-z]+))?");
    private static final Pattern RESTORE = Pattern.compile("/api/archive/([1-9][0-9]{0,17})/restore");
    private static final Set<String> STATES = Set.of("pending", "approved", "rejected", "destroyed", "unlocked");
    private static final int BODY_LIMIT = 8192;
    private final HttpServer server;
    private final java.util.concurrent.ExecutorService workers = Executors.newFixedThreadPool(
            4, Thread.ofPlatform().daemon().name("pmag-http-", 0).factory());
    private final Settings.Web settings;
    private final Database database;
    private final ReviewService reviews;
    private final RenderService renderer;
    private final ArchiveService archives;
    private final Logger logger;

    public ReviewWebServer(Settings.Web settings, Database database, ReviewService reviews, RenderService renderer, ArchiveService archives,
                           Logger logger) throws IOException {
        this.settings = settings;
        this.database = database;
        this.reviews = reviews;
        this.renderer = renderer;
        this.archives = archives;
        this.logger = logger;
        server = HttpServer.create(new InetSocketAddress(settings.bind(), settings.port()), 32);
        server.setExecutor(workers);
        server.createContext("/", this::handle);
        server.start();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; "
                    + "img-src 'self' blob:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
            try {
                route(exchange);
            } catch (BadRequest bad) {
                error(exchange, bad.code, bad.getMessage());
            } catch (TimeoutException timeout) {
                error(exchange, 503, "服务器处理超时，请刷新后查看状态。");
            } catch (IOException disconnected) {
                throw disconnected;
            } catch (Exception failure) {
                logger.log(Level.WARNING, "Could not handle a map art review request", failure);
                error(exchange, 500, "服务器无法处理该请求。");
            }
        }
    }

    private void route(HttpExchange exchange) throws Exception {
        String path = exchange.getRequestURI().getRawPath();
        String method = exchange.getRequestMethod();
        if (path.equals("/favicon.ico")) {
            method(exchange, method, "GET");
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        if (path.equals("/app.js") || path.equals("/style.css")) {
            method(exchange, method, "GET");
            resource(exchange, path.equals("/app.js") ? "app.js" : "style.css",
                    path.equals("/app.js") ? "text/javascript" : "text/css");
            return;
        }
        var parameters = query(exchange.getRequestURI().getRawQuery());
        var match = APPLICATION.matcher(path);
        boolean detail = match.matches();
        boolean signedImage = detail && "image".equals(match.group(2)) && method.equals("GET")
                && imageAuthorized(Long.parseLong(match.group(1)), parameters);
        if (!signedImage && !authorized(exchange, parameters)) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"PotatoMapArtGuard\"");
            error(exchange, 401, "需要审核服务认证。");
            return;
        }
        switch (path) {
            case "/" -> {
                method(exchange, method, "GET");
                resource(exchange, "index.html", "text/html");
            }
            case "/api/health" -> {
                method(exchange, method, "GET");
                json(exchange, 200, Map.of("status", "ok"));
            }
            case "/api/applications" -> {
                method(exchange, method, "GET");
                String state = parameters.get("status");
                if (state != null && !STATES.contains(state)) throw new BadRequest(400, "申请状态无效。");
                List<Application> entries = database.applications().reversed();
                json(exchange, 200, entries.stream().filter(app -> state == null || app.status().equals(state)).toList());
            }
            case "/api/archive" -> {
                method(exchange, method, "GET");
                String filter = parameters.get("map_id");
                Integer id = null;
                if (filter != null) {
                    try { id = Integer.valueOf(filter); } catch (NumberFormatException invalid) { throw new BadRequest(400, "地图编号无效。"); }
                    if (id < 0) throw new BadRequest(400, "地图编号无效。");
                }
                json(exchange, 200, archives.list(id).get(10, TimeUnit.SECONDS));
            }
            default -> {
                var archive = RESTORE.matcher(path);
                if (archive.matches()) {
                    archiveRoute(exchange, method, Long.parseLong(archive.group(1)));
                    return;
                }
                if (!detail) throw new BadRequest(404, "未找到该接口。");
                long id = Long.parseLong(match.group(1));
                Application application = database.application(id);
                if (application == null) throw new BadRequest(404, "未找到该申请。");
                appRoute(exchange, method, application, match.group(2));
            }
        }
    }

    private void appRoute(HttpExchange exchange, String method, Application app, String action) throws Exception {
        if (action == null) {
            method(exchange, method, "GET");
            json(exchange, 200, app);
            return;
        }
        switch (action) {
            case "image", "thumb" -> {
                method(exchange, method, "GET");
                image(exchange, app, action.equals("thumb"));
            }
            case "approve", "reject", "unlock" -> {
                method(exchange, method, "POST");
                if (!action.equals("unlock") && !app.preview().ready()) {
                    throw new BadRequest(409, "预览尚未生成，请等候渲染或重试。");
                }
                var payload = body(exchange);
                String note = note(payload, action.equals("reject") ? "reason" : "note");
                String state = switch (action) {
                    case "approve" -> "approved";
                    case "reject" -> "rejected";
                    default -> "unlocked";
                };
                String reviewer = exchange.getRequestHeaders().getFirst("X-PMag-Reviewer");
                if (reviewer == null || !reviewer.matches("[A-Za-z0-9_.-]{1,32}")) reviewer = "Web API";
                Application changed = reviews.review(app.id(), state, reviewer, note, !action.equals("unlock"))
                        .get(10, TimeUnit.SECONDS);
                if (changed == null) throw new BadRequest(409, "当前状态不允许此操作，请刷新申请。");
                logger.info("Review #" + app.id() + " changed to " + state + " via Web API");
                json(exchange, 200, changed);
            }
            case "cancel" -> {
                method(exchange, method, "POST");
                body(exchange);
                if (!database.cancelPending(app.id()).get(10, TimeUnit.SECONDS)) {
                    throw new BadRequest(409, "只有待审核且未在销毁中的申请可以撤销，请刷新申请。");
                }
                renderer.discardPreview(app.id());
                logger.info("Review #" + app.id() + " cancelled via Web API");
                json(exchange, 200, Map.of("status", "cancelled"));
            }
            case "render" -> {
                method(exchange, method, "POST");
                body(exchange);
                if (!renderer.request(app)) throw new BadRequest(409, "申请已在渲染队列中。");
                json(exchange, 202, Map.of("status", "queued"));
            }
            case "destroy" -> {
                if (method.equals("GET")) {
                    operation(exchange, "destroy", app.id());
                    return;
                }
                method(exchange, method, "POST");
                if (!"DESTROY".equals(note(body(exchange), "confirm"))) {
                    throw new BadRequest(400, "请输入 DESTROY 确认销毁。");
                }
                if (!app.protects()) throw new BadRequest(409, "当前申请状态无法销毁。");
                startOperation(exchange, "destroy", app.id(), () -> archives.destroy(app.id()));
            }
            default -> throw new BadRequest(404, "未找到该接口。");
        }
    }

    private void archiveRoute(HttpExchange exchange, String method, long archive) throws Exception {
        if (method.equals("GET")) {
            operation(exchange, "restore", archive);
            return;
        }
        method(exchange, method, "POST");
        body(exchange);
        startOperation(exchange, "restore", archive, () -> archives.restore(archive));
    }

    private void startOperation(HttpExchange exchange, String action, long id,
                                java.util.function.Supplier<java.util.concurrent.CompletableFuture<ArchiveService.Result>> work)
            throws IOException, BadRequest {
        var previous = archives.operation(action, id);
        if (previous != null && previous.state().equals("running")) throw new BadRequest(409, "任务正在执行。");
        var job = work.get();
        if (job.isCompletedExceptionally()) {
            try { job.join(); } catch (java.util.concurrent.CompletionException failure) {
                throw new BadRequest(409, ArchiveService.message(failure));
            }
        }
        json(exchange, 202, Map.of("state", "running"));
    }

    private void operation(HttpExchange exchange, String action, long id) throws IOException, BadRequest {
        var result = archives.operation(action, id);
        if (result == null) throw new BadRequest(404, "没有该任务的执行记录。");
        json(exchange, 200, result);
    }

    private void image(HttpExchange exchange, Application app, boolean thumbnail) throws IOException, BadRequest {
        var preview = app.preview();
        String expected = app.id() + (thumbnail ? ".thumb.png" : ".png");
        if (!preview.ready() || !expected.equals(thumbnail ? preview.thumbnail() : preview.image())) {
            throw new BadRequest(404, "预览图片尚未生成。");
        }
        Path file = renderer.directory().resolve(expected);
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new BadRequest(404, "预览图片不存在，请重新渲染。");
        }
        Path real = file.toRealPath();
        if (!real.getParent().equals(renderer.directory())) throw new BadRequest(404, "预览图片不存在。");
        exchange.getResponseHeaders().set("Content-Type", "image/png");
        try (var input = Files.newInputStream(real, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            exchange.sendResponseHeaders(200, 0);
            input.transferTo(exchange.getResponseBody());
        }
    }

    private boolean authorized(HttpExchange exchange, Map<String, String> parameters) {
        String value = exchange.getRequestHeaders().getFirst("Authorization");
        if (value != null) {
            return value.regionMatches(true, 0, "Bearer ", 0, 7) && WebAuth.matches(settings.token(), value.substring(7));
        }
        return settings.legacyQueryAuth() && WebAuth.matches(settings.token(), parameters.get("token"));
    }

    private boolean imageAuthorized(long id, Map<String, String> parameters) {
        if (settings.token().isBlank() || !parameters.containsKey("signature")) return false;
        try {
            long expires = Long.parseLong(parameters.getOrDefault("expires", ""));
            return expires >= Instant.now().getEpochSecond()
                    && WebAuth.matches(WebAuth.imageSignature(settings.token(), id, expires), parameters.get("signature"));
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private Map<String, String> query(String raw) throws BadRequest {
        var query = new HashMap<String, String>();
        if (raw == null) return query;
        try {
            for (String parameter : raw.split("&")) {
                String[] pair = parameter.split("=", 2);
                String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
                String value = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
                if (query.putIfAbsent(key, value) != null) throw new BadRequest(400, "查询参数重复。");
            }
        } catch (IllegalArgumentException invalid) {
            throw new BadRequest(400, "查询参数无效。");
        }
        return query;
    }

    private JsonObject body(HttpExchange exchange) throws IOException, BadRequest {
        byte[] bytes = exchange.getRequestBody().readNBytes(BODY_LIMIT + 1);
        if (bytes.length > BODY_LIMIT) throw new BadRequest(413, "请求内容过长。");
        if (bytes.length == 0) return new JsonObject();
        try {
            JsonObject parsed = JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), JsonObject.class);
            if (parsed == null) throw new BadRequest(400, "请求内容必须是 JSON 对象。");
            return parsed;
        } catch (JsonParseException invalid) {
            throw new BadRequest(400, "请求内容必须是 JSON 对象。");
        }
    }

    private String note(JsonObject body, String key) throws BadRequest {
        var value = body.get(key);
        if (value == null || value.isJsonNull()) return null;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new BadRequest(400, "审核备注必须是文本。");
        }
        String note = value.getAsString().strip();
        if (note.length() > 1000) throw new BadRequest(400, "审核备注不能超过 1000 字。");
        return note.isEmpty() ? null : note;
    }

    private void method(HttpExchange exchange, String request, String allowed) throws BadRequest {
        if (!request.equals(allowed)) {
            exchange.getResponseHeaders().set("Allow", allowed);
            throw new BadRequest(405, "请求方法不受支持。");
        }
    }

    private void resource(HttpExchange exchange, String name, String media) throws IOException, BadRequest {
        try (var input = ReviewWebServer.class.getResourceAsStream("/web/" + name)) {
            if (input == null) throw new BadRequest(404, "未找到该页面。");
            send(exchange, 200, media, input.readAllBytes());
        }
    }

    private void error(HttpExchange exchange, int status, String message) throws IOException {
        json(exchange, status, Map.of("error", message));
    }

    private void json(HttpExchange exchange, int status, Object data) throws IOException {
        send(exchange, status, "application/json", JSON.toJson(data).getBytes(StandardCharsets.UTF_8));
    }

    private void send(HttpExchange exchange, int status, String media, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", media + "; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static final class BadRequest extends Exception {
        private final int code;

        private BadRequest(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
    }
}
