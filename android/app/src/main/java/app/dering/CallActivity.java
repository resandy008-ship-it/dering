package app.dering;

import android.app.Activity;
import android.content.Intent;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Base64;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One call, held like a phone call: Claude's voice comes out of the earpiece (in-call audio, screen off at the ear),
 * and the microphone stays open the whole call (in-call capture, with the phone's echo cancelling). Vad cuts what you
 * say into utterances; each goes to the laptop (/hear), which turns it into text and answers. No speech recogniser
 * is started and stopped, so nothing clicks. Talking over Claude stops it. Through the relay, the laptop pushes each
 * sentence of Claude's reply as soon as it is written, so Claude starts talking before it has finished thinking.
 */
public class CallActivity extends Activity {
        private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final AtomicInteger speaking = new AtomicInteger();  // utterances queued in the TTS and not yet done
    private final Vad vad = new Vad();
    private volatile String id;
    private volatile boolean live, closed;
    private volatile int turnNo;    // the turn being spoken now; sentences of older turns are dropped
    private int nextTurn, pending;  // a turn asked for, not yet known to be real speech (it may be noise or echo)
    private volatile long quietSince;
    private boolean speaker;
    private volatile boolean muted;
    private long liveSince;
    private TextToSpeech tts;
    private MediaPlayer player;                                   // Claude's natural voice, when the laptop has one
    private final ArrayDeque<File> clips = new ArrayDeque<>();
    private static final AudioAttributes CALL_AUDIO = new AudioAttributes.Builder()  // in-call audio: the earpiece
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private AudioManager am;
    private PowerManager.WakeLock ear;
    private TextView status, log, timer;
    private ScrollView logBox;
    private SwipeToAnswer swipe;
    private LinearLayout controls;
    private Ui.Round speakerBtn, muteBtn, textBtn, end;
    private ObjectAnimator breathe;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Api.prefs(this);  // loads the language picked in Pengaturan
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Ui.BG2);
        getWindow().setNavigationBarColor(Ui.BG);
        int pad = Ui.dp(this, 24);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackground(Ui.screen());
        root.setPadding(pad, Ui.dp(this, 56), pad, Ui.dp(this, 40));

        status = Ui.text(this, "", 15, Ui.MUTED, false);
        root.addView(status);
        TextView who = Ui.text(this, "Claude", 36, Ui.TEXT, false);
        who.setPadding(0, Ui.dp(this, 6), 0, 0);
        root.addView(who);
        timer = Ui.text(this, "", 15, Ui.MUTED, false);
        timer.setGravity(Gravity.CENTER);
        timer.setPadding(0, Ui.dp(this, 4), 0, 0);
        root.addView(timer);

        ImageView avatar = new ImageView(this);
        avatar.setImageResource(R.drawable.logo_fg);
        avatar.setBackground(getDrawable(R.drawable.logo_bg));
        avatar.setClipToOutline(true);
        avatar.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(Ui.dp(this, 120), Ui.dp(this, 120));
        alp.topMargin = Ui.dp(this, 36);
        root.addView(avatar, alp);
        breathe = ObjectAnimator.ofPropertyValuesHolder(avatar,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.07f),
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.07f));
        breathe.setDuration(800);
        breathe.setRepeatCount(ValueAnimator.INFINITE);
        breathe.setRepeatMode(ValueAnimator.REVERSE);

        logBox = new ScrollView(this);
        log = Ui.text(this, "", 15, Ui.MUTED, false);
        log.setLineSpacing(0, 1.15f);
        log.setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 12));
        logBox.addView(log);
        root.addView(logBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        muteBtn = new Ui.Round(this, R.drawable.ic_mic_off, Ui.t("Bisukan", "Mute"), 64, Ui.CARD);
        speakerBtn = new Ui.Round(this, R.drawable.ic_speaker, "Speaker", 64, Ui.CARD);
        textBtn = new Ui.Round(this, R.drawable.ic_subtitles, Ui.t("Teks", "Text"), 64, Ui.CARD);
        for (View v : new View[]{muteBtn, speakerBtn, textBtn})
            controls.addView(v, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        controls.setVisibility(View.GONE);
        root.addView(controls, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        end = new Ui.Round(this, R.drawable.ic_call_end, "", 76, Ui.RED);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dp(this, 36);
        end.icon.setContentDescription(Ui.t("Tutup telepon", "Hang up"));
        root.addView(end, elp);

        swipe = new SwipeToAnswer(this);
        root.addView(swipe, new LinearLayout.LayoutParams(Ui.dp(this, 200), Ui.dp(this, 260)));
        setContentView(root);

        am = getSystemService(AudioManager.class);
        tts = new TextToSpeech(this, s -> {
            int lang = tts.setLanguage(Locale.forLanguageTag(Ui.en() ? "en-US" : "id-ID"));
            tts.setAudioAttributes(CALL_AUDIO);  // the voice is the one picked in Android's text-to-speech settings
            if (lang < 0) h.post(() -> {  // no Indonesian voice: Indonesian would be read with an English accent
                log.append(Ui.t("\n\n⚠️ Suara bahasa Indonesia belum terpasang di HP. Pasang lewat layar yang terbuka.", "\n\n⚠️ The English voice is not installed on this phone. Install it from the screen that opened."));
                try { startActivity(new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)); } catch (Exception ignored) {}
            });
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String u) {}
            @Override public void onDone(String u) { h.post(CallActivity.this::spoke); }
            @Override public void onError(String u) { h.post(CallActivity.this::spoke); }
        });
        if (Api.relay(this)) RelayLink.get(this).onSay = this::pushed;

        swipe.listener = new SwipeToAnswer.Listener() {
            @Override public void answer() { CallActivity.this.answer(); }
            @Override public void decline() { hangup(); }
        };
        end.setOnClickListener(v -> hangup());
        speakerBtn.setOnClickListener(v -> route(!speaker));
        muteBtn.setOnClickListener(v -> { muted = !muted; muteBtn.set(muted); });
        textBtn.setOnClickListener(v -> showText(!textBtn.on));

        if (getIntent().getBooleanExtra("dial", false)) {
            swipe.setVisibility(View.GONE);
            status.setText(Ui.t("Menyambungkan…", "Connecting…"));
            net.execute(() -> {
                try {
                    id = new JSONObject(Api.call(this, "/dial", "{}")).getString("id");
                    h.post(() -> { goLive(); status.setText(Ui.t("Tersambung. Silakan bicara.", "Connected. Go ahead and talk.")); });
                } catch (Exception e) {
                    h.post(() -> status.setText(Ui.t("Gagal menyambung: ", "Couldn't connect: ") + e.getMessage()));
                }
            });
        } else {
            id = getIntent().getStringExtra("id");
            status.setText(Ui.t("Panggilan masuk", "Incoming call"));
            log.setText(getIntent().getStringExtra("text"));  // the report, to read while it rings
            log.setGravity(Gravity.CENTER);
            end.setVisibility(View.GONE);
            breathe.start();
            if (getIntent().getBooleanExtra("answer", false)) answer();  // Angkat on the notification
            else watchForMissed();
        }
    }

    /** While ringing: if the server marks the call missed, stop ringing and close. */
    private void watchForMissed() {
        h.postDelayed(() -> {
            if (live || closed) return;
            net.execute(() -> {
                try {
                    String state = new JSONObject(Api.call(this, "/call/" + id, null)).getString("state");
                    if (!"ringing".equals(state) && !live) h.post(() -> close(Ui.t("Panggilan tak terjawab", "Missed call")));
                } catch (Exception ignored) {
                }
            });
            watchForMissed();
        }, 3000);
    }

    private void answer() {
        RingService.stopRinging(this);
        swipe.setVisibility(View.GONE);
        status.setText(Ui.t("Menyambungkan…", "Connecting…"));
        net.execute(() -> {
            try {
                Api.call(this, "/answer", new JSONObject().put("id", id).toString());
                h.post(() -> { goLive(); log.setText(""); turn("Halo?"); });  // Claude opens with the report
            } catch (Exception e) {
                h.post(() -> close(Ui.t("Gagal mengangkat: ", "Couldn't answer: ") + e.getMessage()));
            }
        });
    }

    /** In-call audio from here on: earpiece, screen off at the ear, microphone open. */
    private void goLive() {
        live = true;
        am.setMode(AudioManager.MODE_IN_COMMUNICATION);
        route(false);
        breathe.end();
        swipe.setVisibility(View.GONE);
        end.setVisibility(View.VISIBLE);
        controls.setVisibility(View.VISIBLE);
        log.setGravity(Gravity.START);
        showText(false);
        liveSince = System.currentTimeMillis();
        clock();
        new Thread(this::mic, "mic").start();
    }

    /** The call's running time, like a phone shows it. */
    private void clock() {
        if (!live) return;
        long s = (System.currentTimeMillis() - liveSince) / 1000;
        timer.setText(String.format(java.util.Locale.ROOT, "%02d:%02d", s / 60, s % 60));
        h.postDelayed(this::clock, 1000);
    }

    /** The written transcript, hidden by default so the screen looks like a call. */
    private void showText(boolean on) {
        textBtn.set(on);
        logBox.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        if (on) logBox.post(() -> logBox.fullScroll(View.FOCUS_DOWN));
    }

    private void route(boolean toSpeaker) {
        speaker = toSpeaker;
        speakerBtn.set(toSpeaker);
        earSensor(live && !toSpeaker);
        if (Build.VERSION.SDK_INT >= 31) {
            int want = toSpeaker ? AudioDeviceInfo.TYPE_BUILTIN_SPEAKER : AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
            for (AudioDeviceInfo d : am.getAvailableCommunicationDevices())
                if (d.getType() == want) { am.setCommunicationDevice(d); return; }
        } else {
            am.setSpeakerphoneOn(toSpeaker);
        }
    }

    /** Screen off when the phone is at your ear, only on the earpiece: on speaker you hold it away and look at it,
     *  and a finger or a case near the sensor turned the screen off. */
    private void earSensor(boolean on) {
        if (on && ear == null) {
            PowerManager pm = getSystemService(PowerManager.class);
            if (pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                ear = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "dering:ear");
                ear.acquire(60 * 60 * 1000L);
            }
        } else if (!on && ear != null) {
            if (ear.isHeld()) ear.release();
            ear = null;
        }
    }

    private boolean claudeTalking() {
        return speaking.get() > 0;
    }

    /** The microphone, for the whole call: in-call capture (echo cancelling on), cut into utterances by Vad. */
    private void mic() {
        AudioRecord ar;
        try {
            int min = AudioRecord.getMinBufferSize(Vad.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, Vad.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, Vad.FRAME * 2 * 10));
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
        } catch (Exception e) {
            h.post(() -> status.setText(Ui.t("Izin mikrofon belum diberikan", "Microphone permission not granted")));
            return;
        }
        if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler aec = AcousticEchoCanceler.create(ar.getAudioSessionId());
            if (aec != null) aec.setEnabled(true);
        }
        if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor ns = NoiseSuppressor.create(ar.getAudioSessionId());
            if (ns != null) ns.setEnabled(true);
        }
        ar.startRecording();
        byte[] frame = new byte[Vad.FRAME * 2];
        boolean over = false;
        while (live && !closed) {
            int got = 0;
            while (got < frame.length && live) {
                int n = ar.read(frame, got, frame.length - got);
                if (n <= 0) break;
                got += n;
            }
            if (got < frame.length || muted) continue;
            boolean talking = claudeTalking() || System.currentTimeMillis() - quietSince < 800;
            vad.strict = talking;
            boolean was = vad.inSpeech();
            byte[] utt = vad.feed(frame.clone());
            if (!was && vad.inSpeech()) {
                over = talking;  // started while Claude talked: may be its echo, the laptop checks
                h.post(() -> status.setText("🎙️ …"));
            }
            // Talking over Claude stops it only once the laptop has heard real words (begin() on the reply): stopping on
            // sound alone let a cough or Claude's own echo cut the report, and the rest of it then played with a gap.
            if (utt != null) {
                boolean o = over;
                h.post(() -> hear(utt, o));
            }
        }
        ar.stop();
        ar.release();
    }

    /** The opening "Halo?" (or any typed text): a real turn at once. */
    private void turn(String said) {
        ask(said, null, false);
    }

    /** Something you said, as audio: the laptop turns it into text first. */
    private void hear(byte[] pcm, boolean over) {
        ask(null, pcm, over);
    }

    private void ask(String said, byte[] pcm, boolean over) {
        if (!live) return;
        int t = ++nextTurn;
        pending = t;
        if (said != null) begin(t);
        if (!claudeTalking()) status.setText(Ui.t("Claude berpikir…", "Claude is thinking…"));
        net.execute(() -> {
            try {
                JSONObject req = new JSONObject().put("id", id).put("turn", t);
                if (pcm != null) req.put("pcm", Seal.b64e(pcm)).put("over", over);
                else req.put("text", said);
                JSONObject r = new JSONObject(Api.call(this, pcm != null ? "/hear" : "/say", req.toString()));
                String heard = r.optString("heard"), say = r.optString("say");
                JSONArray fwd = r.optJSONArray("forwarded");
                boolean streamed = r.optBoolean("streamed");
                h.post(() -> {
                    if (t < turnNo) return;  // a newer turn already started
                    if (heard.isEmpty()) {   // noise, or Claude's own echo
                        if (!claudeTalking()) status.setText(Ui.t("Mendengarkan…", "Listening…"));
                        return;
                    }
                    begin(t);
                    if (pcm != null) log.append(Ui.t("\n\nKamu: ", "\n\nYou: ") + heard);
                    log.append("\n\nClaude: " + say);
                    for (int i = 0; fwd != null && i < fwd.length(); i++) log.append(Ui.t("\n➜ diteruskan: ", "\n➜ passed on: ") + fwd.optString(i));
                    if (textBtn.on) logBox.post(() -> logBox.fullScroll(View.FOCUS_DOWN));
                    if (!streamed) speak(say);
                    else if (!claudeTalking()) status.setText(Ui.t("Mendengarkan…", "Listening…"));
                });
            } catch (Exception e) {
                h.post(() -> {
                    if (t < turnNo) return;
                    log.append("\n\n⚠️ " + e.getMessage());
                    status.setText(Ui.t("Mendengarkan…", "Listening…"));
                });
            }
        });
    }

    /** Turn t is real: stop what Claude was saying for an older turn. */
    private void begin(int t) {
        if (t > turnNo) {
            turnNo = t;
            shush();
        }
    }

    /** A sentence pushed through the relay while Claude is still writing the rest, with its audio if the laptop has a voice. */
    private void pushed(JSONObject s) {
        h.post(() -> {
            int t = s.optInt("turn", -1);
            if (!s.optString("call").equals(id)) return;
            if (t == pending) begin(t);  // its first sentence: this turn was real speech
            if (t != turnNo) return;
            String text = s.optString("text"), audio = s.optString("audio");
            if (audio.isEmpty()) speak(text); else play(text, audio);
        });
    }

    private boolean saying(String text) {
        if (!live || text.isEmpty()) return false;
        status.setText(Ui.t("Claude bicara…", "Claude is talking…"));
        speaking.incrementAndGet();
        return true;
    }

    /** The phone's own voice (picked in Android's text-to-speech settings). */
    private void speak(String text) {
        if (saying(text)) tts.speak(text, TextToSpeech.QUEUE_ADD, null, "u" + System.nanoTime());
    }

    private void play(String text, String audio) {
        if (!saying(text)) return;
        File f = new File(getCacheDir(), "say" + System.nanoTime() + ".mp3");
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(Base64.decode(audio, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP));
        } catch (Exception e) {
            speaking.decrementAndGet();
            speak(text);
            return;
        }
        clips.add(f);
        if (player == null) nextClip();
    }

    private void nextClip() {
        File f = clips.poll();
        if (f == null) return;
        MediaPlayer mp = new MediaPlayer();
        player = mp;
        Runnable done = () -> { mp.release(); f.delete(); if (player == mp) { player = null; spoke(); nextClip(); } };
        mp.setOnCompletionListener(x -> done.run());
        mp.setOnErrorListener((x, what, extra) -> { done.run(); return true; });
        try {
            mp.setAudioAttributes(CALL_AUDIO);
            mp.setDataSource(f.getPath());
            mp.prepare();
            mp.start();
        } catch (Exception e) {
            done.run();
        }
    }

    private void spoke() {
        if (speaking.decrementAndGet() <= 0) {
            speaking.set(0);
            quietSince = System.currentTimeMillis();
            if (live) status.setText(Ui.t("Mendengarkan…", "Listening…"));
        }
    }

    /** Stop Claude mid-sentence: you talked over it, or a new turn starts. */
    private void shush() {
        if (speaking.get() > 0) {
            tts.stop();
            if (player != null) { player.release(); player = null; }
            for (File f : clips) f.delete();
            clips.clear();
            speaking.set(0);
            quietSince = System.currentTimeMillis();
        }
    }

    private void hangup() {
        String callId = id;
        if (callId != null) new Thread(() -> {  // not behind a /say that is still waiting for Claude
            try { Api.call(this, "/hangup", new JSONObject().put("id", callId).toString()); } catch (Exception ignored) {}
        }).start();
        close(Ui.t("Panggilan selesai", "Call ended"));
    }

    private void close(String why) {
        if (closed) return;
        boolean wasLive = live;
        closed = true;
        live = false;  // the mic thread stops
        RingService.stopRinging(this);
        shush();
        if (wasLive) {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice(); else am.setSpeakerphoneOn(false);
            am.setMode(AudioManager.MODE_NORMAL);
        }
        earSensor(false);
        status.setText(why);
        h.postDelayed(this::finish, 1200);
    }

    @Override
    protected void onDestroy() {
        if (!closed) hangup();
        if (Api.relay(this)) RelayLink.get(this).onSay = null;
        h.removeCallbacksAndMessages(null);
        tts.shutdown();
        net.shutdown();
        super.onDestroy();
    }
}
