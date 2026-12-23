package kr.easyedit.app;

// pickycut v2.4: 긴 영상 배경 지우기·거꾸로·부드러운 슬로우·소리 붙이기·여러 겹 영상·열쇠 움직임·마스크·색·추적·제목 그림.
// 계산 규칙(열쇠 움직임·마스크·색)은 local.html 의 같은 이름 함수(키값·마스크알파·색점)와 같은 수식을 쓴다.

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.StatFs;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.Log;

import androidx.media3.effect.BitmapOverlay;
import androidx.media3.effect.OverlaySettings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class PkV24 {
    static final String TAG = "pickycut";
    static final int SR = 44100;

    private PkV24() { }

    static double cl(double v, double a, double b, double d) {
        if (Double.isNaN(v)) return d;
        return Math.max(a, Math.min(b, v));
    }

    // ───────── 장면 한 장씩 뽑기 (거꾸로·배경 지우기·부드러운 슬로우, 길이 제한 없음) ─────────
    /** 사람 가르기 도구를 한 번 만들어 여러 장에 돌려 쓴다. */
    static class SegHolder {
        com.google.mlkit.vision.segmentation.Segmenter seg;
        com.google.mlkit.vision.segmentation.Segmenter get() {
            if (seg == null) seg = PkV23b.newSeg();
            return seg;
        }
        void close() { if (seg != null) { try { seg.close(); } catch (Exception ignored) { } seg = null; } }
    }

    /** 내보낼 초당 장수: 고른 값이 있으면 그 값, 아니면 원본이 45 넘으면 60 아니면 30 (30 보다 낮게는 안 함). */
    static int fpsFor(double srcFps, int outFps) {
        if (outFps >= 24) return outFps;
        return srcFps > 45 ? 60 : 30;
    }

    static long freeBytes(File dir) {
        try { StatFs s = new StatFs(dir.getAbsolutePath()); return s.getAvailableBytes(); } catch (Throwable e) { return Long.MAX_VALUE; }
    }

    /**
     * 조각(원본 aMs~bMs)을 결과 길이 outUs 동안 보여 줄 낱장 jpg 목록으로 뽑는다. 장수 = 결과 길이 x fps.
     * rev: 뒤에서 앞으로. blend: 이웃한 두 원본 장면을 섞어 부드럽게(슬로우). bg: "" / blur / dark(사람만 남기기).
     * 한 장씩 만들어 디스크에 바로 쓰므로 메모리는 한 장 몫만 쓴다.
     */
    static List<File> seqFrames(Context ctx, Uri u, long aMs, long bMs, long outUs, int fps, boolean rev, boolean blend, String bg,
                                int srcW, int srcH, File dir, String tag, SegHolder sh) throws Exception {
        int n = (int) Math.max(2, Math.round(outUs / 1e6 * fps));
        double k = Math.min(1.0, 1280.0 / Math.max(1, Math.max(srcW, srcH)));
        int w = Math.max(2, (int) Math.round(srcW * k) & ~1), h = Math.max(2, (int) Math.round(srcH * k) & ~1);
        long need = (long) n * w * h / 8;
        if (need > freeBytes(dir) - 200_000_000L) throw new Exception("저장 공간이 모자라요");
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        List<File> out = new ArrayList<>();
        try {
            r.setDataSource(ctx, u);
            double srcFps = 30;
            try { srcFps = Double.parseDouble(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)); } catch (Throwable ignored) { }
            if (!(srcFps >= 5 && srcFps <= 240)) srcFps = 30;
            double pf = 1000.0 / srcFps;
            Paint pa = new Paint(Paint.FILTER_BITMAP_FLAG);
            for (int i = 0; i < n; i++) {
                double u01 = (i + 0.5) / n;
                double tMs = rev ? bMs - u01 * (bMs - aMs) : aMs + u01 * (bMs - aMs);
                Bitmap bm = grab(r, (long) (tMs * 1000), w, h);
                if (bm == null) throw new Exception("frame null");
                if (blend) {
                    double t0 = Math.floor(tMs / pf) * pf, f = (tMs - t0) / pf;
                    if (f > 0.08 && f < 0.92) {
                        Bitmap b0 = grab(r, (long) (t0 * 1000), w, h), b1 = grab(r, (long) ((t0 + pf) * 1000), w, h);
                        if (b0 != null && b1 != null) {
                            Bitmap mix = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                            Canvas c = new Canvas(mix);
                            c.drawBitmap(b0, 0, 0, null);
                            pa.setAlpha((int) Math.round(255 * f));
                            c.drawBitmap(b1, 0, 0, pa);
                            b0.recycle(); b1.recycle(); bm.recycle();
                            bm = mix;
                        } else { if (b0 != null) b0.recycle(); if (b1 != null) b1.recycle(); }
                    }
                }
                if (bg != null && !bg.isEmpty()) {
                    Bitmap res = keepPersonWith(sh.get(), bm, bg);
                    bm.recycle();
                    bm = res;
                }
                File f = new File(dir, "pickycut_rev_" + tag + "_" + i + ".jpg");
                try (OutputStream os = new FileOutputStream(f)) { bm.compress(Bitmap.CompressFormat.JPEG, 85, os); }
                bm.recycle();
                out.add(f);
            }
            return out;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    static Bitmap grab(MediaMetadataRetriever r, long tUs, int w, int h) {
        Bitmap bm = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, w, h);
        if (bm == null) bm = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h);
        if (bm != null && (bm.getWidth() != w || bm.getHeight() != h)) {
            Bitmap s = Bitmap.createScaledBitmap(bm, w, h, true);
            if (s != bm) bm.recycle();
            bm = s;
        }
        return bm;
    }

    /** 사람만 남기기(배경 흐리게 blur / 어둡게 dark). 같은 도구를 돌려 쓰므로 한 장이 빠르다. src 는 지우지 않는다. */
    static Bitmap keepPersonWith(com.google.mlkit.vision.segmentation.Segmenter seg, Bitmap src, String mode) throws Exception {
        int W = src.getWidth(), H = src.getHeight();
        double k = Math.min(1.0, 320.0 / Math.max(W, H));
        Bitmap small = k < 1 ? Bitmap.createScaledBitmap(src, Math.max(2, (int) (W * k)), Math.max(2, (int) (H * k)), true) : src;
        float[] conf;
        int mw, mh;
        try {
            com.google.mlkit.vision.segmentation.SegmentationMask mk = com.google.android.gms.tasks.Tasks.await(
                    seg.process(com.google.mlkit.vision.common.InputImage.fromBitmap(small, 0)), 40, TimeUnit.SECONDS);
            mw = mk.getWidth(); mh = mk.getHeight();
            ByteBuffer bb = mk.getBuffer();
            bb.rewind();
            conf = new float[mw * mh];
            for (int i = 0; i < conf.length && bb.remaining() >= 4; i++) conf[i] = bb.getFloat();
        } finally {
            if (small != src) small.recycle();
        }
        int[] px = new int[W * H], bp = null;
        src.getPixels(px, 0, W, 0, 0, W, H);
        if (!"dark".equals(mode)) {
            Bitmap tiny = Bitmap.createScaledBitmap(src, Math.max(2, W / 12), Math.max(2, H / 12), true);
            Bitmap bgBm = Bitmap.createScaledBitmap(tiny, W, H, true);
            tiny.recycle();
            bp = new int[W * H];
            bgBm.getPixels(bp, 0, W, 0, 0, W, H);
            bgBm.recycle();
        }
        for (int y = 0; y < H; y++) {
            int my = Math.min(mh - 1, y * mh / H);
            for (int x = 0; x < W; x++) {
                float c = conf[my * mw + Math.min(mw - 1, x * mw / W)];
                float a = (c - 0.3f) / 0.4f;
                a = a < 0 ? 0 : a > 1 ? 1 : a;
                a = a * a * (3 - 2 * a);
                int p = px[y * W + x];
                int q = bp != null ? bp[y * W + x]
                        : Color.rgb((int) (Color.red(p) * 0.3f), (int) (Color.green(p) * 0.3f), (int) (Color.blue(p) * 0.3f));
                px[y * W + x] = Color.rgb((int) (Color.red(p) * a + Color.red(q) * (1 - a)),
                        (int) (Color.green(p) * a + Color.green(q) * (1 - a)),
                        (int) (Color.blue(p) * a + Color.blue(q) * (1 - a)));
            }
        }
        Bitmap res = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        res.setPixels(px, 0, W, 0, 0, W, H);
        return res;
    }

    // ───────── 영상 속 소리 꺼내기(원래 소리 살리기·둘째 영상 소리) ─────────
    /** a~b(ms) 구간 소리를 한 줄(모노) 44100Hz 로. 소리가 없거나 못 읽으면 null. 최대 10분. */
    static float[] decodeAudio(Context ctx, Uri u, long aMs, long bMs) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(ctx, u, null);
            int ti = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { ti = i; fmt = f; break; }
            }
            if (ti < 0) return null;
            ex.selectTrack(ti);
            ex.seekTo(Math.max(0, aMs) * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();
            int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT), sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            short[] buf = new short[1 << 20];
            int n = 0;
            long firstPts = -1;
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            boolean inDone = false, outDone = false;
            int guard = 0;
            while (!outDone && guard < 3_000_000) {
                guard++;
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(10_000);
                    if (ii >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(ii);
                        int sz = ex.readSampleData(ib, 0);
                        long st = ex.getSampleTime();
                        if (sz < 0 || st > bMs * 1000 + 300_000) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, sz, st, 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(bi, 10_000);
                if (oi >= 0) {
                    if (bi.size > 0) {
                        ByteBuffer ob = codec.getOutputBuffer(oi);
                        ob.position(bi.offset);
                        ob.limit(bi.offset + bi.size);
                        ShortBuffer sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                        int cnt = sb.remaining();
                        if (firstPts < 0) firstPts = bi.presentationTimeUs;
                        if ((long) (n + cnt) < (long) 620 * sr * Math.max(1, ch)) {
                            if (n + cnt > buf.length) {
                                short[] nb = new short[Math.max(buf.length * 2, n + cnt)];
                                System.arraycopy(buf, 0, nb, 0, n);
                                buf = nb;
                            }
                            sb.get(buf, n, cnt);
                            n += cnt;
                        }
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                }
            }
            if (n < ch * 100 || firstPts < 0) return null;
            int frames = n / ch;
            long skip = Math.max(0, aMs * 1000 - firstPts) * sr / 1_000_000L;
            long want = (bMs - aMs) * (long) sr / 1000L;
            long from = Math.min(frames, skip), to = Math.min(frames, from + want);
            int m = (int) (to - from);
            if (m < 10) return null;
            float[] mono = new float[m];
            for (int i = 0; i < m; i++) {
                float s = 0;
                for (int c = 0; c < ch; c++) s += buf[(int) ((from + i) * ch + c)];
                mono[i] = s / ch / 32768f;
            }
            return sr == SR ? mono : resample(mono, (double) sr / SR);
        } catch (Throwable e) {
            Log.w(TAG, "decodeAudio fail " + e);
            return null;
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) { }
            try { ex.release(); } catch (Exception ignored) { }
        }
    }

    /** step = 원래 장수 / 새 장수 (1 보다 크면 짧아짐). 선으로 이어 맞춘다. */
    static float[] resample(float[] x, double step) {
        int n = (int) Math.max(1, Math.floor(x.length / step));
        float[] o = new float[n];
        for (int i = 0; i < n; i++) {
            double p = i * step;
            int k = (int) p;
            double f = p - k;
            float a = x[Math.min(k, x.length - 1)], b = x[Math.min(k + 1, x.length - 1)];
            o[i] = (float) (a + (b - a) * f);
        }
        return o;
    }

    static float[] reverse(float[] x) {
        float[] o = new float[x.length];
        for (int i = 0; i < x.length; i++) o[i] = x[x.length - 1 - i];
        return o;
    }

    /** 높낮이 그대로 길이만 factor 배로 늘이거나 줄인다(겹쳐 붙이기). 슬로우(0.5배속)면 factor=2. */
    static float[] stretch(float[] x, double factor) {
        if (Math.abs(factor - 1) < 1e-3) return x;
        if (x.length < 4096) return resample(x, 1.0 / factor);
        final int win = 2048, hopS = 512;
        double hopA = hopS / factor;
        int outLen = (int) (x.length * factor);
        float[] out = new float[outLen + win], norm = new float[outLen + win];
        float[] w = new float[win];
        for (int i = 0; i < win; i++) w[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / win));
        int prevA = 0;
        for (int k = 0; ; k++) {
            int so = k * hopS;
            if (so >= outLen) break;
            int ai = (int) Math.round(k * hopA);
            if (k > 0) {
                int best = ai;
                double bv = -1e30;
                int ref = prevA + hopS;
                for (int d = -256; d <= 256; d += 8) {
                    int c = ai + d;
                    if (c < 0 || c + 256 >= x.length || ref + 256 >= x.length) continue;
                    double s = 0;
                    for (int j = 0; j < 256; j += 4) s += x[c + j] * x[ref + j];
                    if (s > bv) { bv = s; best = c; }
                }
                ai = best;
            }
            prevA = ai;
            for (int i = 0; i < win; i++) {
                int a = ai + i, o = so + i;
                if (a >= x.length || a < 0 || o >= out.length) break;
                out[o] += x[a] * w[i];
                norm[o] += w[i];
            }
        }
        float[] r = new float[outLen];
        for (int i = 0; i < outLen; i++) r[i] = norm[i] > 1e-3f ? out[i] / norm[i] : 0;
        return r;
    }

    // ───────── 열쇠 움직임(키프레임) ─────────
    /** 움직임 0 직선 / 1 부드럽게 / 2 천천히 시작 / 3 천천히 끝 / 4 튕김 */
    static double ease(int e, double u) {
        u = Math.max(0, Math.min(1, u));
        switch (e) {
            case 1: return u * u * (3 - 2 * u);
            case 2: return u * u;
            case 3: return 1 - (1 - u) * (1 - u);
            case 4: { double v = u - 1; return 1 + 2.70158 * v * v * v + 1.70158 * v * v; }
            default: return u;
        }
    }

    /** 줄: {초, x(0~1), y(0~1), 크기배, 돌림(도), 짙음(0~1), 움직임번호}. 반환 {x,y,크기,돌림,짙음}. 앞뒤 밖은 처음·끝 값. */
    static double[] kfEval(float[][] k, double t) {
        if (k == null || k.length == 0) return new double[]{0.5, 0.5, 1, 0, 1};
        if (t <= k[0][0] || k.length == 1) return row(k[0]);
        if (t >= k[k.length - 1][0]) return row(k[k.length - 1]);
        int i = 1;
        while (i < k.length - 1 && k[i][0] < t) i++;
        float[] a = k[i - 1], b = k[i];
        double u = ease((int) b[6], (t - a[0]) / Math.max(1e-6, b[0] - a[0]));
        double[] r = new double[5];
        for (int j = 0; j < 5; j++) r[j] = a[j + 1] + (b[j + 1] - a[j + 1]) * u;
        return r;
    }

    static double[] row(float[] a) { return new double[]{a[1], a[2], a[3], a[4], a[5]}; }

    static float[][] parseKf(JSONArray a) {
        if (a == null || a.length() == 0) return null;
        List<float[]> l = new ArrayList<>();
        for (int i = 0; i < a.length() && i < 60; i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            l.add(new float[]{(float) o.optDouble("t", 0), (float) cl(o.optDouble("x", 0.5), -0.5, 1.5, 0.5), (float) cl(o.optDouble("y", 0.5), -0.5, 1.5, 0.5),
                    (float) cl(o.optDouble("sc", 1), 0.05, 6, 1), (float) cl(o.optDouble("rot", 0), -720, 720, 0),
                    (float) cl(o.optDouble("op", 1), 0, 1, 1), (float) cl(o.optDouble("e", 0), 0, 4, 0)});
        }
        l.sort((p, q) -> Float.compare(p[0], q[0]));
        return l.isEmpty() ? null : l.toArray(new float[0][]);
    }

    /** 추적 점: [[결과초, x(0~1), y(0~1)],...] → 줄 {us, 화면x(-1~1), 화면y(-1~1)} */
    static float[][] parseTp(JSONArray a) {
        if (a == null || a.length() < 2) return null;
        List<float[]> l = new ArrayList<>();
        for (int i = 0; i < a.length() && i < 4000; i++) {
            JSONArray r = a.optJSONArray(i);
            if (r == null || r.length() < 3) continue;
            l.add(new float[]{(float) (r.optDouble(0) * 1e6), (float) (cl(r.optDouble(1), 0, 1, 0.5) * 2 - 1), (float) (1 - cl(r.optDouble(2), 0, 1, 0.5) * 2)});
        }
        l.sort((p, q) -> Float.compare(p[0], q[0]));
        return l.size() < 2 ? null : l.toArray(new float[0][]);
    }

    static float[] tpAt(float[][] tp, double tUs) {
        if (tUs <= tp[0][0]) return new float[]{tp[0][1], tp[0][2]};
        if (tUs >= tp[tp.length - 1][0]) return new float[]{tp[tp.length - 1][1], tp[tp.length - 1][2]};
        int i = 1;
        while (i < tp.length - 1 && tp[i][0] < tUs) i++;
        float f = (float) ((tUs - tp[i - 1][0]) / Math.max(1, tp[i][0] - tp[i - 1][0]));
        return new float[]{tp[i - 1][1] + (tp[i][1] - tp[i - 1][1]) * f, tp[i - 1][2] + (tp[i][2] - tp[i - 1][2]) * f};
    }

    // ───────── 마스크 ─────────
    /** 종류 1 동그라미 2 네모 3 줄(한쪽만), 가운데(cx,cy 0~1), 반지름·반너비(w,h), 번짐 f(0~1), 거꾸로, 줄 방향 각도 */
    static class Mask {
        int type;
        float cx = 0.5f, cy = 0.5f, w = 0.4f, h = 0.4f, f = 0.1f, ang = 0;
        boolean inv;
    }

    static Mask parseMask(JSONObject o) {
        if (o == null) return null;
        int t = o.optInt("type", 0);
        if (t < 1 || t > 3) return null;
        Mask m = new Mask();
        m.type = t;
        m.cx = (float) cl(o.optDouble("cx", 0.5), -0.5, 1.5, 0.5); m.cy = (float) cl(o.optDouble("cy", 0.5), -0.5, 1.5, 0.5);
        m.w = (float) cl(o.optDouble("w", 0.4), 0.02, 2, 0.4); m.h = (float) cl(o.optDouble("h", 0.4), 0.02, 2, 0.4);
        m.f = (float) cl(o.optDouble("f", 0.1), 0, 1, 0.1); m.ang = (float) cl(o.optDouble("ang", 0), -360, 360, 0);
        m.inv = o.optBoolean("inv", false);
        return m;
    }

    /** 0(가려짐)~1(보임). (x,y) 는 0~1 안의 자리. 동그라미는 가로 반지름 w, 세로 반지름 h (그림 크기 비율). */
    static double maskAlpha(Mask m, double x, double y) {
        double d;
        if (m.type == 1) {
            double dx = (x - m.cx) / m.w, dy = (y - m.cy) / m.h;
            d = Math.sqrt(dx * dx + dy * dy) - 1;
        } else if (m.type == 2) {
            d = Math.max(Math.abs(x - m.cx) / m.w, Math.abs(y - m.cy) / m.h) - 1;
        } else {
            double r = Math.toRadians(m.ang);
            d = ((x - m.cx) * Math.cos(r) + (y - m.cy) * Math.sin(r)) / Math.max(0.02, m.w);
        }
        double a;
        if (m.f <= 0.001) a = d < 0 ? 1 : 0;
        else {
            double u = Math.max(0, Math.min(1, (d + m.f) / (2 * m.f)));
            a = 1 - u * u * (3 - 2 * u);
        }
        return m.inv ? 1 - a : a;
    }

    /** 그림 한 장의 투명도에 마스크를 곱한다(bm 은 바뀐다). */
    static void applyMask(Bitmap bm, Mask mk) {
        int w = bm.getWidth(), h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        for (int y = 0; y < h; y++) {
            double fy = (y + 0.5) / h;
            for (int x = 0; x < w; x++) {
                int p = px[y * w + x];
                int a0 = p >>> 24;
                if (a0 == 0) continue;
                int a = (int) Math.round(a0 * maskAlpha(mk, (x + 0.5) / w, fy));
                px[y * w + x] = (a << 24) | (p & 0xFFFFFF);
            }
        }
        bm.setPixels(px, 0, w, 0, 0, w, h);
    }

    /** 영상 전체에 거는 마스크: 안쪽은 그대로, 바깥은 검게(짙음 dim). 영상 위에 덮는 그림. */
    static Bitmap maskCover(int W, int H, Mask m, float dim) {
        int w = Math.max(2, W / 4), h = Math.max(2, H / 4);
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                double a = 1 - maskAlpha(m, (x + 0.5) / w, (y + 0.5) / h);
                px[y * w + x] = ((int) Math.round(255 * a * dim) << 24);
            }
        Bitmap s = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        s.setPixels(px, 0, w, 0, 0, w, h);
        Bitmap big = Bitmap.createScaledBitmap(s, W, H, true);
        if (big != s) s.recycle();
        return big;
    }

    /** 가장자리 어둡게(비네팅) 전체 그림. strength 0~1 */
    static Bitmap vignette(int W, int H, float strength) {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        float r = (float) Math.sqrt((double) W * W + (double) H * H) / 2f;
        Paint p = new Paint();
        int edge = Color.argb((int) Math.round(255 * Math.max(0, Math.min(1, strength)) * 0.9), 0, 0, 0);
        p.setShader(new RadialGradient(W / 2f, H / 2f, r, new int[]{Color.TRANSPARENT, Color.TRANSPARENT, edge}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, p);
        return b;
    }

    // ───────── 색 보정 ─────────
    static double c01(double v) { return v < 0 ? 0 : v > 1 ? 1 : v; }

    static double sstep(double a, double b, double v) { double u = c01((v - a) / (b - a)); return u * u * (3 - 2 * u); }

    /** 한 점의 색(0~1) 에 보정을 건다. q: {밝기, 대비, 채도, 온도, 틴트, 하이라이트, 그림자} 모두 -1~1 */
    static double[] colorPix(double r, double g, double b, double[] q) {
        double L = 0.299 * r + 0.587 * g + 0.114 * b;
        double add = q[0] * 0.3 + q[6] * 0.3 * (1 - sstep(0, 0.5, L)) + q[5] * 0.3 * sstep(0.5, 1, L);
        double[] v = {r + add, g + add, b + add};
        double ct = 1 + q[1] * 0.8;
        for (int i = 0; i < 3; i++) v[i] = (v[i] - 0.5) * ct + 0.5;
        double gray = 0.299 * v[0] + 0.587 * v[1] + 0.114 * v[2], sat = 1 + q[2];
        for (int i = 0; i < 3; i++) v[i] = gray + (v[i] - gray) * sat;
        v[0] += q[3] * 0.12 + q[4] * 0.04; v[2] += -q[3] * 0.12 + q[4] * 0.04; v[1] += -q[4] * 0.08;
        for (int i = 0; i < 3; i++) v[i] = c01(v[i]);
        return v;
    }

    static double[] colorQ(JSONObject c) {
        if (c == null) return null;
        String[] ks = {"br", "ct", "sat", "temp", "tint", "hi", "sh"};
        double[] q = new double[7];
        boolean any = false;
        for (int i = 0; i < 7; i++) { q[i] = cl(c.optDouble(ks[i], 0), -1, 1, 0); if (Math.abs(q[i]) > 0.005) any = true; }
        return any ? q : null;
    }

    static int[][][] colorCube(double[] q) {
        final int N = 17;
        int[][][] cube = new int[N][N][N];
        for (int r = 0; r < N; r++)
            for (int g = 0; g < N; g++)
                for (int b = 0; b < N; b++) {
                    double[] v = colorPix(r / (N - 1.0), g / (N - 1.0), b / (N - 1.0), q);
                    cube[r][g][b] = Color.rgb((int) Math.round(v[0] * 255), (int) Math.round(v[1] * 255), (int) Math.round(v[2] * 255));
                }
        return cube;
    }

    // ───────── 겹쳐 얹는 영상(여러 겹) ─────────
    static class LayerSpec {
        List<File> frames = new ArrayList<>();
        long at, len;           // 결과 영상 시각 us
        boolean green;
        float baseSz = 0.3f;    // 낱장을 만든 폭(영상 폭 비율)
        float x = 0.5f, y = 0.5f, sz = 0.3f, rot = 0, op = 1;
        float[][] kf;           // 열쇠 움직임(초는 이 겹이 시작한 때부터)
        Mask mask;
    }

    static class LayerOv extends BitmapOverlay {
        final LayerSpec L;
        final long pieceO, off;
        final OverlaySettings offSet = new OverlaySettings.Builder().setAlphaScale(0f).build();
        Bitmap cur;
        int curIdx = -1;
        long base = Long.MIN_VALUE;

        LayerOv(LayerSpec l, long pieceOUs, long offUs) { L = l; pieceO = pieceOUs; off = offUs; }

        long tg(long pts) {
            if (base == Long.MIN_VALUE) base = pts;
            return pieceO + (pts - base) + off;
        }

        @Override
        public Bitmap getBitmap(long pts) {
            long t = tg(pts);
            int i = t < L.at || t >= L.at + L.len ? Math.max(0, curIdx)
                    : (int) Math.min(L.frames.size() - 1, (t - L.at) * L.frames.size() / Math.max(1, L.len));
            if (i != curIdx || cur == null) {
                Bitmap b = BitmapFactory.decodeFile(L.frames.get(i).getAbsolutePath());
                if (b != null) {
                    Bitmap m = b.copy(Bitmap.Config.ARGB_8888, true);
                    if (m != b) b.recycle();
                    if (L.green) PkV23b.keyGreen(m);
                    if (L.mask != null) applyMask(m, L.mask);
                    cur = m; curIdx = i;
                } else if (cur == null) cur = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
            }
            return cur;
        }

        @Override
        public OverlaySettings getOverlaySettings(long pts) {
            long t = tg(pts);
            if (t < L.at || t >= L.at + L.len) return offSet;
            float x = L.x, y = L.y, sz = L.sz, rot = L.rot, op = L.op;
            if (L.kf != null) {
                double[] v = kfEval(L.kf, (t - L.at) / 1e6);
                x = (float) v[0]; y = (float) v[1]; sz = (float) (L.sz * v[2]); rot = (float) v[3]; op = (float) v[4];
            }
            float sc = Math.max(0.02f, sz / Math.max(0.02f, L.baseSz));
            return new OverlaySettings.Builder().setBackgroundFrameAnchor(x * 2 - 1, 1 - y * 2).setOverlayFrameAnchor(0f, 0f)
                    .setScale(sc, sc).setRotationDegrees(rot).setAlphaScale(Math.max(0f, Math.min(1f, op))).build();
        }
    }

    // ───────── 따라가기(점 추적) ─────────
    /** 고른 점(x,y 0~1)을 aMs~bMs 동안 따라간다. 반환 줄: {원본 초, x, y}. 0.1초마다. 작은 흑백 그림에서 둘레 조각을 맞춰 본다. */
    static List<float[]> track(Context ctx, Uri u, long aMs, long bMs, double px0, double py0, int srcW, int srcH) throws Exception {
        // v2.5: 그림을 차례로 한 번만 풀어 따라간다(옛 길은 11초 조각에 23초 걸림, 12-11 잼). 안 되면 옛 길.
        long t0 = System.currentTimeMillis();
        List<Long> ts = new ArrayList<>();
        for (long t = aMs; t <= bMs; t += 100) ts.add(t);
        final List<float[]> out = new ArrayList<>();
        final double[] c = {-1, -1}, rc = {0, 0};
        final int[][] ref = {null};
        final int[] k = {0};
        final int P = 9, S = 16, N = 5;   // 기준 조각은 0.5초마다 새로(매번 새로면 반올림이 쌓여 밀림: 12-11 정답 영상 오차 0.027→0.0017)
        boolean ok = PkEar.each(ctx, u, ts, 192, (tMs, cur, w, h) -> {
            if (c[0] < 0) { c[0] = Math.max(P, Math.min(w - 1 - P, px0 * w)); c[1] = Math.max(P, Math.min(h - 1 - P, py0 * h)); rc[0] = c[0]; rc[1] = c[1]; }
            if (ref[0] != null) {
                int ix = (int) Math.round(rc[0]), iy = (int) Math.round(rc[1]);
                int sx = (int) Math.round(c[0]), sy = (int) Math.round(c[1]);
                int D = 2 * S + 1;
                long[] m = new long[D * D];
                java.util.Arrays.fill(m, -1);
                int bx = sx, by = sy;
                long best = Long.MAX_VALUE;
                for (int dy = -S; dy <= S; dy++) {
                    for (int dx = -S; dx <= S; dx++) {
                        int nx = sx + dx, ny = sy + dy;
                        if (nx - P < 0 || ny - P < 0 || nx + P >= w || ny + P >= h) continue;
                        long sad = 0;
                        for (int yy = -P; yy <= P; yy++) {
                            int ro = (ny + yy) * w + nx, rp = (iy + yy) * w + ix;
                            for (int xx = -P; xx <= P; xx++) sad += Math.abs(cur[ro + xx] - ref[0][rp + xx]);
                        }
                        m[(dy + S) * D + dx + S] = sad;
                        long s2 = sad + Math.round((Math.abs(nx - c[0]) + Math.abs(ny - c[1])) * 6);
                        if (s2 < best) { best = s2; bx = nx; by = ny; }
                    }
                }
                double fx = bx, fy = by;   // 칸 사이 값(이웃 둘로 포물선)
                int qx = bx - sx + S, qy = by - sy + S;
                if (qx > 0 && qx < D - 1) {
                    long a = m[qy * D + qx - 1], b = m[qy * D + qx], e = m[qy * D + qx + 1];
                    if (a >= 0 && e >= 0 && a - 2 * b + e > 0) fx += Math.max(-0.5, Math.min(0.5, (a - e) / (2.0 * (a - 2 * b + e))));
                }
                if (qy > 0 && qy < D - 1) {
                    long a = m[(qy - 1) * D + qx], b = m[qy * D + qx], e = m[(qy + 1) * D + qx];
                    if (a >= 0 && e >= 0 && a - 2 * b + e > 0) fy += Math.max(-0.5, Math.min(0.5, (a - e) / (2.0 * (a - 2 * b + e))));
                }
                c[0] = Math.max(P, Math.min(w - 1 - P, fx + (rc[0] - ix)));
                c[1] = Math.max(P, Math.min(h - 1 - P, fy + (rc[1] - iy)));
            }
            if (ref[0] == null || k[0] % N == 0) { ref[0] = cur; rc[0] = c[0]; rc[1] = c[1]; }
            k[0]++;
            out.add(new float[]{tMs / 1000f, (float) (c[0] / w), (float) (c[1] / h)});
        }, Math.max(60_000L, (bMs - aMs) * 3));
        Log.i("pickycut", "track each ok=" + ok + " n=" + out.size() + "/" + ts.size() + " ms=" + (System.currentTimeMillis() - t0));
        if (ok && out.size() >= Math.max(2, ts.size() * 8 / 10)) return smooth3(out);
        return trackOld(ctx, u, aMs, bMs, px0, py0, srcW, srcH);
    }

    static List<float[]> smooth3(List<float[]> out) {
        if (out.size() <= 3) return out;
        List<float[]> sm = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            float sx = 0, sy = 0;
            int c = 0;
            for (int j = Math.max(0, i - 1); j <= Math.min(out.size() - 1, i + 1); j++) { sx += out.get(j)[1]; sy += out.get(j)[2]; c++; }
            sm.add(new float[]{out.get(i)[0], sx / c, sy / c});
        }
        return sm;
    }

    static List<float[]> trackOld(Context ctx, Uri u, long aMs, long bMs, double px0, double py0, int srcW, int srcH) throws Exception {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        List<float[]> out = new ArrayList<>();
        try {
            r.setDataSource(ctx, u);
            int w = 192, h = Math.max(32, (int) Math.round(192.0 * Math.max(1, srcH) / Math.max(1, srcW)));
            int[] prev = null;
            double cx = px0 * w, cy = py0 * h;
            final int P = 9, S = 16;
            for (long t = aMs; t <= bMs; t += 100) {
                Bitmap b = grab(r, t * 1000, w, h);
                if (b == null) { if (!out.isEmpty()) out.add(new float[]{t / 1000f, (float) (cx / w), (float) (cy / h)}); continue; }
                int[] cur = PkV23b.grayOf(b);
                b.recycle();
                if (prev != null) {
                    int bx = 0, by = 0;
                    long best = Long.MAX_VALUE;
                    int icx = (int) Math.round(cx), icy = (int) Math.round(cy);
                    for (int dy = -S; dy <= S; dy++) {
                        for (int dx = -S; dx <= S; dx++) {
                            int nx = icx + dx, ny = icy + dy;
                            if (nx - P < 0 || ny - P < 0 || nx + P >= w || ny + P >= h) continue;
                            if (icx - P < 0 || icy - P < 0 || icx + P >= w || icy + P >= h) continue;
                            long sad = 0;
                            for (int yy = -P; yy <= P; yy++) {
                                int ro = (ny + yy) * w + nx, rp = (icy + yy) * w + icx;
                                for (int xx = -P; xx <= P; xx++) sad += Math.abs(cur[ro + xx] - prev[rp + xx]);
                            }
                            sad += (long) (Math.abs(dx) + Math.abs(dy)) * 6;
                            if (sad < best) { best = sad; bx = dx; by = dy; }
                        }
                    }
                    cx = Math.max(P, Math.min(w - 1 - P, cx + bx));
                    cy = Math.max(P, Math.min(h - 1 - P, cy + by));
                }
                prev = cur;
                out.add(new float[]{t / 1000f, (float) (cx / w), (float) (cy / h)});
            }
            if (out.size() > 3) {   // 이웃 세 점 평균으로 떨림을 눌러 준다
                List<float[]> sm = new ArrayList<>();
                for (int i = 0; i < out.size(); i++) {
                    float sx = 0, sy = 0;
                    int c = 0;
                    for (int j = Math.max(0, i - 1); j <= Math.min(out.size() - 1, i + 1); j++) { sx += out.get(j)[1]; sy += out.get(j)[2]; c++; }
                    sm.add(new float[]{out.get(i)[0], sx / c, sy / c});
                }
                return sm;
            }
            return out;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    // ───────── 제목 그림(글로 그림 그리기) ─────────
    static int[] cardColors(String st) {
        switch (st == null ? "" : st) {
            case "green": return new int[]{0xFF0B5D3B, 0xFF1F9D55, 0xFFFFFFFF};
            case "sunset": return new int[]{0xFFF2994A, 0xFFEB5757, 0xFFFFFFFF};
            case "dark": return new int[]{0xFF111111, 0xFF2B2B2B, 0xFFFFD84D};
            case "paper": return new int[]{0xFFF7F1E3, 0xFFEADFC4, 0xFF2A2A2A};
            case "sky": return new int[]{0xFF56CCF2, 0xFF2F80ED, 0xFFFFFFFF};
            case "plum": return new int[]{0xFF4A148C, 0xFF8E24AA, 0xFFFFFFFF};
            case "gold": return new int[]{0xFF3B2F0B, 0xFFB8860B, 0xFFFFF3C4};
            case "mint": return new int[]{0xFF0F4C5C, 0xFF3BB78F, 0xFFFFFFFF};
            case "red": return new int[]{0xFF7A0C0C, 0xFFE53935, 0xFFFFFFFF};
            default: return new int[]{0xFF0B1F4D, 0xFF2D5BE3, 0xFFFFFFFF};
        }
    }

    /** 글 한 줄(또는 두 줄)을 크게 쓴 제목 그림: 배경은 그라데이션 + 굵은 줄 무늬. W x H */
    static Bitmap titleCard(int W, int H, String text, String sub, String style) {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int[] col = cardColors(style);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, W * 0.6f, H, col[0], col[1], Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, p);
        p.setShader(null);
        p.setColor((col[2] & 0xFFFFFF) | 0x22000000);
        float band = Math.min(W, H) * 0.06f;
        c.save();
        c.rotate(-18, W / 2f, H / 2f);
        for (int i = -2; i < 6; i++) c.drawRect(-W, H * (0.1f + i * 0.2f), W * 2, H * (0.1f + i * 0.2f) + band, p);
        c.restore();
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(col[2]);
        tp.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tp.setTextSize(Math.min(W, H) * 0.12f);
        tp.setShadowLayer(Math.min(W, H) * 0.01f, 0, 4, 0xAA000000);
        String t = text == null ? "" : text;
        if (t.length() > 40) t = t.substring(0, 40);
        int tw = (int) (W * 0.84f);
        StaticLayout sl = new StaticLayout(t, tp, tw, Layout.Alignment.ALIGN_CENTER, 1.1f, 0f, false);
        while (sl.getHeight() > H * 0.55f && tp.getTextSize() > 20) {
            tp.setTextSize(tp.getTextSize() * 0.9f);
            sl = new StaticLayout(t, tp, tw, Layout.Alignment.ALIGN_CENTER, 1.1f, 0f, false);
        }
        boolean hasSub = sub != null && !sub.isEmpty();
        float top = (H - sl.getHeight()) / 2f - (hasSub ? H * 0.04f : 0);
        c.save();
        c.translate((W - tw) / 2f, top);
        sl.draw(c);
        c.restore();
        if (hasSub) {
            TextPaint sp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            sp.setColor(col[2]);
            sp.setAlpha(220);
            sp.setTextSize(Math.min(W, H) * 0.05f);
            StaticLayout s2 = new StaticLayout(sub.length() > 50 ? sub.substring(0, 50) : sub, sp, tw, Layout.Alignment.ALIGN_CENTER, 1.1f, 0f, false);
            c.save();
            c.translate((W - tw) / 2f, top + sl.getHeight() + H * 0.03f);
            s2.draw(c);
            c.restore();
        }
        return b;
    }

    static File cardFile(Context ctx, String json, int W, int H, int no) throws Exception {
        JSONObject o = new JSONObject(json);
        Bitmap b = titleCard(W, H, o.optString("t", ""), o.optString("sub", ""), o.optString("st", "navy"));
        File f = new File(ctx.getCacheDir(), "pickycut_rev_card" + no + ".jpg");
        try (OutputStream os = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.JPEG, 92, os); }
        b.recycle();
        return f;
    }
}
