package org.osmosis.lethe;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

/**
 * The avatar inside the chat: shows what the conversation is doing.
 * Listening while the mic is open, thinking while a transcript, a reply or
 * its audio is awaited, speaking only while sound actually plays.
 *
 * State is derived from facts rather than set by events, so overlapping
 * turns (barge-in, a reply landing during playback) cannot leave it stuck.
 * All methods run on the main thread.
 */
final class ChatStage {

    /** The chat view is short and wide: stand closer than on the launcher. */
    private static final float CHAT_DIST = 2.2f;

    private final Activity activity;
    private final VoiceIo voice;
    private final View mascot;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable apply = new Runnable() {
        @Override public void run() { apply(); }
    };
    private String shown = MascotView.STATE_IDLE;
    private boolean transcribing;
    private boolean replying;
    private int speakTurn;          // latest speak() call
    private boolean audioPending;   // its audio is requested, not playing yet

    ChatStage(Activity activity, VoiceIo voice) {
        this.activity = activity;
        this.voice = voice;
        mascot = MascotViews.create(activity);
        if (mascot instanceof FilamentMascotView) {
            ((FilamentMascotView) mascot).setDefaultDistance(CHAT_DIST);
        }
    }

    View view() { return mascot; }

    void setTranscribing(boolean on) { transcribing = on; refresh(); }

    void setReplying(boolean on) { replying = on; refresh(); }

    void speak(String text) {
        final int turn = ++speakTurn;
        audioPending = true;
        voice.speak(text, new Runnable() {
            @Override public void run() { audioSettled(turn); }   // playing
        }, new Runnable() {
            @Override public void run() { audioSettled(turn); }   // over or failed
        });
        refresh();
    }

    void stopSpeaking() {
        speakTurn++;
        audioPending = false;
        voice.stopSpeaking();
        refresh();
    }

    /** Playing, or about to. */
    boolean isSpeaking() { return audioPending || voice.isSpeaking(); }

    private void audioSettled(final int turn) {
        activity.runOnUiThread(new Runnable() {
            @Override public void run() {
                if (turn == speakTurn) audioPending = false;
                refresh();
            }
        });
    }

    /** Applied on the next loop pass, so a hand-over between two facts
     *  (transcript in, request out) does not flash idle and restart the clip. */
    void refresh() {
        ui.removeCallbacks(apply);
        ui.post(apply);
    }

    private void apply() {
        String state = MascotView.STATE_IDLE;
        if (voice.isRecording()) state = MascotView.STATE_LISTENING;
        else if (voice.isSpeaking()) state = MascotView.STATE_SPEAKING;
        else if (transcribing || replying || audioPending) state = MascotView.STATE_THINKING;
        if (state.equals(shown)) return;
        shown = state;
        Log.i("lethe-stage", state);
        MascotViews.setState(mascot, state);
    }
}
