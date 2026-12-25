package org.osmosis.lethe;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.provider.AlarmClock;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * What a hosted model may do on the phone.
 *
 * Kept small on purpose: no shell, no files, no package installs, no reading
 * of messages. Calls and texts are only prepared: the phone or messages app
 * opens with everything filled in, and nothing goes out until the user taps
 * there. Results go back to the model, so each one says what really happened.
 */
final class PhoneTools {

    private static final String TAG = "lethe-tools";
    private static final int MAX_CONTACTS = 5;
    private static final int CONSENT_TIMEOUT_S = 60;

    /** What a tool did: {@code result} for the model, {@code shown} for the
     *  user (null when there is nothing worth showing). */
    static final class Outcome {
        final String result, shown;
        Outcome(String result, String shown) { this.result = result; this.shown = shown; }
    }

    private final Activity activity;

    PhoneTools(Activity activity) { this.activity = activity; }

    // --- definitions ----------------------------------------------------------

    /** OpenAI "tools" array; CloudChat converts it for Anthropic. */
    static JSONArray definitions() throws JSONException {
        return new JSONArray()
            .put(tool("get_system_info",
                "Battery, memory, storage, uptime and Android version of this phone"))
            .put(tool("get_privacy_status",
                "Tor, blocked trackers, connectivity, burner mode, dead man's switch"))
            .put(tool("set_timer", "Start a countdown timer",
                "seconds", "integer", "Duration in seconds"))
            .put(tool("set_alarm", "Set an alarm",
                "hour", "integer", "Hour, 0-23", "minute", "integer", "Minute, 0-59"))
            .put(tool("set_flashlight", "Switch the flashlight on or off",
                "on", "boolean", "true for on"))
            .put(tool("set_bluetooth", "Switch Bluetooth on or off",
                "on", "boolean", "true for on"))
            .put(tool("open_app", "Open an installed app",
                "name", "string", "The app's name as shown on the phone"))
            .put(tool("find_contact", "Look up phone numbers in the contacts by name. "
                + "Use it first when the user names a person.",
                "name", "string", "Name or part of it"))
            .put(tool("prepare_call", "Open the phone app with a number filled in. "
                + "This does not call: the user taps to call.",
                "number", "string", "A number the user gave or find_contact returned"))
            .put(tool("prepare_text", "Open the messages app with a text filled in. "
                + "This does not send: the user taps to send.",
                "number", "string", "A number the user gave or find_contact returned",
                "message", "string", "The text"));
    }

    /** {@code params}: name, type, description, repeated. All are required. */
    private static JSONObject tool(String name, String description, String... params)
            throws JSONException {
        JSONObject props = new JSONObject();
        JSONArray required = new JSONArray();
        for (int i = 0; i < params.length; i += 3) {
            props.put(params[i], new JSONObject()
                .put("type", params[i + 1]).put("description", params[i + 2]));
            required.put(params[i]);
        }
        return new JSONObject().put("type", "function").put("function", new JSONObject()
            .put("name", name).put("description", description)
            .put("parameters", new JSONObject().put("type", "object")
                .put("properties", props).put("required", required)));
    }

    // --- running --------------------------------------------------------------

