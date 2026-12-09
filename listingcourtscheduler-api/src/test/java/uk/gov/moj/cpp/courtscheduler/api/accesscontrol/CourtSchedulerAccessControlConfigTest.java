package uk.gov.moj.cpp.courtscheduler.api.accesscontrol;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Checks that every operation in the OpenAPI spec has a Drools access-control rule for its
 * action. An action with no rule is refused (403) for every caller at runtime.
 *
 * <p>An operation's action is its {@code application/vnd.courtscheduler.<action>+json} media type,
 * or {@code "<METHOD> <PATH>"} when it also offers a plain media type or none.
 */
class CourtSchedulerAccessControlConfigTest {

    private static final String PATH_TO_OPENAPI =
            "src/main/resources/openapi/courtscheduler-api.openapi.yml";
    private static final String PATH_TO_DRL =
            "src/main/resources/uk.gov.moj.cpp.courtscheduler.api.accesscontrol.drl/courtscheduler-api.drl";

    private static final Set<String> HTTP_METHODS =
            Set.of("get", "put", "post", "delete", "patch", "head", "options");

    /**
     * Actions sent only in a header the spec does not model, keyed by "METHOD PATH". Clients send
     * {@code release.sessions} as the {@code Content-Type} of a bodyless DELETE.
     */
    private static final Map<String, String> ACTIONS_NOT_DECLARED_IN_THE_SPEC = Map.of(
            "DELETE /sessions/{hearingId}", "courtscheduler.release.sessions"
    );

    // Matches a vendor media type, e.g. application/vnd.courtscheduler.create+json
    private static final Pattern VENDOR_MEDIA_TYPE =
            Pattern.compile("application/vnd\\.(courtscheduler\\.[^+]+)\\+json");

    // Matches a Drools access-control rule condition, e.g. Action(name == "courtscheduler.create")
    private static final Pattern DRL_ACTION_PATTERN = Pattern.compile("Action\\(name == \"([^\"]+)\"\\)");

    /** One-directional: the DRL may also hold rules for actions the spec does not declare. */
    @Test
    void everyOperationHasAnAccessControlRule() throws Exception {
        final Map<String, Set<String>> actionsByOperation = actionsByOperation();
        final Set<String> ruleActions = drlActionNames();

        assertThat("the OpenAPI parse found no operations - the extraction is broken, not the config",
                actionsByOperation.keySet(), is(not(empty())));

        final Map<String, Set<String>> missing = new TreeMap<>();
        actionsByOperation.forEach((operation, actions) -> {
            final Set<String> withoutRule = new TreeSet<>(actions);
            withoutRule.removeAll(ruleActions);
            if (!withoutRule.isEmpty()) {
                missing.put(operation, withoutRule);
            }
        });

        assertThat("courtscheduler API operations whose action has no access-control rule - every "
                + "caller gets refused at runtime: " + missing, missing.keySet(), is(empty()));
    }

    /** Each exception must still name a spec operation that declares no action of its own. */
    @Test
    void undeclaredActionExceptionsStillMatchTheSpec() throws Exception {
        final Map<String, Set<String>> declared = declaredActionsByOperation();

        for (final String operation : ACTIONS_NOT_DECLARED_IN_THE_SPEC.keySet()) {
            assertThat("'" + operation + "' is no longer in the OpenAPI spec - remove it from "
                    + "ACTIONS_NOT_DECLARED_IN_THE_SPEC", declared.keySet(), hasItem(operation));
            assertThat("'" + operation + "' now declares its action in the OpenAPI spec - remove it "
                    + "from ACTIONS_NOT_DECLARED_IN_THE_SPEC", declared.get(operation), is(empty()));
        }
    }

