package kr.easyedit.app;

// pickycut v2.3: 표로 정한 스티커·효과음·음악·색·자막 모양·넘김 + 조용한 곳/공 맞는 곳 찾기 + 목소리 바꾸기.
// 표 글(PkV23Data.JSON)은 gen_tables.py 가 만들어 local.html 의 PK23 과 똑같이 넣는다.

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import androidx.media3.common.Effect;
import androidx.media3.effect.Brightness;
import androidx.media3.effect.Contrast;
import androidx.media3.effect.HslAdjustment;
import androidx.media3.effect.RgbAdjustment;
import androidx.media3.effect.RgbFilter;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

final class PkV23 {
    static final int SR = 44100;
    static JSONObject T;

    static {
        JSONObject t;
        try { t = new JSONObject(PkV23Data.JSON); } catch (Exception e) { t = new JSONObject(); }
        T = t;
    }

    private PkV23() { }

    static JSONObject tab(String name) {
        JSONObject o = T.optJSONObject(name);
        return o == null ? new JSONObject() : o;
    }

    // ───────────── 스티커: 모양 글(ops)을 읽어 Canvas 에 그린다 ─────────────
    static boolean hasSticker(String k) { return tab("stk").has(k); }

    static int col(String s, int def) {
        try { return Color.parseColor(s); } catch (Exception e) { return def; }
    }

