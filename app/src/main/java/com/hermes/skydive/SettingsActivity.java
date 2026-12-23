package com.hermes.skydive;

import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SettingsActivity extends AppCompatActivity {

    private EditText etBaseUrl, etApiKey, etModel, etSteps;
    private Switch swVision, swConfirm;
    private TextView tvTest;
    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private boolean userPickedPreset = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_settings);

        etBaseUrl = findViewById(R.id.etBaseUrl);
        etApiKey = findViewById(R.id.etApiKey);
        etModel = findViewById(R.id.etModel);
        etSteps = findViewById(R.id.etSteps);
        swVision = findViewById(R.id.swVision);
        swConfirm = findViewById(R.id.swConfirm);
        tvTest = findViewById(R.id.tvTest);
        Spinner sp = findViewById(R.id.spProvider);

        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, Prefs.PRESET_NAMES);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);

        Prefs p = new Prefs(this);
        etBaseUrl.setText(p.baseUrl());
        etApiKey.setText(p.apiKey());
        etModel.setText(p.model());
        swVision.setChecked(p.vision());
        swConfirm.setChecked(p.confirm());
        etSteps.setText(String.valueOf(p.maxSteps()));

        for (int i = 0; i < Prefs.PRESET_URLS.length; i++) {
            if (Prefs.PRESET_URLS[i].equals(p.baseUrl())) { sp.setSelection(i); break; }
        }

        sp.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                userPickedPreset = true;
                return false;
            }
        });
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (!userPickedPreset) return;
                if (pos < Prefs.PRESET_URLS.length) {
                    etBaseUrl.setText(Prefs.PRESET_URLS[pos]);
                    etModel.setText(Prefs.PRESET_MODELS[pos]);
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });

        findViewById(R.id.btnSave).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { save(); finish(); }
        });
        findViewById(R.id.btnTest).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { test(); }
        });
    }

    private void save() {
        int steps = 15;
        try { steps = Integer.parseInt(etSteps.getText().toString().trim()); } catch (Exception ignored) { }
        new Prefs(this).save(etBaseUrl.getText().toString(), etApiKey.getText().toString(),
                etModel.getText().toString(), swVision.isChecked(), swConfirm.isChecked(), steps);
        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
    }

    private void test() {
        tvTest.setText("Testing…");
        final String url = etBaseUrl.getText().toString().trim();
        final String key = etApiKey.getText().toString().trim();
        final String model = etModel.getText().toString().trim();
        ex.execute(new Runnable() {
            @Override public void run() {
                String out;
                try {
                    JSONArray msgs = new JSONArray();
                    msgs.put(new JSONObject().put("role", "user").put("content", "Reply with the single word: OK"));
                    String r = LlmClient.chat(url, key, model, msgs, 400);
                    out = "✓ " + model + " → " + LlmClient.trunc(r.replace('\n', ' '), 140);
                } catch (Exception e) {
                    out = "✗ " + e.getMessage();
                }
                final String f = out;
                runOnUiThread(new Runnable() {
                    @Override public void run() { tvTest.setText(f); }
                });
            }
        });
    }
}