    /** The action(s) each operation is authorised under at runtime, keyed by "METHOD PATH". */
    private Map<String, Set<String>> actionsByOperation() throws Exception {
        final Map<String, Set<String>> result = new TreeMap<>();
        final Map<String, Map<String, Object>> operations = operations();
        operations.forEach((operation, op) -> {
            final Set<String> mediaTypes = actionMediaTypes(op);
            final Set<String> actions = new TreeSet<>(vendorActions(mediaTypes));
            final boolean offersPlainMediaType = mediaTypes.stream()
                    .anyMatch(mediaType -> !VENDOR_MEDIA_TYPE.matcher(mediaType).matches());
            final boolean fallbackReachable = actions.isEmpty() || offersPlainMediaType;
            if (fallbackReachable) {
                actions.add(ACTIONS_NOT_DECLARED_IN_THE_SPEC.getOrDefault(operation, operation));
            }
            result.put(operation, actions);
        });
        return result;
    }

    /** The vendor media type actions each operation declares in the spec, keyed by "METHOD PATH". */
    private Map<String, Set<String>> declaredActionsByOperation() throws Exception {
        final Map<String, Set<String>> result = new TreeMap<>();
        operations().forEach((operation, op) -> result.put(operation, vendorActions(actionMediaTypes(op))));
        return result;
    }

    /** Every operation in the spec, keyed by "METHOD PATH". */
    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> operations() throws Exception {
        final Map<String, Object> spec;
        try (InputStream in = Files.newInputStream(new File(PATH_TO_OPENAPI).toPath())) {
            spec = new Yaml().load(in);
        }
        final Map<String, Map<String, Object>> result = new TreeMap<>();
        final Map<String, Object> paths = (Map<String, Object>) spec.get("paths");
        paths.forEach((path, pathItem) -> ((Map<String, Object>) pathItem).forEach((method, operation) -> {
            if (HTTP_METHODS.contains(method)) {
                result.put(method.toUpperCase(Locale.ROOT) + " " + path, (Map<String, Object>) operation);
            }
        }));
        return result;
    }

    /** Request body media types, or 2xx response media types when there is no body. */
    @SuppressWarnings("unchecked")
    private Set<String> actionMediaTypes(final Map<String, Object> op) {
        final Set<String> mediaTypes = new TreeSet<>();
        final Map<String, Object> requestBody = (Map<String, Object>) op.get("requestBody");
        if (requestBody != null) {
            addContentKeys(requestBody, mediaTypes);
            return mediaTypes;
        }
        final Map<Object, Object> responses = (Map<Object, Object>) op.getOrDefault("responses", Map.of());
        responses.forEach((status, response) -> {
            if (String.valueOf(status).startsWith("2")) {
                addContentKeys((Map<String, Object>) response, mediaTypes);
            }
        });
        return mediaTypes;
    }

    @SuppressWarnings("unchecked")
    private void addContentKeys(final Map<String, Object> node, final Set<String> mediaTypes) {
        final Map<String, Object> content = (Map<String, Object>) node.get("content");
        if (content != null) {
            mediaTypes.addAll(content.keySet());
        }
    }

    /** The courtscheduler actions named by vendor media types, leaving out response-only types. */
    private Set<String> vendorActions(final Set<String> mediaTypes) {
        final Set<String> actions = new TreeSet<>();
        for (final String mediaType : mediaTypes) {
            final Matcher matcher = VENDOR_MEDIA_TYPE.matcher(mediaType);
            if (matcher.matches() && !matcher.group(1).endsWith(".response")) {
                actions.add(matcher.group(1));
            }
        }
        return actions;
    }

    private Set<String> drlActionNames() throws Exception {
        final Set<String> names = new TreeSet<>();
        final String content = withoutComments(readFile(PATH_TO_DRL));
        final Matcher matcher = DRL_ACTION_PATTERN.matcher(content);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /** A commented-out rule is disabled at runtime, so it must not count. */
    private String withoutComments(final String drlContent) {
        final String withoutBlockComments = drlContent.replaceAll("(?s)/\\*.*?\\*/", "");
        return withoutBlockComments.replaceAll("//[^\\n]*", "");
    }

    private String readFile(final String path) throws Exception {
        return new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.UTF_8);
    }
}
