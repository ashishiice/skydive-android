package com.hermes.skydive;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Accessibility service: reads the screen tree (numbered nodes) and executes the model's actions
 * (click / long-click / type / scroll / swipe / tap / global actions / open_app) + screenshots.
 */
public class AgentService extends AccessibilityService {

    private static volatile AgentService inst;

    public static boolean isReady() { return inst != null; }
    public static AgentService get() { return inst; }

    public static class Node {
        int idx;
        String text = "", desc = "", cls = "", resId = "";
        boolean clickable, editable, scrollable, checked;
        Rect bounds = new Rect();
        AccessibilityNodeInfo info;

        public String label() {
            String t = text.isEmpty() ? desc : text;
            if (t.length() > 60) t = t.substring(0, 60);
            return t;
        }
    }

    public static class Snap {
        String app = "";
        int w, h;
        List<Node> nodes = new ArrayList<>();
        String text = "";
    }

    private Snap last;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        inst = this;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        inst = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        inst = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }

    // ------------------------------------------------------------------ snapshot

    public Snap snapshot() {
        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Exception e) {
            return null;
        }
        if (root == null) return null;
        Snap s = new Snap();
        try { s.app = String.valueOf(root.getPackageName()); } catch (Exception ignored) { }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        s.w = dm.widthPixels;
        s.h = dm.heightPixels;
        StringBuilder sb = new StringBuilder();
        try { walk(root, 0, s, sb); } catch (Exception ignored) { }
        s.text = sb.toString();
        last = s;
        return s;
    }

    private void walk(AccessibilityNodeInfo n, int depth, Snap s, StringBuilder sb) {
        if (n == null || depth > 40 || s.nodes.size() >= 150) return;
        boolean visible = true;
        try { visible = n.isVisibleToUser(); } catch (Exception ignored) { }
        if (!visible) return;

        String text = str(n.getText());
        String desc = str(n.getContentDescription());
        boolean clickable = false, editable = false, scrollable = false, checked = false;
        try { clickable = n.isClickable(); } catch (Exception ignored) { }
        try { editable = n.isEditable(); } catch (Exception ignored) { }
        try { scrollable = n.isScrollable(); } catch (Exception ignored) { }
        try { checked = n.isChecked(); } catch (Exception ignored) { }

        boolean interesting = !text.isEmpty() || !desc.isEmpty() || clickable || editable || scrollable;
        if (interesting) {
            Node nd = new Node();
            nd.idx = s.nodes.size();
            nd.text = text;
            nd.desc = desc;
            nd.cls = simpleClass(n.getClassName());
            try {
                String rid = n.getViewIdResourceName();
                nd.resId = rid == null ? "" : rid;
            } catch (Exception ignored) { }
            nd.clickable = clickable;
            nd.editable = editable;
            nd.scrollable = scrollable;
            nd.checked = checked;
            try { n.getBoundsInScreen(nd.bounds); } catch (Exception ignored) { }
            nd.info = n;
            s.nodes.add(nd);

            sb.append('[').append(nd.idx).append("] ").append(nd.cls);
            if (!text.isEmpty()) sb.append(" \"").append(oneLine(text, 90)).append('"');
            if (!desc.isEmpty() && !desc.equals(text)) sb.append(" desc=\"").append(oneLine(desc, 70)).append('"');
            if (!nd.resId.isEmpty()) sb.append(" id=").append(shortId(nd.resId));
            if (clickable) sb.append(" (click)");
            if (editable) sb.append(" (edit)");
            if (scrollable) sb.append(" (scroll)");
            if (checked) sb.append(" (checked)");
            sb.append(" @").append(nd.bounds.left).append(',').append(nd.bounds.top).append(',')
                    .append(nd.bounds.right).append(',').append(nd.bounds.bottom).append('\n');
        }

        int count = 0;
        try { count = n.getChildCount(); } catch (Exception ignored) { }
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo c = null;
            try { c = n.getChild(i); } catch (Exception ignored) { }
            if (c != null) walk(c, depth + 1, s, sb);
        }
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim().replace('\n', ' ');
    }

    private static String oneLine(String s, int max) {
        s = s.replace('\n', ' ').trim();
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private static String simpleClass(CharSequence cn) {
        String c = cn == null ? "Node" : cn.toString();
        int i = c.lastIndexOf('.');
        return i >= 0 ? c.substring(i + 1) : c;
    }

    private static String shortId(String id) {
        int i = id.indexOf('/');
        return i >= 0 ? id.substring(i + 1) : id;
    }

    public Node nodeById(int id) {
        if (last == null || id < 0 || id >= last.nodes.size()) return null;
        return last.nodes.get(id);
    }

    // ------------------------------------------------------------------ actions

    public String act(JSONObject a) {
        String action = a.optString("action", "").trim().toLowerCase();
        try {
            switch (action) {
                case "click": return doClick(a.optInt("id", -1), false);
                case "long_click":
                case "longclick": return doClick(a.optInt("id", -1), true);
                case "type":
                case "set_text": return doType(a.optInt("id", -1), a.optString("text", ""));
                case "scroll": return doScroll(a.optString("direction", "down"));
                case "swipe": return doSwipe(a.optDouble("x1", 0.5), a.optDouble("y1", 0.7),
                        a.optDouble("x2", 0.5), a.optDouble("y2", 0.3));
                case "tap": return doTap(a.optDouble("x", 0.5), a.optDouble("y", 0.5));
                case "back": return global(GLOBAL_ACTION_BACK);
                case "home": return global(GLOBAL_ACTION_HOME);
                case "recents": return global(GLOBAL_ACTION_RECENTS);
                case "notifications": return global(GLOBAL_ACTION_NOTIFICATIONS);
                case "open_app": return doOpenApp(a.optString("package", ""), a.optString("app", ""));
                case "wait": return "ok";
                case "done": return "ok";
                default: return "ERROR unknown action '" + action + "'";
            }
        } catch (Exception e) {
            return "ERROR " + e;
        }
    }

    private String doClick(int id, boolean longPress) {
        Node nd = nodeById(id);
        if (nd == null) return "ERROR no node " + id + " — use an id from the latest SCREEN list";
        AccessibilityNodeInfo cur = nd.info;
        for (int i = 0; i < 5 && cur != null; i++) {
            boolean can = longPress ? cur.isLongClickable() : cur.isClickable();
            if (can) {
                boolean ok = cur.performAction(longPress ? AccessibilityNodeInfo.ACTION_LONG_CLICK
                        : AccessibilityNodeInfo.ACTION_CLICK);
                if (ok) return "ok — " + (longPress ? "long-clicked " : "clicked ") + desc(nd)
                        + (i == 0 ? "" : " via parent#" + i);
            }
            cur = cur.getParent();
        }
        Rect r = nd.bounds;
        if (r.width() <= 0 || r.height() <= 0)
            return "ERROR node " + id + " (" + desc(nd) + ") is not clickable and has no bounds";
        return gestureTap(r.centerX(), r.centerY(), longPress);
    }

    private String doType(int id, String text) {
        Node nd = nodeById(id);
        if (nd == null) return "ERROR no node " + id;
        AccessibilityNodeInfo target = nd.info;
        if (!isEditableField(target)) {
            AccessibilityNodeInfo e = findEditable(target, 0);
            if (e != null) target = e;
        }
        if (!isEditableField(target))
            return "ERROR node " + id + " (" + desc(nd) + ") is not an editable field — click it first";
        try { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS); } catch (Exception ignored) { }
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        return ok ? "ok — typed " + text.length() + " chars into " + desc(nd)
                : "ERROR set-text failed on node " + id;
    }

    private static boolean isEditableField(AccessibilityNodeInfo n) {
        if (n == null) return false;
        try { if (n.isEditable()) return true; } catch (Exception ignored) { }
        try {
            List<AccessibilityNodeInfo.AccessibilityAction> acts = n.getActionList();
            if (acts != null) {
                for (AccessibilityNodeInfo.AccessibilityAction a : acts) {
                    if (a.getId() == AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    private AccessibilityNodeInfo findEditable(AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 6) return null;
        int c = 0;
        try { c = n.getChildCount(); } catch (Exception ignored) { }
        for (int i = 0; i < c; i++) {
            AccessibilityNodeInfo ch = null;
            try { ch = n.getChild(i); } catch (Exception ignored) { }
            if (ch == null) continue;
            if (isEditableField(ch)) return ch;
            AccessibilityNodeInfo r = findEditable(ch, depth + 1);
            if (r != null) return r;
        }
        return null;
    }

    private String doScroll(String direction) {
        String dir = direction.toLowerCase();
        boolean forward = !(dir.equals("up") || dir.equals("back") || dir.equals("left"));
        if (last != null) {
            Node best = null;
            long bestArea = -1;
            for (Node nd : last.nodes) {
                if (nd.scrollable && nd.info != null) {
                    long area = (long) nd.bounds.width() * nd.bounds.height();
                    if (area > bestArea) { bestArea = area; best = nd; }
                }
            }
            if (best != null) {
                boolean ok;
                try {
                    ok = best.info.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                } catch (Exception e) { ok = false; }
                if (ok) return "ok — scrolled " + dir;
            }
        }
        if (dir.equals("up")) return gestureSwipe(0.5, 0.35, 0.5, 0.65, "swiped down");
        if (dir.equals("left")) return gestureSwipe(0.2, 0.5, 0.8, 0.5, "swiped right");
        if (dir.equals("right")) return gestureSwipe(0.8, 0.5, 0.2, 0.5, "swiped left");
        return gestureSwipe(0.5, 0.65, 0.5, 0.35, "swiped up");
    }

    private String doSwipe(double x1, double y1, double x2, double y2) {
        return gestureSwipe(x1, y1, x2, y2, "swiped");
    }

    private String doTap(double x, double y) {
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = getResources().getDisplayMetrics().heightPixels;
        return gestureTap((int) (x * w), (int) (y * h), false);
    }

    private String gestureSwipe(double x1, double y1, double x2, double y2, String what) {
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = getResources().getDisplayMetrics().heightPixels;
        Path p = new Path();
        p.moveTo((float) (x1 * w), (float) (y1 * h));
        p.lineTo((float) (x2 * w), (float) (y2 * h));
        GestureDescription.StrokeDescription st = new GestureDescription.StrokeDescription(p, 0, 260);
        GestureDescription g = new GestureDescription.Builder().addStroke(st).build();
        return dispatch(g, what);
    }

    private String gestureTap(int x, int y, boolean longPress) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.StrokeDescription st =
                new GestureDescription.StrokeDescription(p, 0, longPress ? 650 : 60);
        GestureDescription g = new GestureDescription.Builder().addStroke(st).build();
        return dispatch(g, (longPress ? "long-pressed " : "tapped ") + x + "," + y);
    }

    private String dispatch(GestureDescription g, String what) {
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        boolean dispatched;
        try {
            dispatched = dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { ok[0] = true; latch.countDown(); }
                @Override public void onCancelled(GestureDescription d) { latch.countDown(); }
            }, new Handler(Looper.getMainLooper()));
        } catch (Exception e) {
            return "ERROR gesture: " + e;
        }
        if (!dispatched) return "ERROR gesture rejected";
        try { latch.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return ok[0] ? ("ok — " + what) : "ERROR gesture cancelled";
    }

    private String global(int action) {
        boolean ok;
        try { ok = performGlobalAction(action); } catch (Exception e) { ok = false; }
        return ok ? "ok" : "ERROR global action failed";
    }

    private String doOpenApp(String pkg, String app) {
        PackageManager pm = getPackageManager();
        String p = pkg == null ? "" : pkg.trim();
        if (!p.isEmpty()) {
            Intent i = pm.getLaunchIntentForPackage(p);
            if (i == null) return "ERROR no launch intent for package " + p;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return "ok — launched " + p;
        }
        String q = app == null ? "" : app.trim().toLowerCase();
        if (q.isEmpty()) return "ERROR give app name or package";
        Intent main = new Intent(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> ris;
        try { ris = pm.queryIntentActivities(main, 0); } catch (Exception e) { return "ERROR " + e; }
        ResolveInfo best = null;
        int bestScore = -1;
        for (ResolveInfo ri : ris) {
            String label = "";
            try { label = String.valueOf(ri.loadLabel(pm)).toLowerCase(); } catch (Exception ignored) { }
            String pn = ri.activityInfo.packageName.toLowerCase();
            int score = -1;
            if (label.equals(q) || pn.equals(q)) score = 3;
            else if (label.startsWith(q) || pn.startsWith(q)) score = 2;
            else if (label.contains(q) || pn.contains(q)) score = 1;
            if (score > bestScore) { bestScore = score; best = ri; }
        }
        if (best == null) return "ERROR no app matching '" + app + "'";
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        i.setClassName(best.activityInfo.packageName, best.activityInfo.name);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        startActivity(i);
        String label = "";
        try { label = String.valueOf(best.loadLabel(pm)); } catch (Exception ignored) { }
        return "ok — launched " + label + " (" + best.activityInfo.packageName + ")";
    }

    private String desc(Node nd) {
        String t = nd.label();
        return t.isEmpty() ? ("node#" + nd.idx) : ("\"" + t + "\"");
    }

    // ------------------------------------------------------------------ screenshot

    public Bitmap takeShot() {
        if (Build.VERSION.SDK_INT < 30) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> ref = new AtomicReference<>();
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    try {
                        HardwareBuffer hb = result.getHardwareBuffer();
                        ColorSpace cs = result.getColorSpace();
                        Bitmap bmp = Bitmap.wrapHardwareBuffer(hb, cs);
                        if (bmp != null) ref.set(bmp.copy(Bitmap.Config.ARGB_8888, false));
                        hb.close();
                    } catch (Throwable ignored) { }
                    latch.countDown();
                }

                @Override
                public void onFailure(int errorCode) { latch.countDown(); }
            });
            latch.await(3, TimeUnit.SECONDS);
        } catch (Throwable t) {
            return null;
        }
        return ref.get();
    }
}