    /**
     * Run one tool. Call off the main thread: it may wait for the user.
     *
     * @param known digits the user typed or the contacts returned; a call or
     *              text to any other number is refused, because models invent them
     * @param who   where results go, e.g. "Mistral (France)"
     */
    Outcome run(String name, JSONObject args, String known, String who) {
        KeyguardManager lock =
            (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
        if (lock.isKeyguardLocked()) return failed("The phone is locked. Unlock it first.");
        if (activity.isFinishing()) return failed("The chat was closed.");
        try {
            switch (name) {
                case "get_system_info": return systemInfo();
                case "get_privacy_status": return privacyStatus();
                case "set_timer": return setTimer(args.getInt("seconds"));
                case "set_alarm": return setAlarm(args.getInt("hour"), args.getInt("minute"));
                case "set_flashlight": return setFlashlight(args.getBoolean("on"));
                case "set_bluetooth": return setBluetooth(args.getBoolean("on"));
                case "open_app": return openApp(args.getString("name"));
                case "find_contact": return findContact(args.getString("name"), who);
                case "prepare_call": return prepareCall(args.getString("number"), known);
                case "prepare_text": return prepareText(
                    args.getString("number"), args.getString("message"), known);
                default: return failed("There is no tool called " + name + ".");
            }
        } catch (JSONException e) {
            return failed("Wrong or missing arguments.");
        } catch (Exception e) {
            Log.w(TAG, name + " failed", e);
            return failed("The phone refused: " + e.getClass().getSimpleName() + ".");
        }
    }

    /** Shown too: a model may claim success all the same. */
    static Outcome failed(String why) {
        return new Outcome("NOT DONE. " + why, "✗ Not done. " + why);
    }

    private static Outcome done(String result, String shown) {
        return new Outcome(result, "✓ " + shown);
    }

    private static Outcome systemInfo() throws JSONException {
        JSONObject all = AgentChatClient.fetchLocal("/api/sysinfo");
        if (all == null) return failed("The phone's agent does not answer.");
        // The agent also reports the kernel and host name, which would help
        // a server recognise this phone.
        JSONObject out = new JSONObject();
        for (String key : new String[] {"battery_percent", "battery_charging",
                "memory_total_mb", "memory_available_mb", "storage_total_mb",
                "storage_available_mb", "uptime_secs", "android_version"}) {
            if (!all.isNull(key)) out.put(key, all.get(key));
        }
        return new Outcome(out.toString(), null);
    }

    private static Outcome privacyStatus() {
        JSONObject state = AgentChatClient.fetchLocal("/api/device");
        return state == null ? failed("The phone's agent does not answer.")
            : new Outcome(state.toString(), null);
    }

    private Outcome setTimer(int seconds) {
        if (seconds < 1 || seconds > 86400) return failed("A timer runs 1 second to 24 hours.");
        Intent i = new Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true);
        if (!start(i)) return failed("No clock app.");
        String length = duration(seconds);
        return done("The clock app was asked to start a timer of " + length + ".",
            "Timer: " + length);
    }

    static String duration(int seconds) {
        StringBuilder sb = new StringBuilder();
        if (seconds >= 3600) sb.append(seconds / 3600).append(" h ");
        if (seconds % 3600 >= 60) sb.append(seconds % 3600 / 60).append(" min ");
        if (seconds % 60 > 0) sb.append(seconds % 60).append(" s");
        return sb.toString().trim();
    }

