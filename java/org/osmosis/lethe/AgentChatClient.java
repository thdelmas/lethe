package org.osmosis.lethe;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * HTTP client for LETHE chat (lethe#188, Route 3).
 *
 * The local agent core on localhost:8080 is OpenAI-compatible and streamed
 * (stream=true, SSE). Cloud providers (lethe#196) are non-streamed and, per
 * the active config, formatted as Anthropic ({@code /v1/messages}) or
 * OpenAI-compatible ({@code /chat/completions}), see {@link CloudChat}. Before any message leaves
 * the device on a cloud call it passes through context truncation (lethe#97)
 * and PII redaction (lethe#96, {@link LetheRedact}). All callbacks arrive on
 * the main thread.
 */
final class AgentChatClient {

    interface Listener {
        void onDelta(String chunk);
        void onComplete(String fullText);
        void onError(String message);
        /** The model used a phone tool; {@code what} says what it did. */
        void onAction(String what);
        /** Transient status (e.g. "redacted 3"); ChatActivity surfaces it. */
        void onStatus(String message);
    }

    private static final String TAG = "lethe-chat-client";
    static final String BASE = "http://127.0.0.1:8080";
    private static final int CONNECT_TIMEOUT_MS = 5000;
    /* Tool-chaining turns inside the agent can take a while. */
    static final int READ_TIMEOUT_MS = 120000;
    private static final int MAX_TOKENS_LOCAL = 1024;

    private final Handler main = new Handler(Looper.getMainLooper());
    /** Session-stable redaction store; reset by ChatActivity on /clear. */
    private volatile LetheRedact.Store redactStore;

    void resetRedactStore() { redactStore = null; }

    /** POST the conversation; stream or fetch the reply through the listener.
     *  Only hosted models get the {@code tools}. */
    void send(final JSONArray messages, final PhoneTools tools, final Listener listener) {
        new Thread(new Runnable() {
            @Override public void run() { doSend(messages, tools, listener); }
        }, "lethe-chat-send").start();
    }

    private void doSend(JSONArray messages, PhoneTools tools, final Listener listener) {
        LlmProviders.Active p = resolveProvider();
        if (p.isLocal()) {
            sendLocalStreaming(messages, p, listener);
        } else {
            sendCloud(messages, p, tools, listener);
        }
    }

    // --- local (streaming) --------------------------------------------------

    private void sendLocalStreaming(JSONArray messages, LlmProviders.Active p,
                                    final Listener listener) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            body.put("messages", messages);
            body.put("max_tokens", MAX_TOKENS_LOCAL);
            body.put("stream", true);
            // The backend auto-starts llama-server only when the request names
            // a model (agent/src/routes/llm.rs) — same conditional config.js used.
            if (p.model != null && !p.model.isEmpty()) body.put("model", p.model);

            conn = open(BASE + "/v1/chat/completions");
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            writeBody(conn, body.toString());

            if (conn.getResponseCode() != 200) {
                fail(listener, "Agent error " + conn.getResponseCode());
                return;
            }
            String contentType = conn.getContentType();
            if (contentType != null && contentType.contains("text/event-stream")) {
                readSse(conn.getInputStream(), listener);
            } else {
                String text = extractOpenAiContent(slurp(conn.getInputStream()));
                deliverWhole(listener, text != null ? text : "Malformed agent response.");
            }
        } catch (Exception e) {
            Log.w(TAG, "local chat request failed", e);
            fail(listener, "Thinking core unreachable.");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void readSse(InputStream in, final Listener listener) throws Exception {
        BufferedReader br = new BufferedReader(
            new InputStreamReader(in, StandardCharsets.UTF_8));
        final StringBuilder full = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) {
            if (!line.startsWith("data:")) continue;
            String payload = line.substring(5).trim();
            if (payload.isEmpty() || "[DONE]".equals(payload)) {
                if ("[DONE]".equals(payload)) break;
                continue;
            }
            String delta = extractStreamDelta(payload);
            if (delta != null && !delta.isEmpty()) {
                full.append(delta);
                final String chunk = delta;
                main.post(new Runnable() {
                    @Override public void run() { listener.onDelta(chunk); }
                });
            }
        }
        br.close();
        main.post(new Runnable() {
            @Override public void run() { listener.onComplete(full.toString()); }
        });
    }

    /** choices[0].delta.content for stream chunks, falling back to
     *  choices[0].message.content for backends that ignore stream=true. */
    private static String extractStreamDelta(String payload) {
        try {
            JSONObject choice = new JSONObject(payload)
                .getJSONArray("choices").getJSONObject(0);
            JSONObject delta = choice.optJSONObject("delta");
            if (delta != null) return delta.optString("content", "");
            JSONObject msg = choice.optJSONObject("message");
            return msg != null ? msg.optString("content", "") : "";
        } catch (Exception e) {
            return null;
        }
    }

    // --- cloud (non-streaming, redacted) ------------------------------------

    private void sendCloud(JSONArray messages, LlmProviders.Active p, PhoneTools tools,
                           final Listener listener) {
        // Truncated here (lethe#97), redacted in CloudChat before every
        // request (lethe#96).
        CloudChat chat = new CloudChat(p, tools, redactStore, new CloudChat.Progress() {
            @Override public void redacted(int count) { status(listener, "redacted " + count); }
            @Override public void acted(final String what) {
                main.post(new Runnable() {
                    @Override public void run() { listener.onAction(what); }
                });
            }
        });
        try {
            String text = chat.ask(truncateForCloud(messages));
            deliverWhole(listener, text != null ? text
                : "Empty response from " + p.preset.label + ".");
        } catch (CloudChat.Failure e) {
            fail(listener, e.getMessage());
        } catch (Exception e) {
            Log.w(TAG, "cloud chat request failed", e);
            fail(listener, p.preset.label + " unreachable.");
        } finally {
            redactStore = chat.store();
        }
    }

    private static String extractOpenAiContent(String resp) {
        try {
            JSONObject msg = new JSONObject(resp).getJSONArray("choices")
                .getJSONObject(0).optJSONObject("message");
            return msg != null ? msg.optString("content", "") : "";
        } catch (Exception e) {
            return null;
        }
    }

    // --- provider resolution ------------------------------------------------

    private static LlmProviders.Active resolveProvider() {
        return LlmProviders.active(LetheConfig.loadPersistedConfig());
    }

    /** What the chat says about who answers, e.g. "Mistral (France)". Asks
     *  the local core, which may itself hand chat on to a server. Call off
     *  the main thread. */
    static String whoAnswers() {
        LlmProviders.Active a = resolveProvider();
        if (!a.isLocal()) return ProviderSettingsActivity.describe(a);
        try {
            JSONObject up = new JSONObject(get(BASE + "/v1/models", null))
                .optJSONObject("lethe_upstream");
            if (up == null) return "this phone";
            return LlmProviders.nameOf(up.getString("base")) + ", "
                + up.getString("model") + ", through the thinking core";
        } catch (Exception e) {
            return "this phone (no thinking core yet)";
        }
    }

    /** Models a provider offers. The message of a failure is for the user. */
    List<String> listModels(LlmProviders.Active a) throws Exception {
        String url = a.endpoint + (a.preset.isAnthropicFormat()
            ? "/v1/models?limit=100" : "/models");
        try {
            return LlmProviders.modelIds(get(url, a));
        } catch (HttpError e) {
            throw new Exception(e.code == 401 || e.code == 403
                ? a.preset.label + " refused the key."
                : a.preset.label + " answered with error " + e.code + ".");
        } catch (org.json.JSONException e) {
            throw new Exception(a.preset.label + " did not send a list of models.");
        } catch (java.io.IOException e) {
            throw new Exception("Could not reach " + a.preset.label
                + ". Check the connection.");
        }
    }

    /** Keep system(0) + the most recent real user turn onward for cloud calls
     *  (lethe#97). Opt out with top-level cloud_context_full=true. */
    private static JSONArray truncateForCloud(JSONArray msgs) {
        if (msgs == null || msgs.length() <= 2) return msgs;
        try {
            JSONObject cfg = new JSONObject(LetheConfig.loadPersistedConfig());
            if (cfg.optBoolean("cloud_context_full", false)) return msgs;
        } catch (Exception ignored) { }
        int keepFrom = -1;
        for (int i = msgs.length() - 1; i > 0; i--) {
            JSONObject m = msgs.optJSONObject(i);
            if (m == null || !"user".equals(m.optString("role"))) continue;
            keepFrom = i;
            break;
        }
        if (keepFrom <= 0) return msgs;
        JSONArray out = new JSONArray();
        out.put(msgs.opt(0));
        for (int j = keepFrom; j < msgs.length(); j++) out.put(msgs.opt(j));
        return out;
    }

    // --- probes (always local) ----------------------------------------------

    /** GET /api/device — device-state context. Null when unreachable. */
    JSONObject fetchDeviceState() { return fetchLocal("/api/device"); }

    /** GET a JSON object from the local agent. Null when unreachable. */
    static JSONObject fetchLocal(String path) {
        HttpURLConnection conn = null;
        try {
            conn = open(BASE + path);
            if (conn.getResponseCode() != 200) return null;
            return new JSONObject(slurp(conn.getInputStream()));
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** True when a cloud provider is active, or the local core answers. */
    boolean isChatAvailable() {
        if (!resolveProvider().isLocal()) return true;
        HttpURLConnection conn = null;
        try {
            conn = open(BASE + "/v1/models");
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // --- shared helpers -----------------------------------------------------

    private static final class HttpError extends Exception {
        final int code;
        HttpError(int code) { super("HTTP " + code); this.code = code; }
    }

    /** GET a page; {@code auth} null means no credentials. */
    private static String get(String url, LlmProviders.Active auth) throws Exception {
        HttpURLConnection conn = open(url);
        try {
            if (auth != null) authorize(conn, auth);
            int code = conn.getResponseCode();
            if (code != 200) throw new HttpError(code);
            return slurp(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    static void authorize(HttpURLConnection conn, LlmProviders.Active p) {
        // Following a redirect would hand the key to whoever it points at.
        conn.setInstanceFollowRedirects(false);
        if (p.preset.isAnthropicFormat()) {
            conn.setRequestProperty("anthropic-version", "2023-06-01");
            conn.setRequestProperty("x-api-key", p.key);
        } else if (!p.key.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + p.key);
        }
    }

    static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(CONNECT_TIMEOUT_MS);
        return conn;
    }

    static void writeBody(HttpURLConnection conn, String body) throws Exception {
        OutputStream os = conn.getOutputStream();
        os.write(body.getBytes(StandardCharsets.UTF_8));
        os.close();
    }

    static String slurp(InputStream in) throws Exception {
        if (in == null) return "";
        BufferedReader br = new BufferedReader(
            new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        return sb.toString();
    }

    private void deliverWhole(final Listener listener, final String text) {
        main.post(new Runnable() {
            @Override public void run() {
                listener.onDelta(text);
                listener.onComplete(text);
            }
        });
    }

    private void status(final Listener listener, final String message) {
        main.post(new Runnable() {
            @Override public void run() { listener.onStatus(message); }
        });
    }

    private void fail(final Listener listener, final String message) {
        main.post(new Runnable() {
            @Override public void run() { listener.onError(message); }
        });
    }
}
