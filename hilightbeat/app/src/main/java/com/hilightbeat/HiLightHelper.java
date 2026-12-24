package com.hilightbeat;

import android.hardware.lights.Light;
import android.hardware.lights.LightState;
import android.os.Binder;
import android.os.IBinder;

import java.io.DataInputStream;
import java.io.EOFException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;

/**
 * Runs as the adb shell user via app_process (see start-helper.ps1), NOT inside the app:
 * only shell holds CONTROL_DEVICE_LIGHTS. Reads frames of 8 ARGB ints from 127.0.0.1.
 *
 * Approach to the hidden ILightsManager interface learned from HiLight Studio (MIT),
 * github.com/DhananjayBhosale/hilight-studio
 */
public final class HiLightHelper {
    public static final int PORT = 47011;
    public static final int LEDS = 8;
    private static final int LIGHT_TYPE_APPLICATION = 10;

    public static void main(String[] args) throws Exception {
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "lights");
        Class<?> iface = Class.forName("android.hardware.lights.ILightsManager");
        Object lights = Class.forName("android.hardware.lights.ILightsManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, binder);

        Method open = iface.getMethod("openSession", IBinder.class, int.class);
        Method close = iface.getMethod("closeSession", IBinder.class);
        Method set = iface.getMethod("setLightStates", IBinder.class, int[].class, LightState[].class);

        List<?> all = (List<?>) iface.getMethod("getLights").invoke(lights);
        int[] ids = all.stream().map(o -> (Light) o)
                .filter(l -> l.getType() == LIGHT_TYPE_APPLICATION)
                .mapToInt(Light::getId).sorted().toArray();
        if (ids.length == 0) throw new IllegalStateException("No HiLight LEDs found");
        System.out.println("connected: " + ids.length + " HiLight LEDs");

        try (ServerSocket server = new ServerSocket(PORT, 1, InetAddress.getByName("127.0.0.1"))) {
            while (true) {
                IBinder token = new Binder();
                try (Socket client = server.accept()) {
                    DataInputStream in = new DataInputStream(client.getInputStream());
                    // above other HiLight apps, but only while music is playing
                    open.invoke(lights, token, 5);
                    LightState[] states = new LightState[ids.length];
                    while (true) {
                        int[] frame = new int[LEDS];
                        for (int i = 0; i < LEDS; i++) frame[i] = in.readInt();
                        for (int i = 0; i < ids.length; i++) {
                            states[i] = new LightState.Builder().setColor(frame[i % LEDS]).build();
                        }
                        set.invoke(lights, token, ids, states);
                    }
                } catch (EOFException e) {
                    // app closed the connection
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    try { close.invoke(lights, token); } catch (Exception ignored) { }
                }
            }
        }
    }
}
