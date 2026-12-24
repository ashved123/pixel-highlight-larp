package com.hilightbeat;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * tools/train.py on the phone: same impacts, same features, same network. Keep the two in step.
 */
final class Trainer {
    static final float THRESHOLD = 1.4f; // same as TapModel.isTap
    private static final int HIDDEN = 16, MODELS = 5, EPOCHS = 300;
    private static final long TRIM = 3_000_000_000L;
    private static final long REACT_MIN = 150_000_000L, REACT_MAX = 1_500_000_000L;

    /** A network, or several merged side by side. */
    static final class Net {
        float[] mean, std, b1, w2;
        float[][] w1; // [input][hidden]
        float b2;

        boolean isTap(float[] x) {
            float logit = b2;
            for (int h = 0; h < b1.length; h++) {
                float sum = b1[h];
                for (int i = 0; i < x.length; i++) sum += (x[i] - mean[i]) / std[i] * w1[i][h];
                logit += Math.max(0, sum) * w2[h];
            }
            return logit > THRESHOLD;
        }

        String json() {
            StringBuilder s = new StringBuilder("{\"mean\":").append(Arrays.toString(mean))
                    .append(",\"std\":").append(Arrays.toString(std))
                    .append(",\"b1\":").append(Arrays.toString(b1))
                    .append(",\"w2\":").append(Arrays.toString(w2))
                    .append(",\"b2\":").append(b2).append(",\"w1\":[");
            for (int i = 0; i < w1.length; i++) s.append(i > 0 ? "," : "").append(Arrays.toString(w1[i]));
            return s.append("]}").toString();
        }
    }

    /**
     * Trains on every tap_*.csv and none_*.csv in the folder.
     *
     * @param progress told what is happening, from the training threads
     * @param report   receives a line describing how good the result is
     * @throws IllegalStateException if there is not enough to learn from
     */
    static Net train(File folder, Consumer<String> progress, StringBuilder report)
            throws IOException, InterruptedException {
        List<List<float[]>> taps = new ArrayList<>(), others = new ArrayList<>();
        File[] files = folder.listFiles();
        if (files == null) files = new File[0];
        Arrays.sort(files, (a, b) -> Long.compare(time(a), time(b))); // newest last
        int tapCount = 0, otherCount = 0;
        for (File f : files) {
            boolean tap = f.getName().startsWith("tap_");
            if (!f.getName().endsWith(".csv") || !tap && !f.getName().startsWith("none_")) continue;
            progress.accept("Reading " + f.getName());
            List<float[]> w = windows(f);
            if (w.isEmpty()) continue;
            (tap ? taps : others).add(w);
            if (tap) tapCount += w.size();
            else otherCount += w.size();
        }
        if (tapCount < 20 || otherCount < 20) {
            throw new IllegalStateException("Not enough data yet: " + tapCount + " taps and "
                    + otherCount + " other bumps. Record both kinds first.");
        }
        report.append("Learned from ").append(tapCount).append(" taps and ")
                .append(otherCount).append(" other bumps.");

        // an honest score: test on the newest round of each kind without having seen it
        if (taps.size() >= 2 && others.size() >= 2) {
            Net trial = ensemble(taps.subList(0, taps.size() - 1), others.subList(0, others.size() - 1),
                    p -> progress.accept("Testing on your newest rounds: " + p));
            List<float[]> yes = taps.get(taps.size() - 1), no = others.get(others.size() - 1);
            int caught = 0, wrong = 0;
            for (float[] x : yes) if (trial.isTap(x)) caught++;
            for (float[] x : no) if (trial.isTap(x)) wrong++;
            report.append("\nTested on your newest rounds before learning them: caught ")
                    .append(caught).append(" of ").append(yes.size()).append(" taps, mistook ")
                    .append(wrong).append(" of ").append(no.size()).append(" other bumps for taps.");
        }
        return ensemble(taps, others, p -> progress.accept("Training: " + p));
    }

    private static long time(File f) { // names are kind_milliseconds.csv
        String digits = f.getName().replaceAll("\\D", "");
        return digits.isEmpty() ? 0 : Long.parseLong(digits);
    }

