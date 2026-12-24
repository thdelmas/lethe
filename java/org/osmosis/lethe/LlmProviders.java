package org.osmosis.lethe;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Who can answer the chat, and which one the user picked.
 *
 * The choice lives in the persisted config ({@link LetheConfig}) under
 * {@code active_provider} and {@code providers.<id>.{endpoint,key,model}},
 * the shape device pairing ({@link PairReceiver}) also writes.
 */
final class LlmProviders {

    static final String LOCAL = "local";
    static final String CUSTOM = "custom";

    /** A provider LETHE knows. Everything but the key and model is fixed. */
    static final class Preset {
        final String id, label, place, endpoint, defaultModel, note, policyUrl;
        final boolean needsKey;
        /** Cap on the characters of one request made without a key; 0 = none. */
        final int keylessMaxChars;

        Preset(String id, String label, String place, String endpoint,
               String defaultModel, boolean needsKey, int keylessMaxChars,
               String note, String policyUrl) {
            this.id = id;
            this.label = label;
            this.place = place;
            this.endpoint = endpoint;
            this.defaultModel = defaultModel;
            this.needsKey = needsKey;
            this.keylessMaxChars = keylessMaxChars;
            this.note = note;
            this.policyUrl = policyUrl;
        }

        boolean isLocal() { return LOCAL.equals(id); }
        boolean isCustom() { return CUSTOM.equals(id); }
        boolean isAnthropicFormat() { return "anthropic".equals(id); }
    }

    static final Preset[] ALL = {
        new Preset(LOCAL, "This phone", "", AgentChatClient.BASE, "", false, 0,
            "Uses the thinking core on this phone. It needs a model file.", ""),
        new Preset("ovhcloud", "OVHcloud", "France",
            "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1",
            "Qwen3.8-27B", false, 950,
            "Works without an account, for short questions, about 2 a minute. "
            + "A key lifts those limits.",
            "https://www.ovhcloud.com/en/personal-data-protection/"),
        new Preset("mistral", "Mistral", "France", "https://api.mistral.ai/v1",
            "", true, 0,
            "Needs a key from console.mistral.ai. Check in your account there "
            + "whether your messages may be used for training.",
            "https://mistral.ai/terms"),
        new Preset("anthropic", "Anthropic (Claude)", "United States",
            "https://api.anthropic.com", "claude-sonnet-5-6", true, 0,
            "Needs a key from Anthropic's developer console. A Claude "
            + "subscription is not a key.",
            "https://www.anthropic.com/privacy"),
        new Preset("openrouter", "OpenRouter", "United States",
            "https://openrouter.ai/api/v1", "anthropic/claude-sonnet-5.6",
            true, 0,
            "Needs a key. Passes your messages on to the company that runs "
            + "the model you pick.",
            "https://openrouter.ai/privacy"),
        new Preset(CUSTOM, "My own server", "", "", "", false, 0,
            "Any server that speaks the OpenAI chat format. The address must "
            + "start with https, or be on this phone.", ""),
    };

    /** A provider ready to be called. */
    static final class Active {
        Preset preset;
        String endpoint, key, model;

        boolean isLocal() { return preset.isLocal(); }
        int maxChars() { return key.isEmpty() ? preset.keylessMaxChars : 0; }
    }

    private LlmProviders() {}

    static Preset find(String id) {
        for (Preset p : ALL) if (p.id.equals(id)) return p;
        return null;
    }

    /** How to call the server behind an address: "Mistral (France)" for a
     *  known one, else its host name. */
    static String nameOf(String endpoint) {
        for (Preset p : ALL) {
            if (!p.place.isEmpty() && p.endpoint.equals(trimSlash(endpoint))) {
                return p.label + " (" + p.place + ")";
            }
        }
        String host = URI.create(endpoint).getHost();
        return host != null ? host : endpoint;
    }

    /** The chosen provider, or this phone when none is chosen or the chosen
     *  one cannot be called (key removed, no address, no model). */
    static Active active(String configJson) {
        try {
            JSONObject cfg = new JSONObject(configJson);
            Preset p = find(str(cfg, "active_provider"));
            if (p != null) {
                Active a = saved(cfg, p);
                if (a.isLocal() || missing(a) == null) return a;
            }
            return saved(cfg, ALL[0]);
        } catch (JSONException e) {
            return saved(new JSONObject(), ALL[0]);
        }
    }

    /** What is stored for a provider, with the preset's values as fallback. */
    static Active saved(JSONObject cfg, Preset p) {
        JSONObject all = cfg.optJSONObject("providers");
        JSONObject pc = all != null ? all.optJSONObject(p.id) : null;
        if (pc == null) pc = new JSONObject();
        Active a = new Active();
        a.preset = p;
        a.endpoint = p.isCustom() ? trimSlash(str(pc, "endpoint")) : p.endpoint;
        a.key = str(pc, "key");
        a.model = str(pc, "model");
        if (a.model.isEmpty()) a.model = p.defaultModel;
        return a;
    }

    /** What the user still has to fill in, or null when it can be called. */
    static String missing(Active a) {
        if (a.isLocal()) return null;
        if (!isSafeEndpoint(a.endpoint)) return "a server address";
        if (a.preset.needsKey && a.key.isEmpty()) return "a key";
        if (a.model.isEmpty()) return "a model";
        return null;
    }

    /** Returns the config with one provider field changed. */
    static String with(String configJson, String id, String field, String value)
            throws JSONException {
        JSONObject cfg = new JSONObject(configJson);
        JSONObject all = cfg.optJSONObject("providers");
        if (all == null) cfg.put("providers", all = new JSONObject());
        JSONObject pc = all.optJSONObject(id);
        if (pc == null) all.put(id, pc = new JSONObject());
        // A key belongs to one server: never carry it over to another.
        if ("endpoint".equals(field) && !value.equals(str(pc, "endpoint"))) {
            pc.put("key", JSONObject.NULL);
            pc.put("model", JSONObject.NULL);
        }
        pc.put(field, value.isEmpty() ? JSONObject.NULL : value);
        return cfg.toString();
    }

    static String withActive(String configJson, String id) throws JSONException {
        return new JSONObject(configJson).put("active_provider", id).toString();
    }

    /** Only encrypted addresses, or this phone: a key and a conversation must
     *  not cross a network in the clear. Matches network_security_config. */
    static boolean isSafeEndpoint(String url) {
        try {
            URI u = new URI(url);
            String host = u.getHost();
            if (host == null || host.isEmpty() || u.getUserInfo() != null) return false;
            if ("https".equalsIgnoreCase(u.getScheme())) return true;
            return "http".equalsIgnoreCase(u.getScheme())
                && ("localhost".equals(host) || "127.0.0.1".equals(host));
        } catch (Exception e) {
            return false;
        }
    }

    /** Model ids from a GET /models reply (OpenAI and Anthropic share it). */
    static List<String> modelIds(String json) throws JSONException {
        JSONArray data = new JSONObject(json).getJSONArray("data");
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < data.length(); i++) {
            JSONObject m = data.optJSONObject(i);
            String id = m != null ? str(m, "id") : "";
            if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
        }
        Collections.sort(ids, String.CASE_INSENSITIVE_ORDER);
        return ids;
    }

    static String trimSlash(String s) {
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** optString turns a JSON null into the string "null". */
    static String str(JSONObject o, String key) {
        return o.isNull(key) ? "" : o.optString(key, "");
    }
}
