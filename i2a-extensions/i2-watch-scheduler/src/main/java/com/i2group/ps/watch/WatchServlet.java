package com.i2group.ps.watch;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The API that the Watches web client plug-in uses. Every request acts for the signed-in user, who can see and
 * change only their own watches.
 *
 * <pre>
 * GET    /api/services/watch/config         enabled connectors and limits
 * GET    /api/services/watch/watches        the user's watches, with their latest run
 * GET    /api/services/watch/watches/{id}   one watch, with its recent runs
 * POST   /api/services/watch/preview        run a query as the user and count the results
 * POST   /api/services/watch/watches        create a watch and record its starting point
 * PATCH  /api/services/watch/watches/{id}   edit settings, pause or resume
 * DELETE /api/services/watch/watches/{id}   delete
 * </pre>
 *
 * <p>The i2 Analyze web application requires authentication for everything under /api/*.
 */
@WebServlet(name = "WatchServlet", urlPatterns = "/api/services/watch/*")
public final class WatchServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private static final Logger LOGGER = Logger.getLogger(WatchServlet.class.getName());
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int MAX_SESSION_BODY_BYTES = 20 * 1024 * 1024;
    private static final int RUN_HISTORY_LIMIT = 20;

    private final transient ObjectMapper mapper = new ObjectMapper();
    private transient WatchSettings settings;
    private transient WatchRepository repository;
    private transient WatchRunner runner;
    private transient HttpClient httpClient;

    @Override
    public void init() throws ServletException {
        try {
            settings = WatchSettings.load();
            repository = new WatchRepository(InfoStore.lookupDataSource());
        } catch (final RuntimeException ex) {
            throw new ServletException("The watch API could not start: " + ex.getMessage(), ex);
        }
        httpClient = WatchHttp.newClient(settings);
        runner = new WatchRunner(repository, settings, new Fingerprinter(mapper),
                (userId, title, message) -> {
                    throw new IllegalStateException("Alerts are sent only by the scheduled task.");
                },
                new WatchRunner.Log() {
                    @Override
                    public void info(final String message) {
                        LOGGER.fine(message);
                    }

                    @Override
                    public void warn(final String message, final Throwable cause) {
                        LOGGER.log(Level.WARNING, message, cause);
                    }
                });
    }

    @Override
    protected void service(final HttpServletRequest request, final HttpServletResponse response)
            throws IOException {
        final Principal principal = request.getUserPrincipal();
        if (principal == null) {
            sendError(response, HttpServletResponse.SC_UNAUTHORIZED, "Sign in to use watches.");
            return;
        }
        final String user = principal.getName();
        final String[] path = splitPath(request.getPathInfo());
        final String method = request.getMethod();
        try {
            if (!"GET".equals(method) && !isJson(request)) {
                sendError(response, HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE, "Send JSON.");
                return;
            }
            if (path.length == 2 && "alerts".equals(path[0]) && "unseen".equals(path[1])
                    && "GET".equals(method)) {
                getUnseenAlertCount(response, user);
            } else if (path.length == 1 && "config".equals(path[0]) && "GET".equals(method)) {
                getConfig(response);
            } else if (path.length == 2 && "session".equals(path[0]) && "claim".equals(path[1])
                    && "POST".equals(method)) {
                claimSessionWatch(response, user);
            } else if (path.length == 2 && "session".equals(path[0]) && "complete".equals(path[1])
                    && "POST".equals(method)) {
                completeSessionWatch(request, response, user);
            } else if (path.length == 2 && "session".equals(path[0]) && "fail".equals(path[1])
                    && "POST".equals(method)) {
                failSessionWatch(request, response, user);
            } else if (path.length == 1 && "preview".equals(path[0]) && "POST".equals(method)) {
                preview(request, response, user);
            } else if (path.length == 1 && "watches".equals(path[0]) && "GET".equals(method)) {
                listWatches(response, user);
            } else if (path.length == 1 && "watches".equals(path[0]) && "POST".equals(method)) {
                createWatch(request, response, user);
            } else if (path.length == 3 && "watches".equals(path[0]) && "seen".equals(path[2])
                    && "POST".equals(method)) {
                markWatchAlertsSeen(response, user, path[1]);
            } else if (path.length == 2 && "watches".equals(path[0]) && "GET".equals(method)) {
                getWatch(response, user, path[1]);
            } else if (path.length == 2 && "watches".equals(path[0]) && "PATCH".equals(method)) {
                updateWatch(request, response, user, path[1]);
            } else if (path.length == 2 && "watches".equals(path[0]) && "DELETE".equals(method)) {
                if (repository.delete(path[1], user)) {
                    response.setStatus(HttpServletResponse.SC_NO_CONTENT);
                } else {
                    sendError(response, HttpServletResponse.SC_NOT_FOUND, "Watch not found.");
                }
            } else {
                sendError(response, HttpServletResponse.SC_NOT_FOUND, "Not found.");
            }
        } catch (final WatchRepository.SessionLeaseException ex) {
            sendError(response, HttpServletResponse.SC_CONFLICT, ex.getMessage());
        } catch (final IllegalArgumentException ex) {
            sendError(response, HttpServletResponse.SC_BAD_REQUEST, ex.getMessage());
        } catch (final SQLException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Watch API request failed.", ex);
            sendError(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "The watch could not be read or saved. Try again later.");
        }
    }

    private void getConfig(final HttpServletResponse response) throws IOException {
        final ObjectNode body = mapper.createObjectNode();
        final ArrayNode connectors = body.putArray("connectorIds");
        settings.enabledConnectorIds().stream().sorted().forEach(connectors::add);
        final ObjectNode modes = body.putObject("connectorModes");
        settings.connectorExecutionModes().forEach((id, mode) -> modes.put(id, mode.name()));
        body.put("minIntervalMinutes", settings.minIntervalMinutes());
        body.put("maxRecords", settings.maxRecords());
        sendJson(response, HttpServletResponse.SC_OK, body);
    }

    private void getUnseenAlertCount(final HttpServletResponse response, final String user)
            throws IOException, SQLException {
        final ObjectNode body = mapper.createObjectNode();
        body.put("count", repository.unseenAlertCount(user));
        sendJson(response, HttpServletResponse.SC_OK, body);
    }

    private void markWatchAlertsSeen(final HttpServletResponse response, final String user, final String id)
            throws IOException, SQLException {
        if (repository.findForOwner(id, user).isEmpty()) {
            sendError(response, HttpServletResponse.SC_NOT_FOUND, "Watch not found.");
            return;
        }
        repository.markAlertsSeen(id, user, Instant.now());
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    private void claimSessionWatch(final HttpServletResponse response, final String user)
            throws IOException, SQLException {
        final WatchRepository.SessionClaim claim = repository.claimSessionWatch(user, Instant.now());
        if (claim == null) {
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }
        final ObjectNode body = mapper.createObjectNode();
        body.set("watch", watchJson(claim.watch()));
        body.put("leaseToken", claim.leaseToken());
        sendJson(response, HttpServletResponse.SC_OK, body);
    }

    private void completeSessionWatch(final HttpServletRequest request, final HttpServletResponse response,
            final String user) throws IOException, SQLException {
        final JsonNode body = readBody(request, MAX_SESSION_BODY_BYTES);
        final String watchId = WatchRequests.requiredText(body, "watchId", "Watch");
        final String leaseToken = WatchRequests.requiredText(body, "leaseToken", "Session lease");
        final JsonNode results = sessionResults(body.path("sessionResults"));
        final Watch watch = repository.findForOwner(watchId, user)
                .orElseThrow(() -> new IllegalArgumentException("Watch not found."));
        if (watch.executionMode() != Watch.ExecutionMode.SESSION) {
            throw new IllegalArgumentException("This watch does not use session monitoring.");
        }
        final Map<String, String> fingerprints = new Fingerprinter(mapper)
                .fingerprint(results, settings.excludedProperties(watch.connectorId()));
        final WatchRun run = repository.completeSessionCheck(watchId, user, leaseToken, fingerprints, Instant.now());
        sendJson(response, HttpServletResponse.SC_OK, runJson(run));
    }

    private void failSessionWatch(final HttpServletRequest request, final HttpServletResponse response,
            final String user) throws IOException, SQLException {
        final JsonNode body = readBody(request);
        final String watchId = WatchRequests.requiredText(body, "watchId", "Watch");
        final String leaseToken = WatchRequests.requiredText(body, "leaseToken", "Session lease");
        final String message = WatchRequests.requiredText(body, "error", "Failure");
        repository.failSessionCheck(watchId, user, leaseToken, message, Instant.now());
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    private void preview(final HttpServletRequest request, final HttpServletResponse response, final String user)
            throws IOException, SQLException {
        final JsonNode requestBody = readBody(request, MAX_SESSION_BODY_BYTES);
        final WatchRequests.Query query = WatchRequests.parseQuery(requestBody, settings, mapper);
        final WatchRepository.UserInfo userInfo = requireUser(user);
        final Instant at = Instant.now();
        try {
            final JsonNode result;
            if (settings.executionMode(query.connectorId()) == Watch.ExecutionMode.SESSION) {
                result = sessionResults(requestBody.path("sessionResults"));
            } else {
                result = newClient().acquire(query.connectorId(), query.serviceId(), query.payload(),
                        user, userInfo.displayName());
            }
            final ObjectNode body = mapper.createObjectNode();
            body.put("recordCount", Fingerprinter.recordCount(result));
            body.put("entityCount", result.path("entities").size());
            body.put("linkCount", result.path("links").size());
            body.put("at", at.toString());
            sendJson(response, HttpServletResponse.SC_OK, body);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            sendError(response, HttpServletResponse.SC_BAD_GATEWAY, "The preview was interrupted.");
        } catch (final IOException | IllegalStateException ex) {
            sendError(response, HttpServletResponse.SC_BAD_GATEWAY, "The connector query failed: " + ex.getMessage());
        }
    }

    private void listWatches(final HttpServletResponse response, final String user) throws IOException,
            SQLException {
        final ObjectNode body = mapper.createObjectNode();
        final ArrayNode watches = body.putArray("watches");
        for (final WatchRepository.WatchSummary summary : repository.listForOwner(user)) {
            final ObjectNode node = watchJson(summary.watch());
            node.set("lastRun", summary.lastRun() == null ? null : runJson(summary.lastRun()));
            node.put("unseenAlertCount", summary.unseenAlertCount());
            watches.add(node);
        }
        sendJson(response, HttpServletResponse.SC_OK, body);
    }

    private void getWatch(final HttpServletResponse response, final String user, final String id)
            throws IOException, SQLException {
        final Optional<Watch> watch = repository.findForOwner(id, user);
        if (watch.isEmpty()) {
            sendError(response, HttpServletResponse.SC_NOT_FOUND, "Watch not found.");
            return;
        }
        sendJson(response, HttpServletResponse.SC_OK, detailJson(watch.get()));
    }

    private void createWatch(final HttpServletRequest request, final HttpServletResponse response,
            final String user) throws IOException, SQLException {
        final JsonNode body = readBody(request, MAX_SESSION_BODY_BYTES);
        final WatchRepository.UserInfo userInfo = requireUser(user);
        final Instant now = Instant.now();
        final Watch watch = WatchRequests.parseNewWatch(body, settings, mapper, user, userInfo, now);

        // Run the query before saving, so that a watch that cannot run is never created.
        final Map<String, String> fingerprints;
        try {
            if (watch.executionMode() == Watch.ExecutionMode.SESSION) {
                fingerprints = new Fingerprinter(mapper).fingerprint(
                        sessionResults(body.path("sessionResults")),
                        settings.excludedProperties(watch.connectorId()));
            } else {
                fingerprints = runner.fetch(newClient(), watch);
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            sendError(response, HttpServletResponse.SC_BAD_GATEWAY, "The query was interrupted.");
            return;
        } catch (final Exception ex) {
            sendError(response, HttpServletResponse.SC_BAD_GATEWAY,
                    "The connector query failed, so the watch was not saved: " + WatchRunner.describe(ex));
            return;
        }
        repository.insert(watch);
        repository.recordSuccess(watch.id(), fingerprints, false,
                WatchRun.baseline(now, Instant.now(), fingerprints.size()));
        final Watch saved = repository.findForOwner(watch.id(), user).orElseThrow();
        sendJson(response, HttpServletResponse.SC_CREATED, detailJson(saved));
    }

    private void updateWatch(final HttpServletRequest request, final HttpServletResponse response,
            final String user, final String id) throws IOException, SQLException {
        final Optional<Watch> existing = repository.findForOwner(id, user);
        if (existing.isEmpty()) {
            sendError(response, HttpServletResponse.SC_NOT_FOUND, "Watch not found.");
            return;
        }
        final JsonNode body = readBody(request);
        final Instant now = Instant.now();
        final Watch previous = existing.get();
        Watch updated = WatchRequests.parseWatchUpdate(body, previous, settings, now);
        final boolean scheduleChanged = previous.scheduleType() != updated.scheduleType()
                || previous.scheduleMinutes() != updated.scheduleMinutes()
                || !Objects.equals(previous.summaryTime(), updated.summaryTime())
                || !Objects.equals(previous.timeZone(), updated.timeZone());

        boolean reactivate = false;
        if (previous.status() == Watch.Status.COMPLETE
                && previous.scheduleType() == Watch.ScheduleType.INTERVAL
                && previous.stopRule() == Watch.StopRule.UNTIL_CHANGE
                && updated.stopRule() == Watch.StopRule.CONTINUOUS
                && updated.status() == Watch.Status.COMPLETE) {
            final List<WatchRun> recentRuns = repository.recentRuns(id, 1);
            reactivate = WatchRequests.shouldReactivateAfterEdit(previous, updated,
                    recentRuns.isEmpty() ? null : recentRuns.get(0), now);
        }

        final Watch.Status status = reactivate ? Watch.Status.ACTIVE : updated.status();
        final boolean resumeRequested = body.hasNonNull("status")
                && Watch.Status.ACTIVE.name().equals(body.path("status").asText());
        final boolean scheduleNextRun = status == Watch.Status.ACTIVE
                && (previous.status() != Watch.Status.ACTIVE || scheduleChanged || resumeRequested || reactivate);
        final Instant nextRunAt = scheduleNextRun ? WatchSchedule.nextRunAfter(updated, now) : updated.nextRunAt();
        updated = WatchRequests.withStatusAndNextRun(updated, status, nextRunAt);
        if (!repository.update(id, user, updated)) {
            sendError(response, HttpServletResponse.SC_NOT_FOUND, "Watch not found.");
            return;
        }
        sendJson(response, HttpServletResponse.SC_OK, detailJson(repository.findForOwner(id, user).orElseThrow()));
    }

    private ObjectNode detailJson(final Watch watch) throws SQLException {
        final ObjectNode node = watchJson(watch);
        final ArrayNode runs = node.putArray("runs");
        final List<WatchRun> recent = repository.recentRuns(watch.id(), RUN_HISTORY_LIMIT);
        recent.forEach(run -> runs.add(runJson(run)));
        node.set("lastRun", recent.isEmpty() ? null : runJson(recent.get(0)));
        final Optional<WatchRepository.AlertDeliveryStatus> alertDelivery =
                repository.latestAlertDelivery(watch.id());
        node.put("alertDeliveryStatus", alertDelivery.map(WatchRepository.AlertDeliveryStatus::status).orElse(null));
        node.put("alertDeliveryError", alertDelivery.map(WatchRepository.AlertDeliveryStatus::lastError).orElse(null));
        return node;
    }

    private ObjectNode watchJson(final Watch watch) {
        final ObjectNode node = mapper.createObjectNode();
        node.put("id", watch.id());
        node.put("name", watch.name());
        node.put("ownerPrincipal", watch.ownerPrincipal());
        node.put("connectorId", watch.connectorId());
        node.put("connectorName", watch.connectorDisplayName());
        node.put("executionMode", watch.executionMode().name());
        node.put("serviceId", watch.serviceId());
        node.put("serviceName", watch.serviceDisplayName());
        node.set("payload", parseOrNull(watch.queryPayload()));
        node.set("gatewayPayload", parseOrNull(
                watch.gatewayPayload() == null ? watch.queryPayload() : watch.gatewayPayload()));
        node.put("querySummary", watch.querySummary());
        node.set("seedRecords", parseOrNull(watch.seedRecords()));
        node.put("scheduleType", watch.scheduleType().name());
        node.put("scheduleMinutes", watch.scheduleMinutes());
        node.put("summaryTime", watch.summaryTime());
        node.put("timeZone", watch.timeZone());
        node.put("countNew", watch.countNew());
        node.put("countChanged", watch.countChanged());
        node.put("countRemoved", watch.countRemoved());
        node.put("stopRule", watch.stopRule().name());
        node.put("status", watch.status().name());
        putInstant(node, "expiresAt", watch.expiresAt());
        putInstant(node, "nextRunAt", watch.nextRunAt());
        putInstant(node, "lastRunAt", watch.lastRunAt());
        putInstant(node, "lastSuccessAt", watch.lastSuccessAt());
        node.put("lastError", watch.lastError());
        putInstant(node, "createdAt", watch.createdAt());
        return node;
    }

    private ObjectNode runJson(final WatchRun run) {
        final ObjectNode node = mapper.createObjectNode();
        putInstant(node, "startedAt", run.startedAt());
        putInstant(node, "finishedAt", run.finishedAt());
        node.put("outcome", run.outcome().name());
        node.put("recordCount", run.recordCount());
        node.put("newCount", run.newCount());
        node.put("changedCount", run.changedCount());
        node.put("removedCount", run.removedCount());
        node.put("error", run.error());
        return node;
    }

    private JsonNode parseOrNull(final String json) {
        if (json == null) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (final IOException ex) {
            return null;
        }
    }

    private static void putInstant(final ObjectNode node, final String field, final Instant value) {
        node.put(field, value == null ? null : value.toString());
    }

    private WatchRepository.UserInfo requireUser(final String principal) throws SQLException {
        return repository.findUser(principal).orElseThrow(
                () -> new IllegalArgumentException("Your i2 Analyze user could not be found."));
    }

    private ConnectorClient newClient() {
        return new ConnectorClient(settings, mapper, httpClient);
    }

    private JsonNode readBody(final HttpServletRequest request) throws IOException {
        return readBody(request, MAX_BODY_BYTES);
    }

    private JsonNode readBody(final HttpServletRequest request, final int maxBytes) throws IOException {
        try (InputStream in = request.getInputStream()) {
            final byte[] bytes = in.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new IllegalArgumentException("The request is too large.");
            }
            final JsonNode body = mapper.readTree(new String(bytes, StandardCharsets.UTF_8));
            if (body == null || !body.isObject()) {
                throw new IllegalArgumentException("The request body must be a JSON object.");
            }
            return body;
        } catch (final com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalArgumentException("The request body is not valid JSON.");
        }
    }

    private JsonNode sessionResults(final JsonNode results) {
        if (!results.isObject() || !results.path("entities").isArray() || !results.path("links").isArray()) {
            throw new IllegalArgumentException("Session results must contain entity and link arrays.");
        }
        final int count = Fingerprinter.recordCount(results);
        if (count > settings.maxRecords()) {
            throw new IllegalArgumentException("The query returned " + count + " records, which is more than the "
                    + "watch limit of " + settings.maxRecords() + ".");
        }
        return results;
    }

    private static boolean isJson(final HttpServletRequest request) {
        final String contentType = request.getContentType();
        // DELETE has no body; requiring JSON elsewhere stops plain HTML forms from posting here.
        return "DELETE".equals(request.getMethod())
                || (contentType != null && contentType.toLowerCase().startsWith("application/json"));
    }

    private static String[] splitPath(final String pathInfo) {
        if (pathInfo == null) {
            return new String[0];
        }
        final String trimmed = pathInfo.replaceAll("^/+|/+$", "");
        return trimmed.isEmpty() ? new String[0] : trimmed.split("/");
    }

    private void sendJson(final HttpServletResponse response, final int status, final JsonNode body)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write(mapper.writeValueAsString(body));
    }

    private void sendError(final HttpServletResponse response, final int status, final String message)
            throws IOException {
        final ObjectNode body = mapper.createObjectNode();
        body.put("message", message);
        sendJson(response, status, body);
    }
}