    /** One feature window per impact in a recording. */
    static List<float[]> windows(File file) throws IOException {
        List<TapDetector.Sample> accel = new ArrayList<>(), gyro = new ArrayList<>();
        List<Long> cues = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new FileReader(file))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                String[] p = line.split(",");
                if (p.length != 5) continue; // cut off when recording stopped
                try {
                    TapDetector.Sample s = new TapDetector.Sample(Long.parseLong(p[0]),
                            Float.parseFloat(p[2]), Float.parseFloat(p[3]), Float.parseFloat(p[4]));
                    if (p[1].equals("a")) accel.add(s);
                    else if (p[1].equals("g")) gyro.add(s);
                    else if (p[1].equals("c")) cues.add(s.t);
                } catch (NumberFormatException ignored) { } // the header line
            }
        }
        List<float[]> out = new ArrayList<>();
        if (accel.size() < 2 || gyro.size() < 2) return out;
        TapDetector.Sample[] a = accel.toArray(new TapDetector.Sample[0]);
        TapDetector.Sample[] g = gyro.toArray(new TapDetector.Sample[0]);
        long first = a[0].t, end = a[a.length - 1].t, last = first - TapDetector.DEAD;
        float[] sharpest = new float[cues.size()];
        int[] answer = new int[cues.size()];
        Arrays.fill(answer, -1);
        for (int i = 1; i < a.length; i++) {
            long t0 = a[i].t;
            if (jerk(a, i) <= TapDetector.TRIGGER || t0 - last < TapDetector.DEAD) continue;
            if (t0 + TapDetector.POST > end) break;
            last = t0;
            if (t0 < first + TRIM || t0 > end - TRIM) continue;
            int cue = -1;
            float sharpness = 0;
            if (!cues.isEmpty()) {
                while (cue + 1 < cues.size() && cues.get(cue + 1) <= t0 - REACT_MIN) cue++;
                if (cue < 0 || t0 - cues.get(cue) > REACT_MAX) continue; // not the tap asked for
                for (int k = i; k < a.length && a[k].t < t0 + 40_000_000L; k++) {
                    sharpness = Math.max(sharpness, jerk(a, k));
                }
                if (answer[cue] >= 0 && sharpness <= sharpest[cue]) continue;
            }
            float[] features = new float[6 * TapDetector.POINTS];
            TapDetector.resample(around(a, t0), t0, features, 0);
            TapDetector.resample(around(g, t0), t0, features, 3);
            if (cue >= 0) { // only the sharpest impact after each ting counts
                sharpest[cue] = sharpness;
                if (answer[cue] >= 0) {
                    out.set(answer[cue], features);
                    continue;
                }
                answer[cue] = out.size();
            }
            out.add(features);
        }
        return out;
    }

    private static float jerk(TapDetector.Sample[] a, int i) {
        float x = a[i].x - a[i - 1].x, y = a[i].y - a[i - 1].y, z = a[i].z - a[i - 1].z;
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    /** The samples covering one window, with a little to spare on both sides. */
    private static TapDetector.Sample[] around(TapDetector.Sample[] s, long t0) {
        int from = after(s, t0 - TapDetector.PRE - 30_000_000L);
        int to = after(s, t0 + TapDetector.POST + 30_000_000L);
        from = Math.max(0, Math.min(from, s.length - 2));
        return Arrays.copyOfRange(s, from, Math.max(from + 2, to));
    }

    private static int after(TapDetector.Sample[] s, long t) {
        int low = 0, high = s.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (s[mid].t < t) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    /** Averages several networks trained side by side, merged into one wider one. */
    private static Net ensemble(List<List<float[]>> taps, List<List<float[]>> others,
            Consumer<String> progress) throws InterruptedException {
        List<float[]> all = new ArrayList<>();
        for (List<float[]> round : taps) all.addAll(round);
        int positives = all.size();
        for (List<float[]> round : others) all.addAll(round);
        int n = all.size(), inputs = all.get(0).length;

        float[] mean = new float[inputs], std = new float[inputs];
        for (float[] x : all) for (int i = 0; i < inputs; i++) mean[i] += x[i] / n;
        for (float[] x : all) for (int i = 0; i < inputs; i++) std[i] += (x[i] - mean[i]) * (x[i] - mean[i]) / n;
        for (int i = 0; i < inputs; i++) std[i] = (float) Math.sqrt(std[i]) + 0.1f;
        float[][] x = new float[n][inputs];
        for (int k = 0; k < n; k++) {
            for (int i = 0; i < inputs; i++) x[k][i] = (all.get(k)[i] - mean[i]) / std[i];
        }

        Net[] nets = new Net[MODELS];
        AtomicInteger epochs = new AtomicInteger();
        Thread[] threads = new Thread[MODELS];
        for (int m = 0; m < MODELS; m++) {
            int seed = m;
            threads[m] = new Thread(() -> nets[seed] = fit(x, positives, seed, () -> {
                int done = epochs.incrementAndGet();
                if (done % 15 == 0) progress.accept(100 * done / (MODELS * EPOCHS) + "%");
            }));
            threads[m].start();
        }
        for (Thread t : threads) t.join();

        Net out = new Net();
        out.mean = mean;
        out.std = std;
        out.b1 = new float[MODELS * HIDDEN];
        out.w2 = new float[MODELS * HIDDEN];
        out.w1 = new float[inputs][MODELS * HIDDEN];
        for (int m = 0; m < MODELS; m++) {
            if (nets[m] == null) throw new IllegalStateException("Training ran out of memory or failed.");
            for (int h = 0; h < HIDDEN; h++) {
                out.b1[m * HIDDEN + h] = nets[m].b1[h];
                out.w2[m * HIDDEN + h] = nets[m].w2[h] / MODELS;
            }
            for (int i = 0; i < inputs; i++) System.arraycopy(nets[m].w1[i], 0, out.w1[i], m * HIDDEN, HIDDEN);
            out.b2 += nets[m].b2 / MODELS;
        }
        return out;
    }

    /** One network, trained with Adam. The first {@code positives} rows of x are taps. */
    private static Net fit(float[][] x, int positives, int seed, Runnable epochDone) {
        final float lr = 0.003f, decay = 0.01f;
        int n = x.length, inputs = x[0].length;
        Random random = new Random(seed);
        // all weights in one array: w1 row by row, then b1, w2 and b2
        int b1 = inputs * HIDDEN, w2 = b1 + HIDDEN, b2 = w2 + HIDDEN;
        float[] p = new float[b2 + 1], grad = new float[p.length], m = new float[p.length], v = new float[p.length];
        for (int i = 0; i < b1; i++) p[i] = (float) (random.nextGaussian() / Math.sqrt(inputs));
        for (int h = 0; h < HIDDEN; h++) p[w2 + h] = (float) (random.nextGaussian() / Math.sqrt(HIDDEN));
        // weight the classes so that many non-taps do not drown the taps
        float tapWeight = 0.5f * n / positives, otherWeight = 0.5f * n / (n - positives);

        int[] order = new int[n];
        for (int i = 0; i < n; i++) order[i] = i;
        int batches = Math.max(1, n / 32), step = 0;
        float[] h = new float[HIDDEN], dh = new float[HIDDEN];
        double fade1 = 1, fade2 = 1;
        for (int epoch = 0; epoch < EPOCHS; epoch++) {
            for (int i = n - 1; i > 0; i--) {
                int j = random.nextInt(i + 1), t = order[i];
                order[i] = order[j];
                order[j] = t;
            }
            for (int batch = 0; batch < batches; batch++) {
                int from = (int) ((long) batch * n / batches), to = (int) ((long) (batch + 1) * n / batches);
                Arrays.fill(grad, 0);
                for (int k = from; k < to; k++) {
                    float[] row = x[order[k]];
                    System.arraycopy(p, b1, h, 0, HIDDEN);
                    for (int i = 0; i < inputs; i++) {
                        float value = row[i];
                        for (int u = 0, at = i * HIDDEN; u < HIDDEN; u++) h[u] += value * p[at + u];
                    }
                    float logit = p[b2];
                    for (int u = 0; u < HIDDEN; u++) logit += Math.max(0, h[u]) * p[w2 + u];
                    boolean tap = order[k] < positives;
                    float prob = (float) (1 / (1 + Math.exp(-Math.max(-30, Math.min(30, logit)))));
                    float d = (prob - (tap ? 1 : 0)) * (tap ? tapWeight : otherWeight) / (to - from);
                    for (int u = 0; u < HIDDEN; u++) {
                        dh[u] = h[u] > 0 ? d * p[w2 + u] : 0;
                        grad[b1 + u] += dh[u];
                        grad[w2 + u] += Math.max(0, h[u]) * d;
                    }
                    grad[b2] += d;
                    for (int i = 0; i < inputs; i++) {
                        float value = row[i];
                        for (int u = 0, at = i * HIDDEN; u < HIDDEN; u++) grad[at + u] += value * dh[u];
                    }
                }
                for (int i = 0; i < b1; i++) grad[i] += decay * p[i];
                for (int u = 0; u < HIDDEN; u++) grad[w2 + u] += decay * p[w2 + u];
                step++;
                fade1 *= 0.9;
                fade2 *= 0.999;
                float scale = (float) (lr / (1 - fade1)), spread = (float) (1 / (1 - fade2));
                for (int i = 0; i < p.length; i++) {
                    m[i] = 0.9f * m[i] + 0.1f * grad[i];
                    v[i] = 0.999f * v[i] + 0.001f * grad[i] * grad[i];
                    p[i] -= scale * m[i] / ((float) Math.sqrt(v[i] * spread) + 1e-8f);
                }
            }
            epochDone.run();
        }

        Net net = new Net();
        net.w1 = new float[inputs][HIDDEN];
        for (int i = 0; i < inputs; i++) System.arraycopy(p, i * HIDDEN, net.w1[i], 0, HIDDEN);
        net.b1 = Arrays.copyOfRange(p, b1, w2);
        net.w2 = Arrays.copyOfRange(p, w2, b2);
        net.b2 = p[b2];
        return net;
    }
}
