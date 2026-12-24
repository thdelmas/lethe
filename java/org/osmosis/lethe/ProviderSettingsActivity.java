package org.osmosis.lethe;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Insets;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

/**
 * "Who answers you": pick the provider and model behind the chat, and see
 * in plain words where messages go before agreeing to it.
 *
 * Launch:  am start -a lethe.intent.PROVIDER_SETTINGS  (or tap the line
 * above the chat).
 *
 * Browsing the list changes nothing. A hosted provider starts being used
 * only through the consent dialog behind the "Use" button.
 */
public class ProviderSettingsActivity extends SettingsFormActivity {

    private final AgentChatClient client = new AgentChatClient();
    /** The provider being looked at, not necessarily the one in use. */
    private LlmProviders.Preset shown;

    @Override
    protected void buildForm() {
        setTitle("Who answers you");
        // The key is typed here: keep it out of screenshots and recents.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ((View) root.getParent()).setOnApplyWindowInsetsListener(
            new View.OnApplyWindowInsetsListener() {
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                    if (Build.VERSION.SDK_INT >= 35) {  // edge-to-edge
                        Insets i = in.getInsets(WindowInsets.Type.systemBars()
                            | WindowInsets.Type.ime());
                        v.setPadding(i.left, i.top, i.right, i.bottom);
                    }
                    return in;
                }
            });
        shown = LlmProviders.active(config()).preset;
        render();
    }

    private void render() {
        clearForm();
        LlmProviders.Active now = LlmProviders.active(config());
        showWhoAnswers();

        for (final LlmProviders.Preset p : LlmProviders.ALL) {
            RadioButton rb = new RadioButton(this);
            rb.setText(p.place.isEmpty() ? p.label : p.label + " · " + p.place);
            rb.setChecked(p == shown);
            rb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                    if (!on || p == shown) return;
                    flushFields();
                    shown = p;
                    render();
                }
            });
            root.addView(rb);
        }

        addSection(shown.label);
        addDescription(shown.note);
        if (shown.isLocal()) {
            if (!now.isLocal()) addButton("Use this phone", new Runnable() {
                @Override public void run() { activate(); }
            });
            return;
        }
        addDescription(whereItGoes(shown));
        final LlmProviders.Active a = stored();
        if (shown.isCustom()) addAddressField(a);
        addKeyField(a);
        addDescription("Model: " + (a.model.isEmpty() ? "none chosen" : a.model));
        addButton("Choose a model", new Runnable() {
            @Override public void run() { fetchModels(); }
        });
        if (now.preset == shown) {
            addDescription("In use.");
        } else {
            addButton("Use " + inSentence(shown), new Runnable() {
                @Override public void run() { askConsent(); }
            });
        }
    }

    static String describe(LlmProviders.Active a) {
        if (a.isLocal()) return "this phone";
        return LlmProviders.nameOf(a.endpoint) + ", " + a.model;
    }

    /** The core on this phone may hand chat on to a server, so ask it. */
    private void showWhoAnswers() {
        final TextView line = addDescription("Now: …");
        new Thread(new Runnable() {
            @Override public void run() {
                final String who = AgentChatClient.whoAnswers();
                runOnUiThread(new Runnable() {
                    @Override public void run() { line.setText("Now: " + who); }
                });
            }
        }, "lethe-who").start();
    }

    private static String inSentence(LlmProviders.Preset p) {
        return p.isCustom() ? "my server" : p.label;
    }

    /** The promise the user agrees to. Keep in step with
     *  AgentChatClient.sendCloud and PRIVACY.md. */
    private static String whereItGoes(LlmProviders.Preset p) {
        String who = p.isCustom() ? "your server"
            : p.label + (p.place.isEmpty() ? "" : " in " + ("United States".equals(p.place)
                ? "the United States" : p.place));
        return "Each message you send goes to " + who + ", with the battery "
            + "level, connection and privacy settings of this phone.\n\n"
            + "Phone numbers, emails, bank numbers, coordinates and IP addresses "
            + "are replaced before sending. Names and everything else you write "
            + "are not.\n\n"
            + "Earlier messages stay here, so it will not remember them.";
    }

    // --- fields -------------------------------------------------------------

    private void addAddressField(LlmProviders.Active a) {
        addTextField("Server address:", a.endpoint, "https://example.org/v1",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
            new TextCommitter() {
                private final LlmProviders.Preset target = shown;
                @Override public boolean commit(String value) {
                    String v = LlmProviders.trimSlash(value);
                    if (!v.isEmpty() && !LlmProviders.isSafeEndpoint(v)) return false;
                    return save(target, "endpoint", v);
                }
            });
    }

    /** The stored key is never shown again, only whether there is one. */
    private void addKeyField(LlmProviders.Active a) {
        final LlmProviders.Preset target = shown;
        boolean has = !a.key.isEmpty();
        EditText field = addTextField(shown.needsKey ? "Key:" : "Key (optional):",
            "", has ? "Saved. Type to replace it" : "Paste your key",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
            new TextCommitter() {
                @Override public boolean commit(String value) {
                    return value.isEmpty() || save(target, "key", value);
                }
            });
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if (has) addButton("Remove key", new Runnable() {
            @Override public void run() {
                clearForm();  // drop anything half-typed in the field
                save(target, "key", "");
                render();
            }
        });
    }

    private void addButton(String label, final Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (flushFields()) action.run();
            }
        });
        root.addView(b, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // --- actions ------------------------------------------------------------

    private void fetchModels() {
        final LlmProviders.Active a = stored();
        if (a.model.isEmpty()) a.model = "?";  // only the rest must be filled in
        String missing = LlmProviders.missing(a);
        if (missing != null) { toast("Add " + missing + " first."); return; }
        toast("Asking " + a.preset.label + "…");
        new Thread(new Runnable() {
            @Override public void run() {
                List<String> ids = null;
                String error = null;
                try {
                    ids = client.listModels(a);
                    if (ids.isEmpty()) error = "No models offered.";
                } catch (Exception e) {
                    error = e.getMessage();
                }
                final List<String> found = ids;
                final String problem = error;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || isDestroyed() || shown != a.preset) return;
                        if (problem != null) alert(problem); else pickModel(a, found);
                    }
                });
            }
        }, "lethe-models").start();
    }

    private void pickModel(final LlmProviders.Active a, List<String> ids) {
        final String[] items = ids.toArray(new String[0]);
        new AlertDialog.Builder(this)
            .setTitle("Choose a model")
            .setSingleChoiceItems(items, ids.indexOf(a.model),
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        save(a.preset, "model", items[which]);
                        d.dismiss();
                        render();
                    }
                })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void askConsent() {
        String missing = LlmProviders.missing(stored());
        if (missing != null) { toast("Add " + missing + " first."); return; }
        String text = whereItGoes(shown);
        if (!shown.policyUrl.isEmpty()) {
            text += "\n\nTheir privacy terms: " + shown.policyUrl;
        }
        new AlertDialog.Builder(this)
            .setTitle("Send your messages to "
                + (shown.isCustom() ? "your server" : shown.label) + "?")
            .setMessage(text)
            .setPositiveButton("Use " + inSentence(shown),
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { activate(); }
                })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void activate() {
        try {
            write(LlmProviders.withActive(config(), shown.id));
        } catch (JSONException e) {
            toast("Could not save.");
        }
        render();
    }

    private void alert(String message) {
        new AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("OK", null).show();
    }

    // --- config -------------------------------------------------------------

    private String config() {
        LetheConfig.initConfigDir(this);
        return LetheConfig.loadPersistedConfig();
    }

    private LlmProviders.Active stored() {
        try {
            return LlmProviders.saved(new JSONObject(config()), shown);
        } catch (JSONException e) {
            return LlmProviders.saved(new JSONObject(), shown);
        }
    }

    private boolean save(LlmProviders.Preset p, String field, String value) {
        try {
            return write(LlmProviders.with(config(), p.id, field, value));
        } catch (JSONException e) {
            return false;
        }
    }

    private boolean write(String json) {
        return "ok".equals(LetheConfig.savePersistedConfig(json));
    }
}
