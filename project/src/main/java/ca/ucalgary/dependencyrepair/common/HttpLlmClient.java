package ca.ucalgary.dependencyrepair.common;

import ca.ucalgary.dependencyrepair.bootstrap.AppConfig;
import ca.ucalgary.dependencyrepair.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * LLM adapter over plain HTTPS. Providers: {@code openai}, {@code openrouter}, {@code openai-compatible}
 * (any server implementing /chat/completions, e.g. a local model, via {@code llm.baseUrl}) and {@code anthropic}.
 * API keys are read from the environment / .env only: OPENAI_API_KEY, OPENROUTER_API_KEY, ANTHROPIC_API_KEY,
 * LLM_API_KEY (openai-compatible).
 */
public final class HttpLlmClient implements LlmClient {
    private final String provider;
    private final String model;
    private final String baseUrl;
    private final String apiKey;
    private final double temperature;
    private final int maxTokens;
    private final int retries;
    private final Duration timeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();

    public HttpLlmClient(AppConfig cfg) {
        this.provider = cfg.getString("llm.provider", "openai").toLowerCase();
        this.model = cfg.getString("llm.model", "gpt-4.1-nano");
        this.temperature = cfg.getDouble("llm.temperature", 0);
        this.maxTokens = cfg.getInt("llm.maxTokens", 8192);
        this.retries = cfg.getInt("retry.external", 2);
        this.timeout = Duration.ofSeconds(cfg.getInt("llm.timeoutSeconds", 600));
        String dflt;
        String keyName;
        switch (provider) {
            case "openai" -> { dflt = "https://api.openai.com/v1"; keyName = "OPENAI_API_KEY"; }
            case "openrouter" -> { dflt = "https://openrouter.ai/api/v1"; keyName = "OPENROUTER_API_KEY"; }
            case "anthropic" -> { dflt = "https://api.anthropic.com/v1"; keyName = "ANTHROPIC_API_KEY"; }
            case "openai-compatible" -> { dflt = null; keyName = "LLM_API_KEY"; }
            default -> throw new IllegalArgumentException("Unknown llm.provider '" + provider
                    + "' (openai | openrouter | anthropic | openai-compatible)");
        }
        String url = cfg.getString("llm.baseUrl", dflt);
        if (url == null) throw new IllegalArgumentException("llm.baseUrl is required for provider openai-compatible");
        this.baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.apiKey = cfg.secret(keyName);
    }

    @Override
    public String modelId() {
        return provider + ":" + model;
    }

    @Override
    public Response complete(String systemPrompt, String userPrompt) throws ToolException {
        if (apiKey == null && !provider.equals("openai-compatible")) {
            throw new ToolException("LLM_NOT_CONFIGURED", "no API key for provider '" + provider
                    + "' (set the matching *_API_KEY environment variable or .env entry)");
        }
        boolean useTemperature = true;
        boolean altTokenParam = false;
        ToolException last = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                HttpRequest req = provider.equals("anthropic")
                        ? anthropicRequest(systemPrompt, userPrompt, useTemperature)
                        : chatRequest(systemPrompt, userPrompt, useTemperature, altTokenParam);
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int sc = resp.statusCode();
                if (sc / 100 == 2) return parse(resp.body());
                String body = resp.body() == null ? "" : resp.body();
                if (sc == 400 && useTemperature && body.toLowerCase().contains("temperature")) {
                    useTemperature = false;
                    attempt--; // not a real failure: retry without a custom temperature
                    continue;
                }
                if (sc == 400 && !provider.equals("anthropic") && body.contains("max_")) {
                    altTokenParam = !altTokenParam;
                    if (attempt < retries) continue;
                }
                last = new ToolException(sc == 429 || sc >= 500 ? "LLM_UNAVAILABLE" : "LLM_REJECTED",
                        "LLM HTTP " + sc + ": " + (body.length() > 500 ? body.substring(0, 500) : body));
                if (sc != 429 && sc < 500) throw last;
            } catch (IOException e) {
                last = new ToolException("LLM_UNAVAILABLE", "LLM request failed: " + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ToolException("INTERRUPTED", "LLM request interrupted", e);
            }
            try {
                Thread.sleep(Math.min(10_000L, 1000L << attempt));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ToolException("INTERRUPTED", "LLM request interrupted", e);
            }
        }
        throw last != null ? last : new ToolException("LLM_UNAVAILABLE", "LLM request failed");
    }

    private HttpRequest chatRequest(String system, String user, boolean useTemperature, boolean altTokenParam) {
        List<Object> messages = new ArrayList<>();
        messages.add(Json.map("role", "system", "content", system));
        messages.add(Json.map("role", "user", "content", user));
        Map<String, Object> body = Json.map("model", model, "messages", messages);
        if (useTemperature) body.put("temperature", temperature);
        boolean completionParam = provider.equals("openai") != altTokenParam;
        body.put(completionParam ? "max_completion_tokens" : "max_tokens", maxTokens);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions")).timeout(timeout)
                .header("Content-Type", "application/json");
        if (apiKey != null) b.header("Authorization", "Bearer " + apiKey);
        return b.POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8)).build();
    }

    private HttpRequest anthropicRequest(String system, String user, boolean useTemperature) {
        Map<String, Object> body = Json.map("model", model, "max_tokens", maxTokens, "system", system,
                "messages", List.of(Json.map("role", "user", "content", user)));
        if (useTemperature) body.put("temperature", temperature);
        return HttpRequest.newBuilder(URI.create(baseUrl + "/messages")).timeout(timeout)
                .header("Content-Type", "application/json").header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8)).build();
    }

    /** Parses either an OpenAI-style or an Anthropic-style response body. */
    Response parse(String body) throws ToolException {
        Map<String, Object> m;
        try {
            m = Json.parseObject(body);
        } catch (Json.JsonException e) {
            throw new ToolException("LLM_BAD_RESPONSE", "unreadable LLM response: " + e.getMessage());
        }
        Integer pt = null, ct = null;
        Map<String, Object> usage = Json.obj(m, "usage");
        if (usage != null) {
            pt = usage.containsKey("prompt_tokens") ? Json.integer(usage, "prompt_tokens", 0) : Json.integerOrNull(usage, "input_tokens");
            ct = usage.containsKey("completion_tokens") ? Json.integer(usage, "completion_tokens", 0) : Json.integerOrNull(usage, "output_tokens");
        }
        List<Map<String, Object>> choices = Json.objList(m, "choices");
        if (!choices.isEmpty()) {
            Map<String, Object> msg = Json.obj(choices.get(0), "message");
            String text = msg == null ? null : Json.str(msg, "content");
            if (text == null) throw new ToolException("LLM_BAD_RESPONSE", "LLM response has no message content");
            return new Response(text, modelId(), pt, ct);
        }
        List<Map<String, Object>> content = Json.objList(m, "content");
        if (!content.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> c : content) if ("text".equals(Json.str(c, "type", "text"))) sb.append(Json.str(c, "text", ""));
            return new Response(sb.toString(), modelId(), pt, ct);
        }
        throw new ToolException("LLM_BAD_RESPONSE", "LLM response contains neither choices nor content");
    }
}
