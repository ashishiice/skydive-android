package com.hermes.skydive;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.IBinder;
import android.util.Base64;

import androidx.core.app.NotificationCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Foreground service that runs the Skydive loop: screenshot + screen tree -> LLM -> action -> repeat.
 */
public class AgentFgService extends Service {
    public static final String ACTION_START = "com.hermes.skydive.START";
    public static final String ACTION_STOP = "com.hermes.skydive.STOP";
    public static final String ACTION_YES = "com.hermes.skydive.YES";
    public static final String ACTION_NO = "com.hermes.skydive.NO";

    public static volatile boolean running = false;
    public static volatile String status = "Idle";
    public static final List<String> log = Collections.synchronizedList(new ArrayList<String>());

    private static final String CH = "skydive";
    private static final String CH_CONFIRM = "skydive_confirm";
    private static final int NOTIF_ONGOING = 1000;
    private static final int NOTIF_CONFIRM = 1001;

    private static final ArrayBlockingQueue<String> CONFIRM = new ArrayBlockingQueue<>(1);

    private static final Pattern RISKY = Pattern.compile(
            "(?i)(\\b)(send|pay|payment|pay now|buy|checkout|order|place order|delete|remove|confirm|submit|transfer|book|publish|share|call|dial|logout|log out|sign out|uninstall|reset|clear|accept|subscribe|purchase|proceed|place your order)(\\b)");

