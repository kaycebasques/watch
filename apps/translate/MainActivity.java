package dev.kayce.watch.translate;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
  private static final String TAG = "TranslateApp";
  private static final int REQUEST_RECORD_AUDIO = 1001;
  private static final int SAMPLE_RATE_HZ = 16000;
  private static final int MIN_RECORD_BYTES = SAMPLE_RATE_HZ * 2 / 4; // 0.25s of 16-bit mono PCM
  private static final long MAX_RECORD_MS = 30_000L;

  private static final int COLOR_BG = Color.BLACK;
  private static final int COLOR_SUBTITLE = Color.parseColor("#9AA0A6");
  private static final int COLOR_REC = Color.parseColor("#F28B82");
  private static final int COLOR_STOP_BTN = Color.parseColor("#EA4335");
  private static final int COLOR_PRIMARY_BTN = Color.parseColor("#1A73E8");
  private static final int COLOR_SECONDARY_BTN = Color.parseColor("#3C4043");
  private static final int COLOR_ERROR = Color.parseColor("#F28B82");

  private enum State {
    LISTENING,
    TRANSLATING,
    PLAYING,
    READY,
    ERROR,
  }

  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private final AtomicBoolean recording = new AtomicBoolean(false);

  private TextView headerView;
  private TextView bodyView;
  private Button primaryButton;
  private Button secondaryButton;

  private AudioManager audioManager;
  private AudioFocusRequest audioFocusRequest;
  private AudioRecord audioRecord;
  private Thread recordThread;
  private ByteArrayOutputStream pcmBuffer;
  private long recordStartElapsedMs;

  private MediaPlayer mediaPlayer;
  private File lastAudioFile;
  private Future<?> translateTask;
  private State currentState = State.READY;
  private boolean autoStartPending = true;
  private boolean awaitingPermissionResult = false;

  private final Runnable timerTick =
      new Runnable() {
        @Override
        public void run() {
          if (!recording.get()) {
            return;
          }
          long elapsedMs = SystemClock.elapsedRealtime() - recordStartElapsedMs;
          if (elapsedMs >= MAX_RECORD_MS) {
            stopListeningAndTranslate();
            return;
          }
          long totalSec = elapsedMs / 1000;
          long min = totalSec / 60;
          long sec = totalSec % 60;
          headerView.setText(String.format(Locale.US, "● %d:%02d", min, sec));
          mainHandler.postDelayed(this, 250);
        }
      };

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    setVolumeControlStream(AudioManager.STREAM_MUSIC);
    audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
    lastAudioFile = new File(getCacheDir(), "translation.wav");

    setContentView(buildUi());

    if (TranslateConfig.GEMINI_API_KEY.trim().isEmpty()) {
      autoStartPending = false;
      showError("Missing GEMINI_API_KEY.\nSet it in .bazelrc.user and rebuild.");
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (autoStartPending && !awaitingPermissionResult) {
      autoStartPending = false;
      ensurePermissionAndStartListening();
    }
  }

  @Override
  protected void onPause() {
    super.onPause();
    abortRecording();
    cancelTranslation();
    stopPlayback();
    setKeepScreenOn(false);
    if (currentState == State.LISTENING || currentState == State.TRANSLATING) {
      updateUi(State.READY, "EN → PT-BR", "Tap Speak to translate");
    }
  }

  @Override
  protected void onStop() {
    super.onStop();
    if (!awaitingPermissionResult && !TranslateConfig.GEMINI_API_KEY.trim().isEmpty()) {
      autoStartPending = true;
    }
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    mainHandler.removeCallbacksAndMessages(null);
    abortRecording();
    cancelTranslation();
    stopPlayback();
    executor.shutdownNow();
  }

  private View buildUi() {
    int widthPx = getResources().getDisplayMetrics().widthPixels;
    int heightPx = getResources().getDisplayMetrics().heightPixels;
    int minDim = Math.min(widthPx, heightPx);
    boolean isRound = getResources().getConfiguration().isScreenRound();
    int padH = isRound ? (int) (minDim * 0.12f) : dp(12);
    int padTop = isRound ? (int) (minDim * 0.11f) : dp(10);
    int padBottom = isRound ? (int) (minDim * 0.12f) : dp(10);

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setGravity(Gravity.CENTER_HORIZONTAL);
    root.setBackgroundColor(COLOR_BG);
    root.setPadding(padH, padTop, padH, padBottom);

    headerView = new TextView(this);
    headerView.setText("EN → PT-BR");
    headerView.setTextColor(COLOR_SUBTITLE);
    headerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    headerView.setTypeface(Typeface.DEFAULT_BOLD);
    headerView.setGravity(Gravity.CENTER);
    root.addView(
        headerView,
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

    ScrollView scrollView = new ScrollView(this);
    scrollView.setFillViewport(true);
    scrollView.setVerticalScrollBarEnabled(false);

    bodyView = new TextView(this);
    bodyView.setText("Starting...");
    bodyView.setTextColor(Color.WHITE);
    bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
    bodyView.setGravity(Gravity.CENTER);
    bodyView.setPadding(dp(4), dp(6), dp(4), dp(6));
    scrollView.addView(
        bodyView,
        new ScrollView.LayoutParams(
            ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

    LinearLayout.LayoutParams scrollParams =
        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f);
    root.addView(scrollView, scrollParams);

    LinearLayout buttonRow = new LinearLayout(this);
    buttonRow.setOrientation(LinearLayout.HORIZONTAL);
    buttonRow.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams rowParams =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    rowParams.topMargin = dp(4);
    root.addView(buttonRow, rowParams);

    secondaryButton = createPillButton("Replay", COLOR_SECONDARY_BTN);
    secondaryButton.setVisibility(View.GONE);
    secondaryButton.setOnClickListener(v -> replayLastAudio());
    LinearLayout.LayoutParams secParams =
        new LinearLayout.LayoutParams(0, dp(40), 1.0f);
    secParams.rightMargin = dp(6);
    buttonRow.addView(secondaryButton, secParams);

    primaryButton = createPillButton("Stop", COLOR_STOP_BTN);
    primaryButton.setOnClickListener(v -> onPrimaryButtonClick());
    LinearLayout.LayoutParams priParams =
        new LinearLayout.LayoutParams(0, dp(40), 1.0f);
    buttonRow.addView(primaryButton, priParams);

    return root;
  }

  private Button createPillButton(String label, int fillColor) {
    Button button = new Button(this);
    button.setText(label);
    button.setAllCaps(false);
    button.setTextColor(Color.WHITE);
    button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
    button.setTypeface(Typeface.DEFAULT_BOLD);
    button.setPadding(dp(10), 0, dp(10), 0);
    button.setMinHeight(0);
    button.setMinimumHeight(0);
    button.setMinWidth(0);
    button.setMinimumWidth(0);
    setPillBackground(button, fillColor);
    return button;
  }

  private void setPillBackground(View view, int color) {
    GradientDrawable bg = new GradientDrawable();
    bg.setShape(GradientDrawable.RECTANGLE);
    bg.setCornerRadius(dp(20));
    bg.setColor(color);
    view.setBackground(bg);
  }

  private void onPrimaryButtonClick() {
    switch (currentState) {
      case LISTENING:
        stopListeningAndTranslate();
        break;
      case TRANSLATING:
        cancelTranslation();
        updateUi(State.READY, "EN → PT-BR", "Cancelled.\nTap Speak to try again.");
        break;
      case PLAYING:
      case READY:
      case ERROR:
        ensurePermissionAndStartListening();
        break;
    }
  }

  private void ensurePermissionAndStartListening() {
    if (TranslateConfig.GEMINI_API_KEY.trim().isEmpty()) {
      showError("Missing GEMINI_API_KEY.\nSet it in .bazelrc.user and rebuild.");
      return;
    }
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        != PackageManager.PERMISSION_GRANTED) {
      awaitingPermissionResult = true;
      updateUi(State.READY, "EN → PT-BR", "Allow microphone permission...");
      requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
      return;
    }
    startListening();
  }

  @Override
  public void onRequestPermissionsResult(
      int requestCode, String[] permissions, int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    if (requestCode == REQUEST_RECORD_AUDIO) {
      awaitingPermissionResult = false;
      if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
        startListening();
      } else {
        showError("Microphone permission denied.\nTap Speak to allow.");
      }
    }
  }

  private void startListening() {
    stopPlayback();
    cancelTranslation();
    abortRecording();

    int minBuf =
        AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
    if (minBuf <= 0) {
      showError("AudioRecord unavailable on this device.");
      return;
    }
    int bufferSize = Math.max(minBuf * 2, SAMPLE_RATE_HZ);

    AudioRecord recorder = createAudioRecord(bufferSize);
    if (recorder == null) {
      showError("Could not initialize microphone.");
      return;
    }

    audioRecord = recorder;
    pcmBuffer = new ByteArrayOutputStream(SAMPLE_RATE_HZ * 2 * 4);
    recording.set(true);
    recordStartElapsedMs = SystemClock.elapsedRealtime();

    try {
      recorder.startRecording();
    } catch (IllegalStateException e) {
      Log.e(TAG, "Failed to start recording", e);
      abortRecording();
      showError("Mic start failed: " + e.getMessage());
      return;
    }

    setKeepScreenOn(true);
    updateUi(State.LISTENING, "● 0:00", "Listening...");
    mainHandler.post(timerTick);

    recordThread =
        new Thread(
            () -> {
              byte[] chunk = new byte[4096];
              while (recording.get()) {
                int read = recorder.read(chunk, 0, chunk.length);
                if (read > 0) {
                  synchronized (pcmBuffer) {
                    pcmBuffer.write(chunk, 0, read);
                  }
                } else if (read < 0) {
                  Log.w(TAG, "AudioRecord.read returned " + read);
                  break;
                }
              }
            },
            "translate-recorder");
    recordThread.start();
  }

  private AudioRecord createAudioRecord(int bufferSize) {
    int[] sources = {
      MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC,
    };
    for (int source : sources) {
      try {
        AudioRecord candidate =
            new AudioRecord(
                source,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize);
        if (candidate.getState() == AudioRecord.STATE_INITIALIZED) {
          return candidate;
        }
        candidate.release();
      } catch (SecurityException | IllegalArgumentException e) {
        Log.w(TAG, "AudioRecord init failed for source " + source, e);
      }
    }
    return null;
  }

  private void stopListeningAndTranslate() {
    if (!recording.getAndSet(false)) {
      return;
    }
    mainHandler.removeCallbacks(timerTick);

    AudioRecord recorder = audioRecord;
    audioRecord = null;
    if (recorder != null) {
      try {
        recorder.stop();
      } catch (IllegalStateException ignored) {
        // Already stopped.
      }
    }

    Thread thread = recordThread;
    recordThread = null;
    if (thread != null) {
      try {
        thread.join(500);
      } catch (InterruptedException ignored) {
        Thread.currentThread().interrupt();
      }
    }

    if (recorder != null) {
      recorder.release();
    }

    byte[] pcmBytes;
    if (pcmBuffer != null) {
      synchronized (pcmBuffer) {
        pcmBytes = pcmBuffer.toByteArray();
      }
      pcmBuffer = null;
    } else {
      pcmBytes = new byte[0];
    }

    if (pcmBytes.length < MIN_RECORD_BYTES) {
      setKeepScreenOn(false);
      updateUi(State.READY, "EN → PT-BR", "Recording too short.\nTap Speak to try again.");
      return;
    }

    byte[] englishWav = WavUtil.pcm16MonoToWav(pcmBytes, SAMPLE_RATE_HZ);
    updateUi(State.TRANSLATING, "EN → PT-BR", "Translating...");

    GeminiTranslator translator = new GeminiTranslator(TranslateConfig.GEMINI_API_KEY);
    translateTask =
        executor.submit(
            () -> {
              try {
                GeminiTranslator.Result result =
                    translator.translateEnglishAudioToBrazilianPortuguese(
                        englishWav,
                        status ->
                            mainHandler.post(
                                () -> {
                                  if (currentState == State.TRANSLATING) {
                                    bodyView.setText(status);
                                  }
                                }));
                writeFile(lastAudioFile, result.wavAudio);
                mainHandler.post(() -> onTranslationReady(result.portugueseText));
              } catch (IOException e) {
                Log.e(TAG, "Translation failed", e);
                mainHandler.post(
                    () -> {
                      if (currentState == State.TRANSLATING) {
                        showError(e.getMessage() != null ? e.getMessage() : "Translation failed");
                      }
                    });
              }
            });
  }

  private void onTranslationReady(String portugueseText) {
    String header = isMediaMuted() ? "PT-BR · muted" : "PT-BR";
    updateUi(State.PLAYING, header, portugueseText);
    playAudioFile(lastAudioFile);
  }

  private void replayLastAudio() {
    if (lastAudioFile == null || !lastAudioFile.exists()) {
      return;
    }
    String header = isMediaMuted() ? "PT-BR · muted" : "PT-BR";
    updateUi(State.PLAYING, header, bodyView.getText().toString());
    playAudioFile(lastAudioFile);
  }

  private boolean isMediaMuted() {
    return audioManager != null && audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0;
  }

  private void playAudioFile(File audioFile) {
    stopPlayback();

    AudioAttributes attributes =
        new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();

    if (audioManager != null) {
      audioFocusRequest =
          new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
              .setAudioAttributes(attributes)
              .build();
      audioManager.requestAudioFocus(audioFocusRequest);
    }

    MediaPlayer player = new MediaPlayer();
    mediaPlayer = player;
    setKeepScreenOn(true);
    try {
      player.setAudioAttributes(attributes);
      player.setDataSource(audioFile.getAbsolutePath());
      player.setOnCompletionListener(
          mp -> {
            stopPlayback();
            setKeepScreenOn(false);
            if (currentState == State.PLAYING) {
              updateUi(State.READY, "PT-BR", bodyView.getText().toString());
            }
          });
      player.setOnErrorListener(
          (mp, what, extra) -> {
            Log.e(TAG, "MediaPlayer error what=" + what + " extra=" + extra);
            stopPlayback();
            setKeepScreenOn(false);
            showError("Audio playback failed (" + what + ")");
            return true;
          });
      player.prepare();
      player.start();
    } catch (IOException e) {
      Log.e(TAG, "Failed to play WAV", e);
      stopPlayback();
      setKeepScreenOn(false);
      showError("Playback error: " + e.getMessage());
    }
  }

  private void stopPlayback() {
    MediaPlayer player = mediaPlayer;
    mediaPlayer = null;
    if (player != null) {
      try {
        if (player.isPlaying()) {
          player.stop();
        }
      } catch (IllegalStateException ignored) {
        // Ignore if already stopped.
      }
      player.release();
    }
    if (audioManager != null && audioFocusRequest != null) {
      audioManager.abandonAudioFocusRequest(audioFocusRequest);
      audioFocusRequest = null;
    }
  }

  private void abortRecording() {
    recording.set(false);
    mainHandler.removeCallbacks(timerTick);
    AudioRecord recorder = audioRecord;
    audioRecord = null;
    if (recorder != null) {
      try {
        recorder.stop();
      } catch (IllegalStateException ignored) {
        // Ignore.
      }
      recorder.release();
    }
    Thread thread = recordThread;
    recordThread = null;
    if (thread != null) {
      thread.interrupt();
    }
    pcmBuffer = null;
  }

  private void cancelTranslation() {
    Future<?> task = translateTask;
    translateTask = null;
    if (task != null) {
      task.cancel(true);
    }
  }

  private void showError(String message) {
    setKeepScreenOn(false);
    updateUi(State.ERROR, "Error", message);
  }

  private void updateUi(State state, String header, String body) {
    currentState = state;
    headerView.setText(header);
    bodyView.setText(body);

    boolean hasReplay = lastAudioFile != null && lastAudioFile.exists() && lastAudioFile.length() > 44;

    switch (state) {
      case LISTENING:
        headerView.setTextColor(COLOR_REC);
        bodyView.setTextColor(Color.WHITE);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        primaryButton.setText("Stop");
        setPillBackground(primaryButton, COLOR_STOP_BTN);
        secondaryButton.setVisibility(View.GONE);
        break;
      case TRANSLATING:
        headerView.setTextColor(COLOR_SUBTITLE);
        bodyView.setTextColor(Color.WHITE);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        primaryButton.setText("Cancel");
        setPillBackground(primaryButton, COLOR_SECONDARY_BTN);
        secondaryButton.setVisibility(View.GONE);
        break;
      case PLAYING:
      case READY:
        headerView.setTextColor(COLOR_SUBTITLE);
        bodyView.setTextColor(Color.WHITE);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        primaryButton.setText("Speak");
        setPillBackground(primaryButton, COLOR_PRIMARY_BTN);
        secondaryButton.setVisibility(hasReplay ? View.VISIBLE : View.GONE);
        break;
      case ERROR:
        headerView.setTextColor(COLOR_ERROR);
        bodyView.setTextColor(COLOR_ERROR);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        primaryButton.setText("Speak");
        setPillBackground(primaryButton, COLOR_PRIMARY_BTN);
        secondaryButton.setVisibility(View.GONE);
        break;
    }
  }

  private void setKeepScreenOn(boolean keepOn) {
    if (keepOn) {
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    } else {
      getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
  }

  private int dp(int value) {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }

  private static void writeFile(File file, byte[] bytes) throws IOException {
    try (FileOutputStream out = new FileOutputStream(file)) {
      out.write(bytes);
    }
  }
}