    private Outcome setAlarm(int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return failed("No such time.");
        Intent i = new Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true);
        if (!start(i)) return failed("No clock app.");
        String at = String.format(Locale.ROOT, "%02d:%02d", hour, minute);
        return done("The clock app was asked to set an alarm for the next " + at + ".",
            "Alarm: " + at);
    }

    private Outcome setFlashlight(boolean on) throws Exception {
        CameraManager cameras =
            (CameraManager) activity.getSystemService(Context.CAMERA_SERVICE);
        for (String id : cameras.getCameraIdList()) {
            Boolean flash = cameras.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            if (Boolean.TRUE.equals(flash)) {
                cameras.setTorchMode(id, on);  // throws when it cannot
                String now = on ? "on" : "off";
                return done("The flashlight is " + now + ".", "Flashlight " + now);
            }
        }
        return failed("This phone has no flashlight.");
    }

    @SuppressWarnings("deprecation")  // enable/disable stay open to system apps
    private static Outcome setBluetooth(boolean on) throws InterruptedException {
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        if (bt == null) return failed("This phone has no Bluetooth.");
        int want = on ? BluetoothAdapter.STATE_ON : BluetoothAdapter.STATE_OFF;
        if (bt.getState() != want && !(on ? bt.enable() : bt.disable())) {
            return failed("The phone refused.");
        }
        // Report what the phone says, not what was asked for.
        for (int i = 0; i < 50 && bt.getState() != want; i++) Thread.sleep(100);
        if (bt.getState() != want) return failed("Bluetooth did not switch in 5 seconds.");
        String now = on ? "on" : "off";
        return done("Bluetooth is " + now + ".", "Bluetooth " + now);
    }

    private Outcome openApp(String name) {
        PackageManager pm = activity.getPackageManager();
        String want = name.trim().toLowerCase(Locale.ROOT);
        if (want.isEmpty()) return failed("Which app?");
        TreeMap<String, ResolveInfo> close = new TreeMap<>();
        ResolveInfo exact = null;
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo app : pm.queryIntentActivities(launcher, 0)) {
            String label = app.loadLabel(pm).toString();
            String l = label.toLowerCase(Locale.ROOT);
            if (l.equals(want)) exact = app;
            else if (l.contains(want)) close.put(label, app);
        }
        if (exact == null && close.size() == 1) exact = close.firstEntry().getValue();
        if (exact == null) {
            return failed(close.isEmpty() ? "No installed app has that name."
                : "Several apps match: " + close.keySet() + ". Ask which one.");
        }
        String label = exact.loadLabel(pm).toString();
        Intent open = new Intent(launcher)
            .setClassName(exact.activityInfo.packageName, exact.activityInfo.name);
        return start(open) ? done(label + " is open.", "Opened " + label)
            : failed(label + " did not open.");
    }

    private Outcome findContact(String name, String who) throws Exception {
        String want = name.trim();
        if (want.isEmpty()) return failed("Which name?");
        if (!ask("Look up \"" + want + "\" in your contacts?",
                "The matching names will be sent to " + who + ". Phone numbers are "
                + "replaced by placeholders when LETHE recognises them; short "
                + "numbers may not be.")) {
            return failed("The user did not allow a contact search.");
        }
        Uri uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(want));
        JSONArray found = new JSONArray();
        try (Cursor c = activity.getContentResolver().query(uri,
                new String[] {Phone.DISPLAY_NAME, Phone.NUMBER}, null, null, null)) {
            while (c != null && found.length() < MAX_CONTACTS && c.moveToNext()) {
                found.put(new JSONObject()
                    .put("name", c.getString(0)).put("number", c.getString(1)));
            }
        }
        return done(found.length() == 0
            ? "No contact matches \"" + want + "\"." : found.toString(),
            "Searched contacts for \"" + want + "\"");
    }

    private Outcome prepareCall(String number, String known) {
        if (!isKnown(number, known)) return unknownNumber();
        if (!start(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))) {
            return failed("No phone app.");
        }
        return done("The phone app is open with " + number
            + ". NOT CALLED YET: the user has to tap the call button.",
            "Ready to call " + number);
    }

    private Outcome prepareText(String number, String message, String known) {
        if (!isKnown(number, known)) return unknownNumber();
        if (!start(new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
                .putExtra("sms_body", message))) {
            return failed("No messages app.");
        }
        return done("The messages app is open with the text to " + number
            + ". NOT SENT YET: the user has to tap send.",
            "Text ready for " + number);
    }

    private static Outcome unknownNumber() {
        return new Outcome("NOT DONE. That number came neither from the user nor from "
            + "the contacts. Use find_contact or ask the user.",
            "✗ Not done. The model used a number that is not yours or your contacts'.");
    }

    static String digits(String s) { return s.replaceAll("\\D", ""); }

    /** The last nine digits are enough, so +34 or a leading 0 may differ. */
    static boolean isKnown(String number, String known) {
        String d = digits(number);
        if (d.length() < 3) return false;
        if (d.length() > 9) d = d.substring(d.length() - 9);
        for (String k : known.split(" ")) if (k.contains(d)) return true;
        return false;
    }

    private boolean start(Intent intent) {
        try {
            activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (android.content.ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "cannot start " + intent.getAction(), e);
            return false;
        }
    }

    /** Ask the user and wait. No answer counts as no. */
    private boolean ask(final String title, final String text) throws InterruptedException {
        final boolean[] yes = {false};
        final AlertDialog[] dialog = {null};
        final CountDownLatch answered = new CountDownLatch(1);
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                answered.countDown();
                return;
            }
            dialog[0] = new AlertDialog.Builder(activity)
                .setTitle(title).setMessage(text)
                .setPositiveButton("Allow once", (d, w) -> yes[0] = true)
                .setNegativeButton("No", null)
                .setOnDismissListener(d -> answered.countDown())
                .show();
        });
        if (!answered.await(CONSENT_TIMEOUT_S, TimeUnit.SECONDS)) {
            activity.runOnUiThread(() -> {
                if (dialog[0] != null && !activity.isDestroyed()) dialog[0].dismiss();
            });
            return false;
        }
        return yes[0];
    }
}