    private volatile boolean stopping = false;
    private Thread worker;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            if (nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(new NotificationChannel(CH, "Skydive", NotificationManager.IMPORTANCE_LOW));
            }
            if (nm.getNotificationChannel(CH_CONFIRM) == null) {
                NotificationChannel hc = new NotificationChannel(CH_CONFIRM, "Skydive confirmations",
                        NotificationManager.IMPORTANCE_HIGH);
                hc.enableVibration(true);
                nm.createNotificationChannel(hc);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent == null ? null : intent.getAction();
        if (ACTION_YES.equals(act)) { CONFIRM.offer("yes"); return START_NOT_STICKY; }
        if (ACTION_NO.equals(act)) { CONFIRM.offer("no"); return START_NOT_STICKY; }
        if (ACTION_STOP.equals(act)) {
            stopping = true;
            CONFIRM.offer("no");
            status = "Stopping…";
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(act)) {
            String task = intent.getStringExtra("task");
            task = task == null ? "" : task.trim();
            if (task.isEmpty()) return START_NOT_STICKY;
            startForegroundCompat(buildOngoing("Starting…"));
            if (worker != null && worker.isAlive()) {
                stopping = true;
                try { worker.join(1500); } catch (Exception ignored) { }
            }
            stopping = false;
            final String t = task;
            worker = new Thread(new Runnable() {
                @Override public void run() { runTask(t); }
            }, "skydive-worker");
            worker.start();
            return START_STICKY;
        }
        return START_NOT_STICKY;
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ONGOING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ONGOING, n);
        }
    }

    @Override
    public void onDestroy() {
        stopping = true;
        super.onDestroy();
    }

    // ------------------------------------------------------------------ loop

    private void runTask(String task) {
        running = true;
        log.clear();
        log.add("TASK: " + task);
        Prefs p = new Prefs(this);
        boolean vision = p.vision();
        boolean confirm = p.confirm();
        int maxSteps = p.maxSteps();
        JSONArray turns = new JSONArray();
        try {
            for (int step = 1; step <= maxSteps && !stopping; step++) {
                AgentService as = AgentService.get();
                if (as == null) {
                    setStatus("Accessibility service is off");
                    log.add("✗ Enable the Skydive accessibility service (Settings → Accessibility)");
                    break;
                }
                AgentService.Snap s = as.snapshot();
                if (s == null) {
                    setStatus("Waiting for a screen…");
                    sleep(800);
                    step--;
                    continue;
                }

                StringBuilder ub = new StringBuilder();
                ub.append("STEP ").append(step).append(" of ").append(maxSteps)
                        .append("\nAPP: ").append(s.app)
                        .append("\nSCREEN ").append(s.w).append('x').append(s.h).append(":\n")
                        .append(s.text);

                JSONObject screenMsg = new JSONObject();
                screenMsg.put("role", "user");
                String b64 = null;
                if (vision) {
                    Bitmap shot = as.takeShot();
                    b64 = jpeg64(shot);
                }
                if (b64 != null) {
                    JSONArray parts = new JSONArray();
                    parts.put(new JSONObject().put("type", "text").put("text", ub.toString()));
                    JSONObject img = new JSONObject();
                    img.put("type", "image_url");
                    img.put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + b64));
                    parts.put(img);
                    screenMsg.put("content", parts);
                } else {
                    screenMsg.put("content", ub.toString());
                }

                JSONArray msgs = new JSONArray();
                msgs.put(new JSONObject().put("role", "system").put("content", Prompts.SYSTEM));
                for (int i = 0; i < turns.length(); i++) msgs.put(turns.get(i));
                msgs.put(screenMsg);

                setStatus("Thinking… (step " + step + "/" + maxSteps + ")");
                String reply;
                try {
                    reply = LlmClient.chat(p.baseUrl(), p.apiKey(), p.model(), msgs, 1200);
                } catch (Exception e) {
                    String em = String.valueOf(e.getMessage());
                    boolean looksVisionError = em.contains("image") || em.contains("vision") || em.contains("multimodal");
                    if (vision && looksVisionError) {
                        vision = false;
                        log.add("⚠ model rejected the screenshot — continuing text-only");
                        step--;
                        continue;
                    }
                    log.add("✗ LLM error: " + em);
                    setStatus("LLM error");
                    break;
                }

                JSONObject act = extractJson(reply);
                if (act == null) {
                    log.add("⚠ non-JSON reply: " + LlmClient.trunc(reply == null ? "" : reply.replace('\n', ' '), 160));
                    turns.put(new JSONObject().put("role", "assistant").put("content", reply == null ? "" : reply));
                    turns.put(new JSONObject().put("role", "user")
                            .put("content", "Your reply was not a single JSON object. Answer with ONE JSON object only."));
                    continue;
                }
                String action = act.optString("action", "").toLowerCase();
                String thought = act.optString("thought", "");
                log.add("step " + step + " ▸ " + (thought.isEmpty() ? "" : thought + "  ") + act.toString());
                turns.put(new JSONObject().put("role", "assistant").put("content", act.toString()));

                if (action.equals("done")) {
                    log.add("✓ " + act.optString("summary", "Done"));
                    setStatus("Done");
                    break;
                }
                if (action.equals("wait")) {
                    double secs = act.optDouble("seconds", 1.5);
                    if (secs > 8) secs = 8;
                    sleep((long) (secs * 1000));
                    turns.put(new JSONObject().put("role", "user")
                            .put("content", "RESULT: waited " + secs + " s. New SCREEN below."));
                    continue;
                }
                if (confirm && isRisky(act, s)) {
                    setStatus("Waiting for your OK…");
                    boolean ok = askConfirm(describe(act, s));
                    if (!ok) {
                        log.add("✗ denied by user");
                        turns.put(new JSONObject().put("role", "user")
                                .put("content", "RESULT: the user DENIED this action. Do not repeat it — pick another way or finish."));
                        continue;
                    }
                    setStatus("Thinking… (step " + step + "/" + maxSteps + ")");
                }

                String res;
                try { res = as.act(act); } catch (Exception e) { res = "ERROR " + e; }
                log.add("   → " + res);
                turns.put(new JSONObject().put("role", "user")
                        .put("content", "RESULT: " + res + "\nThe screen may have changed — read the new SCREEN and decide the next action."));

                if (turns.length() > 24) {
                    JSONArray nt = new JSONArray();
                    for (int i = turns.length() - 24; i < turns.length(); i++) nt.put(turns.get(i));
                    turns = nt;
                }
                sleep(900);
            }
            if (stopping) {
                log.add("■ stopped");
                setStatus("Stopped");
            }
        } catch (Exception e) {
            log.add("✗ error: " + e);
            setStatus("Error");
        }
        running = false;
        try { stopForeground(true); } catch (Exception ignored) { }
        stopSelf();
    }

    // ------------------------------------------------------------------ confirm + notifications

    private boolean isRisky(JSONObject act, AgentService.Snap s) {
        String a = act.optString("action", "").toLowerCase();
        if (!(a.equals("click") || a.equals("long_click") || a.equals("longclick"))) return false;
        int id = act.optInt("id", -1);
        if (s != null && id >= 0 && id < s.nodes.size()) {
            AgentService.Node nd = s.nodes.get(id);
            String label = (nd.text + " " + nd.desc).trim();
            if (RISKY.matcher(label).find()) return true;
        }
        return false;
    }

    private String describe(JSONObject act, AgentService.Snap s) {
        int id = act.optInt("id", -1);
        String label = "";
        if (s != null && id >= 0 && id < s.nodes.size()) label = s.nodes.get(id).label();
        return act.optString("action", "") + " \"" + label + "\"";
    }

    private boolean askConfirm(String what) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return false;
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent yes = PendingIntent.getService(this, 11,
                    new Intent(this, AgentFgService.class).setAction(ACTION_YES), flags);
            PendingIntent no = PendingIntent.getService(this, 12,
                    new Intent(this, AgentFgService.class).setAction(ACTION_NO), flags);
            Notification n = new NotificationCompat.Builder(this, CH_CONFIRM)
                    .setSmallIcon(R.drawable.ic_stat_mic)
                    .setContentTitle("Skydive — allow this action?")
                    .setContentText(what)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(what))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setDefaults(NotificationCompat.DEFAULT_ALL)
                    .setAutoCancel(true)
                    .addAction(0, "Allow", yes)
                    .addAction(0, "Deny", no)
                    .build();
            nm.notify(NOTIF_CONFIRM, n);
            CONFIRM.clear();
            String ans = CONFIRM.poll(90, TimeUnit.SECONDS);
            nm.cancel(NOTIF_CONFIRM);
            return "yes".equals(ans);
        } catch (Exception e) {
            log.add("confirm error: " + e);
            return false;
        }
    }

    private Notification buildOngoing(String text) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent stop = PendingIntent.getService(this, 10,
                new Intent(this, AgentFgService.class).setAction(ACTION_STOP), flags);
        PendingIntent open = PendingIntent.getActivity(this, 13, new Intent(this, MainActivity.class), flags);
        return new NotificationCompat.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat_mic)
                .setContentTitle("Skydive is working")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(0, "Stop", stop)
                .build();
    }

    private void setStatus(String s) {
        status = s;
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null && running) nm.notify(NOTIF_ONGOING, buildOngoing(s));
        } catch (Exception ignored) { }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    // ------------------------------------------------------------------ helpers

    static JSONObject extractJson(String reply) {
        if (reply == null) return null;
        String r = reply.trim();
        if (r.contains("```")) r = r.replace("```json", "").replace("```", "");
        int a = r.indexOf('{');
        int b = r.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        try {
            return new JSONObject(r.substring(a, b + 1));
        } catch (Exception e) {
            return null;
        }
    }

    static String jpeg64(Bitmap b) {
        if (b == null) return null;
        try {
            int w = b.getWidth(), h = b.getHeight();
            int max = Math.max(w, h);
            if (max > 900) {
                float scale = 900f / max;
                b = Bitmap.createScaledBitmap(b, Math.round(w * scale), Math.round(h * scale), true);
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 60, bo);
            return Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }
}
