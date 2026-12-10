package io.github.taitungsun.dictbridge;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;

/**
 * Receives Economist's ACTION_TRANSLATE in an invisible, unfocusable window, so the article
 * stays readable to ParagraphService. If Boox switched the service off (the NaviBall toggle
 * rewrites the accessibility list), turns it back on, waits for it, then opens TranslateActivity.
 */
public class TranslateEntry extends Activity {
    private static final long WAIT_MS = 8000, STEP_MS = 150;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        if (!getIntent().getBooleanExtra(AGAIN, false)) {
            // Remember where the text came from; the second pass starts from our own app
            android.net.Uri ref = getReferrer();
            getIntent().putExtra(ECONOMIST, ref != null && ParagraphService.ECONOMIST.equals(ref.getHost()));
        }
        if (ParagraphService.connected()) {
            if (!getIntent().getBooleanExtra(AGAIN, false)) {
                // Running already: usually reads at once. Retry for a second (the first read
                // after a start can be empty), then restart it. Other apps go straight through.
                if (!getIntent().getBooleanExtra(ECONOMIST, false)) { ParagraphService.refresh(); forward(); return; }
                long soon = System.currentTimeMillis() + 1000;
                new Thread(() -> {
                    boolean ok;
                    while (!(ok = ParagraphService.refresh()) && System.currentTimeMillis() < soon) nap();
                    boolean read = ok;
                    if (read) { runOnUiThread(this::forward); return; }
                    // Android may have marked the service as crashed (Boox froze or stopped
                    // the app) while this process still holds it: restart it for real.
                    Log.i("DictBridge", "article not readable; restarting the reader");
                    ParagraphService.forget();
                    runOnUiThread(this::restart);
                }).start();
                return;
            }
            // Second pass after a fresh start: the window list may need a moment
            long until = System.currentTimeMillis() + 3000;
            new Thread(() -> {
                while (!ParagraphService.refresh() && System.currentTimeMillis() < until) nap();
                runOnUiThread(this::forward);
            }).start();
            return;
        }
        restart();
    }

    /** Turns the reader on (or restarts it), waits for it, then steps aside once (REREAD). */
    private void restart() {
        boolean turnedOn = ensure(this);
        Log.i("DictBridge", "service not connected; re-enabled=" + turnedOn);
        // Enabled but not bound yet (e.g. right after an update): wait for it as well
        if (!turnedOn && !enabled(this)) { forward(); return; }
        Log.i("DictBridge", "waiting for the article to be readable");
        // A just-bound service can't read the article yet: Android hands over a window's
        // contents only after that window has had focus since the bind. So wait for the bind,
        // then let TranslateActivity step aside (REREAD) so Economist gets focus; it comes back
        // through here with AGAIN, which reads the article as usual.
        long until = System.currentTimeMillis() + WAIT_MS;
        new Thread(() -> {
            while (!ParagraphService.connected() && System.currentTimeMillis() < until) nap();
            runOnUiThread(() -> {
                if (ParagraphService.connected()) getIntent().putExtra(REREAD, true);
                forward();
            });
        }).start();
    }

    static final String REREAD = "io.github.taitungsun.dictbridge.REREAD";
    static final String AGAIN = "io.github.taitungsun.dictbridge.AGAIN";
    static final String ECONOMIST = "io.github.taitungsun.dictbridge.ECONOMIST";

    private static void nap() {
        try { Thread.sleep(STEP_MS); } catch (InterruptedException ignored) { }
    }

    private boolean done;

    private void forward() {
        if (done) return;
        done = true;
        Intent out = new Intent(getIntent()).setClass(this, TranslateActivity.class);
        out.setFlags(0);
        startActivity(out);
        finish();
        overridePendingTransition(0, 0);
    }

    static final String SERVICE = "io.github.taitungsun.dictbridge/.ParagraphService";

    static boolean enabled(Context c) {
        String on = Settings.Secure.getString(c.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return on != null && (on.contains(SERVICE)
                || on.contains("io.github.taitungsun.dictbridge/io.github.taitungsun.dictbridge.ParagraphService"));
    }

    /**
     * Adds ParagraphService to the enabled accessibility services. Needs WRITE_SECURE_SETTINGS,
     * granted once over adb. Returns true if it was switched on (or restarted) now.
     */
    static boolean ensure(Context c) {
        boolean listed = enabled(c);
        if (listed && ParagraphService.connected()) return false;
        if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                != PackageManager.PERMISSION_GRANTED) return false;
        try {
            String on = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            StringBuilder others = new StringBuilder();
            if (on != null && !on.equals("null")) {
                for (String s : on.split(":")) {
                    if (s.isEmpty() || s.equals(SERVICE)
                            || s.equals("io.github.taitungsun.dictbridge/io.github.taitungsun.dictbridge.ParagraphService")) continue;
                    if (others.length() > 0) others.append(':');
                    others.append(s);
                }
            }
            // When Boox force-stops the app, Android drops the service from the list and marks
            // it as crashed; a crashed service is not bound again until it is on the list and
            // then leaves it once. So: on, off, on.
            String list = others.length() == 0 ? SERVICE : others + ":" + SERVICE;
            if (!listed) {
                Settings.Secure.putString(c.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list);
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            }
            Settings.Secure.putString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.toString());
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            Settings.Secure.putString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list);
            Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }
}