    static void drawSticker(Canvas c, String k, float cx, float cy, float size) {
        JSONObject d = tab("stk").optJSONObject(k);
        if (d == null) return;
        float r = size / 2f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        for (String op : d.optString("o", "").split(";")) {
            String[] a = op.trim().split(" ");
            if (a.length < 2) continue;
            try {
                switch (a[0]) {
                    case "l": {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(Float.parseFloat(a[1]) * r);
                        p.setColor(col(a[2], Color.BLACK));
                        c.drawLine(cx + Float.parseFloat(a[3]) * r, cy + Float.parseFloat(a[4]) * r, cx + Float.parseFloat(a[5]) * r, cy + Float.parseFloat(a[6]) * r, p);
                        break;
                    }
                    case "p": {
                        Path pa = new Path();
                        for (int i = 4; i + 1 < a.length; i += 2) {
                            float x = cx + Float.parseFloat(a[i]) * r, y = cy + Float.parseFloat(a[i + 1]) * r;
                            if (i == 4) pa.moveTo(x, y); else pa.lineTo(x, y);
                        }
                        pa.close();
                        if (!"-".equals(a[1])) { p.setStyle(Paint.Style.FILL); p.setColor(col(a[1], Color.WHITE)); c.drawPath(pa, p); }
                        float sw = Float.parseFloat(a[3]);
                        if (!"-".equals(a[2]) && sw > 0) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw * r); p.setColor(col(a[2], Color.BLACK)); c.drawPath(pa, p); }
                        break;
                    }
                    case "c": {
                        float x = cx + Float.parseFloat(a[1]) * r, y = cy + Float.parseFloat(a[2]) * r, rr = Float.parseFloat(a[3]) * r;
                        if (!"-".equals(a[4])) { p.setStyle(Paint.Style.FILL); p.setColor(col(a[4], Color.WHITE)); c.drawCircle(x, y, rr, p); }
                        float sw = Float.parseFloat(a[6]);
                        if (!"-".equals(a[5]) && sw > 0) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw * r); p.setColor(col(a[5], Color.BLACK)); c.drawCircle(x, y, rr, p); }
                        break;
                    }
                    case "r": {
                        float x = cx + Float.parseFloat(a[1]) * r, y = cy + Float.parseFloat(a[2]) * r, w = Float.parseFloat(a[3]) * r, h = Float.parseFloat(a[4]) * r;
                        RectF rc = new RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2);
                        if (!"-".equals(a[5])) { p.setStyle(Paint.Style.FILL); p.setColor(col(a[5], Color.WHITE)); c.drawRoundRect(rc, h * 0.22f, h * 0.22f, p); }
                        float sw = Float.parseFloat(a[7]);
                        if (!"-".equals(a[6]) && sw > 0) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw * r); p.setColor(col(a[6], Color.BLACK)); c.drawRoundRect(rc, h * 0.22f, h * 0.22f, p); }
                        break;
                    }
                    case "t": {
                        // t 크기 색 dy 글 (글 크기는 r 의 2배 곱, 너비 1.8r 넘으면 줄임)
                        StringBuilder sb = new StringBuilder();
                        for (int i = 4; i < a.length; i++) { if (i > 4) sb.append(' '); sb.append(a[i]); }
                        String txt = sb.toString();
                        p.setStyle(Paint.Style.FILL);
                        p.setColor(col(a[2], Color.WHITE));
                        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                        p.setTextAlign(Paint.Align.CENTER);
                        float ts = Float.parseFloat(a[1]) * r * 2f;
                        p.setTextSize(ts);
                        float wmax = r * 1.8f, wd = p.measureText(txt);
                        if (wd > wmax) p.setTextSize(ts * wmax / wd);
                        Paint.FontMetrics fm = p.getFontMetrics();
                        c.drawText(txt, cx, cy + Float.parseFloat(a[3]) * r - (fm.ascent + fm.descent) / 2, p);
                        break;
                    }
                    default: break;
                }
            } catch (Exception ignored) { }
        }
    }

    // ───────────── 효과음 ─────────────
    static boolean hasSfx(String k) { return tab("sfx").has(k); }

    static float[] sfx(String k, Random rnd) {
        JSONObject d = tab("sfx").optJSONObject(k);
        if (d == null) return null;
        int w = d.optInt("w", 0);
        double f0 = d.optDouble("f0", 500), f1 = d.optDouble("f1", 500), dur = d.optDouble("dur", 0.3), dec = d.optDouble("dec", 6);
        double nz = d.optDouble("nz", 0), att = Math.max(0.0005, d.optDouble("att", 0.003)), h2 = d.optDouble("h2", 0), am = d.optDouble("am", 0);
        int n = (int) (SR * dur);
        float[] o = new float[n];
        double ph = 0, lp = 0;
        for (int i = 0; i < n; i++) {
            double t = (double) i / SR, x = (double) i / n;
            double env = Math.min(1, t / att) * Math.exp(-t * dec) * (am > 0 ? 0.6 + 0.4 * Math.sin(2 * Math.PI * am * t) : 1);
            double f = f0 + (f1 - f0) * x, s;
            if (w == 1) {
                double a = Math.max(0.02, Math.min(0.98, f));
                lp += a * (rnd.nextGaussian() - lp);
                s = lp / Math.sqrt(a / (2 - a)) * 0.45;
            } else {
                ph += 2 * Math.PI * f / SR;
                double sn = Math.sin(ph);
                s = w == 2 ? (sn >= 0 ? 0.5 : -0.5) : w == 3 ? 2 / Math.PI * Math.asin(sn) : sn;
                if (h2 > 0) s += h2 * Math.sin(2 * ph);
                if (nz > 0) s += nz * rnd.nextGaussian();
            }
            o[i] = (float) (s * env * 0.7);
        }
        return o;
    }

    // ───────────── 음악 (표로 만든 되풀이 16박) ─────────────
    static boolean hasMusic(String k) { return tab("music").has(k); }

    static int bpm(String k) { JSONObject d = tab("music").optJSONObject(k); return d == null ? 100 : d.optInt("bpm", 100); }

    static String musicName(String k) { JSONObject d = tab("music").optJSONObject(k); return d == null ? "음악" : d.optString("n", "음악") + " 음악"; }

    static double mtof(int m) { return 440.0 * Math.pow(2, (m - 69) / 12.0); }

    static File synthMusic(File dir, String kind) throws Exception {
        JSONObject d = tab("music").optJSONObject(kind);
        File f = new File(dir, "pickycut_mu_" + kind + "_v2.wav");
        if (f.exists() && f.length() > 10000) return f;
        int bpm = d.optInt("bpm", 100), beat = SR * 60 / bpm, beats = 16, n = beat * beats;
        float[] m = new float[n];
        Random r = new Random(11);
        JSONArray ch = d.getJSONArray("ch");
        String kick = d.optString("kick", "x..."), snr = d.optString("snare", "...."), arpMode;
        int hat = d.optInt("hat", 0), arp = d.optInt("arp", 0), bass = d.optInt("bass", 1), swing = d.optInt("swing", 0);
        float pad = (float) d.optDouble("pad", 0.1);
        for (int bar = 0; bar < 4; bar++) {
            JSONArray cj = ch.getJSONArray(bar);
            int cn = cj.length();
            double[] fq = new double[cn];
            for (int i = 0; i < cn; i++) fq[i] = mtof(cj.getInt(i));
            int at0 = bar * 4 * beat;
            if (pad > 0) for (double q : fq) PkExtra.pad(m, at0, 4 * beat, q, pad);
            double root = fq[0] / 2;
            for (int pos = 0; pos < 4; pos++) {
                int at = at0 + pos * beat;
                if (kick.charAt(pos) == 'x') PkExtra.kick(m, at, 0.85f);
                if (snr.charAt(pos) == 'x') PkExtra.snare(m, at, 0.45f, r);
                if (hat == 1) PkExtra.hat(m, at + beat / 2, 0.16f, r);
                else if (hat == 2) { PkExtra.hat(m, at, 0.1f, r); PkExtra.hat(m, at + beat / 2, 0.14f, r); }
                else if (hat == 3) { PkExtra.hat(m, at, 0.08f, r); PkExtra.hat(m, at + (int) (beat * (swing > 0 ? 0.66 : 0.5)), 0.12f, r); }
                if (bass == 1 && (pos == 0 || pos == 2)) PkExtra.tone(m, at, root, beat * 1.7, 0.3f, 0);
                else if (bass == 2) PkExtra.tone(m, at, pos % 2 == 0 ? root : root * 1.5, beat * 0.9, 0.28f, 0);
                if (arp == 1) {
                    for (int k = 0; k < 2; k++) PkExtra.tone(m, at + k * beat / 2, fq[(pos * 2 + k) % cn] * 2, beat * 0.45, 0.13f, 1);
                } else if (arp == 3) {
                    PkExtra.tone(m, at, fq[pos % cn] * 2, beat * 1.4, 0.11f, 1);
                }
            }
        }
        float pk = 0.0001f;
        for (float v : m) pk = Math.max(pk, Math.abs(v));
        float g = 0.8f / pk;
        for (int i = 0; i < n; i++) m[i] *= g;
        PkExtra.writeWav(f, m);
        return f;
    }

    // ───────────── 색 꾸미기 (표) ─────────────
    static boolean addFilter(List<Effect> fx, String key) {
        JSONObject d = tab("filters").optJSONObject(key);
        if (d == null) return false;
        double sat = d.optDouble("sat", 0), con = d.optDouble("con", 0), bri = d.optDouble("bri", 0), hue = d.optDouble("hue", 0),
                gray = d.optDouble("gray", 0), sep = d.optDouble("sep", 0);
        if (gray >= 0.5) fx.add(RgbFilter.createGrayscaleFilter());
        if (sep > 0) {
            fx.add(new RgbAdjustment.Builder().setRedScale((float) (1 + 0.16 * sep)).setBlueScale((float) (1 - 0.32 * sep)).build());
            sat -= 35 * sep;
        }
        if (Math.abs(sat) > 0.5 || Math.abs(hue) > 0.5) {
            HslAdjustment.Builder hb = new HslAdjustment.Builder();
            if (Math.abs(sat) > 0.5) hb.adjustSaturation((float) Math.max(-100, Math.min(100, sat)));
            if (Math.abs(hue) > 0.5) hb.adjustHue((float) (((hue % 360) + 360) % 360));
            fx.add(hb.build());
        }
        if (Math.abs(con) > 0.005) fx.add(new Contrast((float) Math.max(-1, Math.min(1, con))));
        if (Math.abs(bri) > 0.005) fx.add(new Brightness((float) Math.max(-1, Math.min(1, bri))));
        return true;
    }

    // ───────────── 자막 모양 (표) ─────────────
    /** 자막 한 장을 그린다. 모양 key 가 표에 없으면 null (옛 그리기 길로). */
    static android.graphics.Bitmap caption(String text, int videoW, float scale, String key, String col, String font) {
        JSONObject d = tab("capst").optJSONObject(key);
        if (d == null) return null;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface("serif".equals(font) ? Typeface.create(Typeface.SERIF, Typeface.BOLD)
                : "normal".equals(font) ? Typeface.create(Typeface.DEFAULT, Typeface.NORMAL) : Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        float size = videoW * 0.07f * scale;
        p.setTextSize(size);
        float maxW = videoW * 0.88f;
        while (p.measureText(text) > maxW && size > 12) { size *= 0.92f; p.setTextSize(size); }
        Paint.FontMetrics fm = p.getFontMetrics();
        int pad = (int) (size * 0.45f);
        int w = (int) (p.measureText(text) + pad * 2), h = (int) (fm.descent - fm.ascent + pad * 2);
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(Math.max(w, 2), Math.max(h, 2), android.graphics.Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        String band = d.optString("band", "");
        if (!band.isEmpty()) {
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(col(band, Color.BLACK));
            bg.setAlpha((int) (255 * d.optDouble("ba", 0.6)));
            c.drawRoundRect(new RectF(0, 0, w, h), size * 0.3f, size * 0.3f, bg);
        }
        float y = pad - fm.ascent;
        String sh = d.optString("sh", "");
        double shd = d.optDouble("shd", 0);
        if (!sh.isEmpty() && shd > 0) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(col(sh, Color.BLACK));
            p.setAlpha(170);
            c.drawText(text, pad + (float) (size * shd), y + (float) (size * shd), p);
        }
        double sw = d.optDouble("sw", 0);
        if (sw > 0) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth((float) (size * sw));
            p.setColor(col(d.optString("sc", "#000000"), Color.BLACK));
            c.drawText(text, pad, y, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(col(col != null && !col.isEmpty() && !"#FFFFFF".equalsIgnoreCase(col) ? col : d.optString("col", "#FFFFFF"), Color.WHITE));
        c.drawText(text, pad, y, p);
        return b;
    }

    // ───────────── 넘김(전환) ─────────────
    static boolean hasTr(String k) { return tab("tr").has(k); }

    static long trUs(String k) { JSONObject d = tab("tr").optJSONObject(k); return d == null ? 300_000L : Math.round(d.optDouble("d", 0.3) * 1e6); }

    /** 색 깔며 넘기는 것이면 black/white, 아니면 null */
    static String fadeCol(String k) {
        if ("black".equals(k)) return "black";
        if ("white".equals(k) || "flash".equals(k)) return "white";
        return null;
    }

    static boolean isMatrixTr(String k) {
        return k != null && hasTr(k) && !"none".equals(k) && fadeCol(k) == null;
    }

    /** 장면 넘김 행렬. f 는 0~1 (들어올 때 0→1, 나갈 때 0→1). in 이면 들어오는 쪽. aspect=W/H */
    static void trMatrix(android.graphics.Matrix m, String k, boolean in, float f, float aspect) {
        float g = in ? 1f - f : f;   // g: 1 이면 완전히 효과 속, 0 이면 평소
        switch (k) {
            case "zoom": m.postScale(1f + 0.5f * g, 1f + 0.5f * g); break;
            case "fastZoom": m.postScale(1f + 1.2f * g, 1f + 1.2f * g); break;
            case "zoomOut": m.postScale(1f - 0.5f * g, 1f - 0.5f * g); break;
            case "grow": m.postScale(1f - 0.85f * g, 1f - 0.85f * g); break;
            case "squeeze": m.postScale(1f, Math.max(0.04f, 1f - 0.96f * g)); break;
            case "spin": {
                m.postScale(aspect, 1f);
                m.postRotate((in ? 1 : -1) * 90f * g);
                m.postScale(1f / aspect, 1f);
                float s = 1f - 0.4f * g; m.postScale(s, s);
                break;
            }
            case "push": m.postTranslate((in ? 2f : -2f) * g, 0f); break;
            case "pushR": m.postTranslate((in ? -2f : 2f) * g, 0f); break;
            case "pushU": m.postTranslate(0f, (in ? -2f : 2f) * g); break;
            case "pushD": m.postTranslate(0f, (in ? 2f : -2f) * g); break;
            default: break;
        }
    }

    // ───────────── 조용한 곳·공 맞는 곳 찾기 ─────────────
    /** 16kHz 소리에서 조용한 덩어리(초, 시작·끝): 20ms 창 소리 크기가 바닥(아래 20%)의 6배·절대 1e-5 밑으로 minSec 이상 이어진 곳 */
    static List<double[]> quietRuns(short[] a, double minSec) {
        int win = 320, n = a.length / win;
        List<double[]> res = new ArrayList<>();
        if (n < 10) return res;
        double[] e = new double[n];
        for (int i = 0; i < n; i++) {
            double s = 0;
            for (int j = 0; j < win; j++) { double v = a[i * win + j] / 32768.0; s += v * v; }
            e[i] = s / win + 1e-10;
        }
        double[] so = e.clone();
        java.util.Arrays.sort(so);
        double floor = so[n / 5];
        double thr = Math.max(floor * 6, 1e-5);
        int i = 0;
        while (i < n) {
            if (e[i] >= thr) { i++; continue; }
            int st = i;
            while (i < n && e[i] < thr) i++;
            double len = (i - st) * win / 16000.0;
            if (len >= minSec) res.add(new double[]{st * win / 16000.0, i * win / 16000.0});
        }
        return res;
    }

    // ───────────── 목소리 바꾸기 ─────────────
    static float[] loadPcm(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0, k;
            while (off < b.length && (k = in.read(b, off, b.length - off)) > 0) off += k;
            float[] o = new float[off / 2];
            for (int i = 0; i < o.length; i++) o[i] = (short) ((b[2 * i] & 255) | (b[2 * i + 1] << 8)) / 32768f;
            return o;
        } catch (Exception e) {
            return new float[0];
        }
    }

    /** high/low: 빠르기(높낮이 같이) 바꿔 다시 뽑기 → 길이도 달라짐(높게=짧게). robot: 같은 길이에 링 변조. */
    static float[] voice(float[] x, String fx) {
        if (fx == null || fx.isEmpty() || "none".equals(fx)) return x;
        if ("robot".equals(fx)) {
            float[] o = new float[x.length];
            for (int i = 0; i < x.length; i++) {
                double t = (double) i / SR;
                double ring = Math.sin(2 * Math.PI * 70 * t);
                o[i] = (float) (x[i] * (0.35 + 0.65 * ring) * 1.4 + (i > 220 ? x[i - 220] * 0.25 : 0));
            }
            return o;
        }
        double ratio = "high".equals(fx) ? 1.3 : 0.78;
        int n = (int) (x.length / ratio);
        float[] o = new float[n];
        for (int i = 0; i < n; i++) {
            double q = i * ratio;
            int i0 = (int) q;
            double fr = q - i0;
            float a = x[Math.min(i0, x.length - 1)], b = x[Math.min(i0 + 1, x.length - 1)];
            o[i] = (float) (a + (b - a) * fr);
        }
        return o;
    }

    /** 원래 소리 목소리 바꾸기: 높게/낮게만 (로봇은 녹음에만) */
    static float pitchOf(String fx) { return "high".equals(fx) ? 1.3f : "low".equals(fx) ? 0.78f : 1f; }

    static List<String> keys(String tableName) {
        List<String> l = new ArrayList<>();
        Iterator<String> it = tab(tableName).keys();
        while (it.hasNext()) l.add(it.next());
        return l;
    }
}
