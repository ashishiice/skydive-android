package com.hermes.skydive;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;

public class MainActivity extends AppCompatActivity {

    private TextView tvStatus, tvLog;
    private EditText etTask;
    private Button btnRun, btnStop, btnSettings, btnAccess;
    private ImageButton btnMic;
    private LinearLayout bannerAccess;
    private ScrollView scrollLog;

    private final Handler h = new Handler(Looper.getMainLooper());
    private SpeechRecognizer sr;
    private boolean listening = false;
    private int lastLogSize = -1;
    private String lastStatus = "";

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            String st = AgentFgService.status;
            if (!st.equals(lastStatus)) {
                lastStatus = st;
                tvStatus.setText(st);
            }
            int n = AgentFgService.log.size();
            if (n != lastLogSize) {
                lastLogSize = n;
                StringBuilder sb = new StringBuilder();
                synchronized (AgentFgService.log) {
                    for (String line : AgentFgService.log) sb.append(line).append('\n');
                }
                tvLog.setText(sb.toString());
                scrollLog.post(new Runnable() {
                    @Override public void run() { scrollLog.fullScroll(View.FOCUS_DOWN); }
                });
            }
            bannerAccess.setVisibility(AgentService.isReady() ? View.GONE : View.VISIBLE);
            btnStop.setVisibility(AgentFgService.running ? View.VISIBLE : View.GONE);
            btnRun.setVisibility(AgentFgService.running ? View.GONE : View.VISIBLE);
            h.postDelayed(this, 350);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvStatus = findViewById(R.id.tvStatus);
        tvLog = findViewById(R.id.tvLog);
        etTask = findViewById(R.id.etTask);
        btnRun = findViewById(R.id.btnRun);
        btnStop = findViewById(R.id.btnStop);
        btnSettings = findViewById(R.id.btnSettings);
        btnAccess = findViewById(R.id.btnAccess);
        btnMic = findViewById(R.id.btnMic);
        bannerAccess = findViewById(R.id.bannerAccess);
        scrollLog = findViewById(R.id.scrollLog);

        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(MainActivity.this, SettingsActivity.class)); }
        });
        btnAccess.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });
        btnRun.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startTask(etTask.getText().toString()); }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(MainActivity.this, AgentFgService.class);
                i.setAction(AgentFgService.ACTION_STOP);
                startService(i);
            }
        });
        btnMic.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onMic(); }
        });

        if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{"android.permission.POST_NOTIFICATIONS"}, 42);
        }
        h.post(poll);
        handleVoiceIntent();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleVoiceIntent();
    }

    private void handleVoiceIntent() {
        Intent in = getIntent();
        if (in != null && in.getBooleanExtra("voice", false)) {
            in.removeExtra("voice");
            h.postDelayed(new Runnable() {
                @Override public void run() { onMic(); }
            }, 600);
        }
    }

    private void startTask(String task) {
        final String t = task == null ? "" : task.trim();
        if (t.isEmpty()) {
            Toast.makeText(this, "Tell Skydive what to do first", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!AgentService.isReady()) {
            Toast.makeText(this, "Turn on the Skydive accessibility service first", Toast.LENGTH_LONG).show();
            startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        Prefs p = new Prefs(this);
        String url = p.baseUrl();
        boolean local = url.contains("localhost") || url.contains("127.0.0.1") || url.contains("192.168.");
        if (p.apiKey().isEmpty() && !local) {
            Toast.makeText(this, "Add your API key in Settings first", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        Intent i = new Intent(this, AgentFgService.class);
        i.setAction(AgentFgService.ACTION_START);
        i.putExtra("task", t);
        ContextCompat.startForegroundService(this, i);
    }

    private void onMic() {
        if (listening) {
            try { sr.stopListening(); } catch (Exception ignored) { }
            listening = false;
            btnMic.setAlpha(1f);
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, 41);
            return;
        }
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {
                    listening = true;
                    btnMic.setAlpha(0.55f);
                    tvStatus.setText("Listening…");
                }
                @Override public void onBeginningOfSpeech() { }
                @Override public void onRmsChanged(float rmsdB) { }
                @Override public void onBufferReceived(byte[] buffer) { }
                @Override public void onEndOfSpeech() { }
                @Override public void onError(int error) {
                    listening = false;
                    btnMic.setAlpha(1f);
                    tvStatus.setText("Idle");
                    if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        Toast.makeText(MainActivity.this, "Voice error " + error, Toast.LENGTH_SHORT).show();
                    }
                }
                @Override public void onResults(Bundle results) {
                    listening = false;
                    btnMic.setAlpha(1f);
                    tvStatus.setText("Idle");
                    ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty()) {
                        String said = list.get(0);
                        etTask.setText(said);
                        startTask(said);
                    }
                }
                @Override public void onPartialResults(Bundle partialResults) {
                    ArrayList<String> list = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (list != null && !list.isEmpty()) etTask.setText(list.get(0));
                }
                @Override public void onEvent(int eventType, Bundle params) { }
            });
        }
        Intent ri = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        ri.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        ri.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
        ri.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        ri.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        try {
            sr.startListening(ri);
        } catch (Exception e) {
            Toast.makeText(this, "Speech unavailable: " + e, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (listening && sr != null) {
            try { sr.stopListening(); } catch (Exception ignored) { }
            listening = false;
            btnMic.setAlpha(1f);
        }
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacks(poll);
        if (sr != null) sr.destroy();
        super.onDestroy();
    }
}
