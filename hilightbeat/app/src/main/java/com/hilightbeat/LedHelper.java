package com.hilightbeat;

import android.app.Activity;
import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.function.Consumer;

import rikka.shizuku.Shizuku;

/**
 * Starts HiLightHelper through Shizuku when it is not already running, so no PC is needed.
 * The helper still runs as the shell user, exactly as with start-helper.ps1.
 */
final class LedHelper {
    private static final int PERMISSION_REQUEST = 7;
    private static final String LOG = "/data/local/tmp/hilightbeat.log";
    private static Shizuku.OnRequestPermissionResultListener waiting;
    private static boolean starting; // main thread only

    /** Call from the main thread; says something only if the helper needed starting. */
    static void ensure(Activity activity, Consumer<String> say) {
        if (starting) return;
        starting = true;
        new Thread(() -> {
            boolean running = running();
            activity.runOnUiThread(() -> {
                starting = false;
                if (!running) launch(activity, say);
            });
        }).start();
    }

    /** Only a refused connection means nothing is listening. */
    private static boolean running() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", HiLightHelper.PORT), 500);
            return true;
        } catch (ConnectException e) {
            return false;
        } catch (IOException e) {
            return true; // busy with another connection
        }
    }

    private static void launch(Activity activity, Consumer<String> say) {
        try {
            if (!Shizuku.pingBinder()) {
                say.accept("The lights need their helper. Start Shizuku, then press Start again.");
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                askPermission(activity, say);
                return;
            }
        } catch (RuntimeException e) {
            say.accept("Shizuku did not answer: " + e.getMessage());
            return;
        }
        say.accept("Starting the LED helper...");
        String apk = activity.getApplicationInfo().sourceDir;
        new Thread(() -> {
            String result = start(apk);
            activity.runOnUiThread(() -> say.accept(result));
        }).start();
    }

    private static void askPermission(Activity activity, Consumer<String> say) {
        if (waiting != null) Shizuku.removeRequestPermissionResultListener(waiting);
        waiting = (code, result) -> {
            if (code != PERMISSION_REQUEST) return;
            Shizuku.removeRequestPermissionResultListener(waiting);
            waiting = null;
            if (result == PackageManager.PERMISSION_GRANTED) ensure(activity, say);
            else say.accept("Shizuku permission refused, so the lights stay off.");
        };
        Shizuku.addRequestPermissionResultListener(waiting);
        say.accept("Allow HiLight Beat in Shizuku to turn the lights on.");
        Shizuku.requestPermission(PERMISSION_REQUEST);
    }

    private static String start(String apk) {
        try {
            // setsid and nohup keep the helper alive after Shizuku's shell exits
            run("CLASSPATH='" + apk + "' setsid nohup app_process /system/bin "
                    + HiLightHelper.class.getName() + " >" + LOG + " 2>&1 &");
            for (int i = 0; i < 10; i++) {
                Thread.sleep(300);
                if (running()) return "LED helper started. Running.";
            }
            return "The LED helper did not start: " + run("tail -n 3 " + LOG);
        } catch (Exception e) {
            return "Could not start the LED helper: " + e;
        }
    }

    /** Shizuku.newProcess is private in API 13; it avoids user services, which crash on some Android 16 builds. */
    private static String run(String command) throws Exception {
        Method newProcess = Shizuku.class.getDeclaredMethod(
                "newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        Process process = (Process) newProcess.invoke(null,
                new String[] {"sh", "-c", command}, null, null);
        StringBuilder output = new StringBuilder();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                output.append(line).append(' ');
            }
        }
        process.waitFor();
        process.destroy();
        return output.toString().trim();
    }
}
