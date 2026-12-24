package com.hilightbeat;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** One-hidden-layer network exported by tools/train.py. */
final class TapModel {
    private final float[] mean, std, b1, w2;
    private final float[][] w1;
    private final float b2;

    private TapModel(JSONObject o) throws JSONException {
        mean = floats(o.getJSONArray("mean"));
        std = floats(o.getJSONArray("std"));
        b1 = floats(o.getJSONArray("b1"));
        w2 = floats(o.getJSONArray("w2"));
        b2 = (float) o.getDouble("b2");
        JSONArray rows = o.getJSONArray("w1");
        w1 = new float[rows.length()][];
        for (int i = 0; i < w1.length; i++) w1[i] = floats(rows.getJSONArray(i));
    }

    /** Where a model trained on the phone is kept; it replaces the built-in one. */
    static File trained(Context context) {
        return new File(context.getFilesDir(), "tap_model.json");
    }

    /** Returns null if there is no model, neither trained here nor built in. */
    static TapModel load(Context context) {
        File own = trained(context);
        try (InputStream in = own.exists() ? new FileInputStream(own)
                : context.getAssets().open("tap_model.json")) {
            return new TapModel(new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    boolean isTap(float[] x) {
        float logit = b2;
        for (int h = 0; h < b1.length; h++) {
            float sum = b1[h];
            for (int i = 0; i < x.length; i++) sum += (x[i] - mean[i]) / std[i] * w1[i][h];
            logit += Math.max(0, sum) * w2[h];
        }
        return logit > 1.4f; // about 80% confidence; raise if you get false triggers
    }

    private static float[] floats(JSONArray a) throws JSONException {
        float[] out = new float[a.length()];
        for (int i = 0; i < out.length; i++) out[i] = (float) a.getDouble(i);
        return out;
    }
}
