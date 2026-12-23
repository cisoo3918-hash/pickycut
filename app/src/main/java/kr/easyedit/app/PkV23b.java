package kr.easyedit.app;

// pickycut v2.3b: 들어오는 움직임·영상 위 영상·흔들림 잡기·사람 가운데·움직이는 영상 배경 지우기.
// 움직임 계산은 local.html 의 움직임값() 과 똑같은 글자(수식)를 쓴다.

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Log;

import androidx.media3.effect.BitmapOverlay;
import androidx.media3.effect.MatrixTransformation;
import androidx.media3.effect.OverlaySettings;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class PkV23b {
    static final String TAG = "pickycut";
    static final long ANIM_US = 500_000;

    // ───────── 들어오는 움직임 ─────────
    static float eo(float g) { float u = 1 - g; return 1 - u * u * u; }

    static float bo(float g) { float u = g - 1; return 1 + 2.70158f * u * u * u + 1.70158f * u * u; }

    static float cl01(float g) { return g < 0 ? 0 : g > 1 ? 1 : g; }

    /** {크기, 짙음, 옆으로 밀림(화면 좌표 -1~1 기준)}. an: pop/slide/grow/fade/없음. g: 0~1(움직임 진행) */
    static float[] anim(String an, float g) {
        g = cl01(g);
        float sc = 1, al = 1, dx = 0;
        if ("pop".equals(an)) { sc = bo(g); al = Math.min(1f, g * 4f); }
        else if ("slide".equals(an)) { al = Math.min(1f, g * 3f); dx = -(1 - eo(g)) * 1.4f; }
        else if ("grow".equals(an)) { sc = eo(g); al = Math.min(1f, g * 3f); }
        else if ("fade".equals(an)) { al = g; }
        if (sc < 0.01f) sc = 0.01f;
        return new float[]{sc, al, dx};
    }

    static String anOf(String a) {
        return "pop".equals(a) || "slide".equals(a) || "grow".equals(a) || "fade".equals(a) ? a : "";
    }

    static float smooth(float u) { u = cl01(u); return u * u * (3 - 2 * u); }

    /** 자막·스티커 한 장에 움직임을 입힌다. 시각은 조각이 처음 받은 프레임을 0 으로 잰다. */
    static class Anim extends BitmapOverlay {
        final Bitmap bm;
        final long vs, ve, s, e, off;
        final String an;
        final boolean path;
        final float x0, y0, x1, y1;
        final OverlaySettings offSet = new OverlaySettings.Builder().setAlphaScale(0f).build();
        long base = Long.MIN_VALUE;

        Anim(LocalEdit.Ov v, long vsUs, long veUs, long sUs, long eUs, long offUs) {
            bm = v.bm; vs = vsUs; ve = veUs; s = sUs; e = eUs; off = offUs;
            an = v.an == null ? "" : v.an; path = v.path; x0 = v.x0; y0 = v.y0; x1 = v.x1; y1 = v.y1;
            tp = v.tp; kf = v.kf;
        }
        final float[][] tp, kf;   // v2.4 따라가기 점(시각은 시작 기준 us)·열쇠 움직임(시각은 시작 기준 초)

        @Override
        public Bitmap getBitmap(long pts) { return bm; }

        @Override
        public OverlaySettings getOverlaySettings(long pts) {
            if (base == Long.MIN_VALUE) base = pts;
            long t = pts - base + off;
            if (t < vs || t >= ve) return offSet;
            float g = an.isEmpty() ? 1f : (t - s) / (float) ANIM_US;
            float[] a = anim(an, g);
            float x = x0, y = y0;
            if (path && e > s) { float u = smooth((t - s) / (float) (e - s)); x = x0 + (x1 - x0) * u; y = y0 + (y1 - y0) * u; }
            float scl = a[0], al = a[1], rot = 0f;
            if (tp != null) { float[] q = PkV24.tpAt(tp, t - s); x = q[0]; y = q[1]; }
            if (kf != null) {
                double[] kv = PkV24.kfEval(kf, (t - s) / 1e6);
                if (tp == null) { x = (float) (kv[0] * 2 - 1); y = (float) (1 - kv[1] * 2); }
                scl *= (float) kv[2]; rot = (float) kv[3]; al *= (float) kv[4];
            }
            return new OverlaySettings.Builder().setBackgroundFrameAnchor(Math.max(-1.5f, Math.min(1.5f, x + a[2])), y)
                    .setOverlayFrameAnchor(0f, 0f).setScale(scl, scl).setRotationDegrees(rot).setAlphaScale(Math.max(0f, Math.min(1f, al))).build();
        }
    }

    // ───────── 영상 위 영상 ─────────
    /** 두 번째 영상을 작게 얹는다: 미리 뽑은 장면 그림(jpg)을 때에 맞춰 바꿔 끼운다(영상 위 영상). green 이면 초록 배경을 지운다. */
    static class Pip extends BitmapOverlay {
        final List<File> frames;
        final long at, len, pieceO, off;
        final boolean green;
        final float cx, cy;
        final OverlaySettings on, offSet = new OverlaySettings.Builder().setAlphaScale(0f).build();
        Bitmap cur;
        int curIdx = -1;
        long base = Long.MIN_VALUE;

        Pip(List<File> frames, long atUs, long lenUs, long pieceOUs, long offUs, boolean green, float cx, float cy) {
            this.frames = frames; at = atUs; len = lenUs; pieceO = pieceOUs; off = offUs; this.green = green; this.cx = cx; this.cy = cy;
            on = new OverlaySettings.Builder().setBackgroundFrameAnchor(cx, cy).setOverlayFrameAnchor(0f, 0f).build();
        }

        int idxAt(long pts) {
            if (base == Long.MIN_VALUE) base = pts;
            long tg = pieceO + (pts - base) + off;
            if (tg < at || tg >= at + len) return -1;
            return (int) Math.min(frames.size() - 1, (tg - at) * frames.size() / Math.max(1, len));
        }

        @Override
        public Bitmap getBitmap(long pts) {
            int i = idxAt(pts);
            if (i < 0) i = Math.max(0, curIdx);
            if (i != curIdx || cur == null) {
                Bitmap b = BitmapFactory.decodeFile(frames.get(i).getAbsolutePath());
                if (b != null) {
                    Bitmap m = b.copy(Bitmap.Config.ARGB_8888, true);
                    if (m != b) b.recycle();
                    if (green) keyGreen(m);
                    cur = m; curIdx = i;
                } else if (cur == null) cur = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
            }
            return cur;
        }

        @Override
        public OverlaySettings getOverlaySettings(long pts) { return idxAt(pts) >= 0 ? on : offSet; }
    }

    /** 초록 배경 지우기: 초록이 빨강·파랑보다 확실히 센 곳을 투명하게, 가장자리 초록 번짐은 눌러 준다. */
    static void keyGreen(Bitmap m) {
        int w = m.getWidth(), h = m.getHeight();
        int[] px = new int[w * h];
        m.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < px.length; i++) {
            int p = px[i], r = Color.red(p), g = Color.green(p), b = Color.blue(p);
            int d = g - Math.max(r, b);
            if (d <= 12) continue;
            float a = d >= 55 ? 0f : 1f - (d - 12) / 43f;
            int g2 = Math.min(g, Math.max(r, b) + 6);
            px[i] = Color.argb(Math.round(255 * a), r, g2, b);
        }
        m.setPixels(px, 0, w, 0, 0, w, h);
    }

    /** 두 번째 영상에서 장면 n 장을 jpg 로 (폭 w, 높이는 비율대로). */
    static List<File> pipFrames(Context ctx, Uri u, long aMs, long bMs, int n, int w, File dir, String tag) throws Exception {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        List<File> out = new ArrayList<>();
        try {
            r.setDataSource(ctx, u);
            int vw = Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int vh = Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if ("90".equals(rot) || "270".equals(rot)) { int t = vw; vw = vh; vh = t; }
            int pw = Math.max(2, w & ~1), ph = Math.max(2, (int) Math.round(pw * (double) vh / Math.max(1, vw)) & ~1);
            double step = (bMs - aMs) / (double) n;
            for (int i = 0; i < n; i++) {
                long tUs = (long) ((aMs + (i + 0.5) * step) * 1000);
                Bitmap bm = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, pw, ph);
                if (bm == null) bm = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, pw, ph);
                if (bm == null) throw new Exception("pip frame null");
                File f = new File(dir, "pickycut_rev_pip" + tag + "_" + i + ".jpg");
                try (OutputStream os = new FileOutputStream(f)) { bm.compress(Bitmap.CompressFormat.JPEG, 88, os); }
                bm.recycle();
                out.add(f);
            }
            return out;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    // ───────── 흔들림 잡기 ─────────
    /** 조각 안(결과 시각 us)의 보정값: 화면 좌표(-1~1)로 옮기고 살짝 키운다. */
    static class StabFx implements MatrixTransformation {
        final long[] t;
        final float[] dx, dy;
        final float zoom;
        final long off;
        final boolean skipZero;
        long base = Long.MIN_VALUE;

        StabFx(long[] t, float[] dx, float[] dy, float zoom, long offUs, boolean skipZero) {
            this.t = t; this.dx = dx; this.dy = dy; this.zoom = zoom; off = offUs; this.skipZero = skipZero;
        }

        @Override
        public Matrix getMatrix(long pts) {
            Matrix m = new Matrix();
            if (skipZero && pts == 0 && base == Long.MIN_VALUE) return m;
            if (base == Long.MIN_VALUE) base = pts;
            long tt = pts - base + off;
            float x, y;
            if (tt <= t[0]) { x = dx[0]; y = dy[0]; }
            else if (tt >= t[t.length - 1]) { x = dx[t.length - 1]; y = dy[t.length - 1]; }
            else {
                int k = 1;
                while (k < t.length - 1 && t[k] < tt) k++;
                float f = (tt - t[k - 1]) / (float) Math.max(1, t[k] - t[k - 1]);
                x = dx[k - 1] + (dx[k] - dx[k - 1]) * f; y = dy[k - 1] + (dy[k] - dy[k - 1]) * f;
            }
            m.postTranslate(x, y);
            m.postScale(zoom, zoom);
            return m;
        }
    }

    static final float STAB_ZOOM = 1.08f;

    static int[] grayOf(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < px.length; i++) { int p = px[i]; px[i] = (Color.red(p) * 77 + Color.green(p) * 150 + Color.blue(p) * 29) >> 8; }
        return px;
    }

    /** 두 작은 흑백 그림 사이 어긋남(픽셀): cur 이 prev 에서 (dx,dy) 만큼 움직였다고 본다. 가운데 80% 만 비교. */
    static int[] blockShift(int[] prev, int[] cur, int w, int h, int range) {
        int x0 = w / 10 + range, x1 = w - w / 10 - range, y0 = h / 10 + range, y1 = h - h / 10 - range;
        long best = Long.MAX_VALUE;
        int bx = 0, by = 0;
        for (int dy = -range; dy <= range; dy++) {
            for (int dx = -range; dx <= range; dx++) {
                long sad = 0;
                for (int y = y0; y < y1; y += 2) {
                    int ro = y * w, rp = (y - dy) * w;
                    for (int x = x0; x < x1; x += 2) sad += Math.abs(cur[ro + x] - prev[rp + x - dx]);
                }
                sad = sad + (long) (Math.abs(dx) + Math.abs(dy)) * 40;   // 같은 값이면 덜 움직인 쪽
                if (sad < best) { best = sad; bx = dx; by = dy; }
            }
        }
        return new int[]{bx, by};
    }

    /** blockShift 와 같되 이웃 둘로 칸 사이 값까지(포물선). */
    static float[] blockShiftF(int[] prev, int[] cur, int w, int h, int range) {
        int x0 = w / 10 + range, x1 = w - w / 10 - range, y0 = h / 10 + range, y1 = h - h / 10 - range;
        int D = 2 * range + 1;
        long[] m = new long[D * D];
        long best = Long.MAX_VALUE;
        int bx = 0, by = 0;
        for (int dy = -range; dy <= range; dy++) {
            for (int dx = -range; dx <= range; dx++) {
                long sad = 0;
                for (int y = y0; y < y1; y += 2) {
                    int ro = y * w, rp = (y - dy) * w;
                    for (int x = x0; x < x1; x += 2) sad += Math.abs(cur[ro + x] - prev[rp + x - dx]);
                }
                m[(dy + range) * D + dx + range] = sad;
                sad = sad + (long) (Math.abs(dx) + Math.abs(dy)) * 40;
                if (sad < best) { best = sad; bx = dx; by = dy; }
            }
        }
        float fx = bx, fy = by;
        int qx = bx + range, qy = by + range;
        if (qx > 0 && qx < D - 1) { long a = m[qy * D + qx - 1], b = m[qy * D + qx], e = m[qy * D + qx + 1]; if (a - 2 * b + e > 0) fx += (float) Math.max(-0.5, Math.min(0.5, (a - e) / (2.0 * (a - 2 * b + e)))); }
        if (qy > 0 && qy < D - 1) { long a = m[(qy - 1) * D + qx], b = m[qy * D + qx], e = m[(qy + 1) * D + qx]; if (a - 2 * b + e > 0) fy += (float) Math.max(-0.5, Math.min(0.5, (a - e) / (2.0 * (a - 2 * b + e)))); }
        return new float[]{fx, fy};
    }

    /**
     * 조각(원본 aMs~bMs, 빠르기 sp) 흔들림을 재서 보정 표를 만든다. 반환: {t(us), dx, dy} 또는 null(못 쟀음).
     * 장면 n 장(최대 60)을 작은 흑백으로 뽑아 이웃끼리 어긋남을 재고, 이어 붙인 길을 1초 안팎으로 매끈하게 만든 뒤
     * (매끈한 길 - 실제 길)만큼 반대로 옮긴다. 화면의 3% 넘게는 옮기지 않는다(살짝 키워 가장자리 가림).
     */
    static Object[] stabTable(Context ctx, Uri u, long aMs, long bMs, double sp, int srcW, int srcH) {
        // v2.5: 그림을 차례로 한 번만 풀어 잰다(옛 길은 11초 조각에 12.9초, 12-11 잼). 안 되면 옛 길.
        long span = bMs - aMs;
        if (span < 600) return null;
        int n = (int) Math.max(4, Math.min(240, span / 66));   // 12-11: 0.15초→0.066초 간격(옆 떨림 1.9→1.0px, PC 모의). 차례 풀기라 값 거의 그대로
        double step = span / (double) (n - 1);
        List<Long> ts = new ArrayList<>();
        final java.util.HashMap<Long, Integer> idx = new java.util.HashMap<>();
        for (int i = 0; i < n; i++) { long t = Math.round(aMs + i * step); if (!idx.containsKey(t)) { ts.add(t); idx.put(t, i); } }
        final int[][] g = new int[n][];
        final int[] wh = {0, 0};
        long t0 = System.currentTimeMillis();
        boolean ok = PkEar.each(ctx, u, ts, 96, (tMs, cur, w, h) -> {
            Integer i = idx.get(tMs);
            if (i != null) { g[i] = cur; wh[0] = w; wh[1] = h; }
        }, Math.max(60_000L, span * 3));
        boolean full = ok;
        for (int[] x : g) if (x == null) full = false;
        Log.i(TAG, "stab each ok=" + ok + " full=" + full + " ms=" + (System.currentTimeMillis() - t0));
        if (full && wh[1] >= 16) return stabFrom(g, n, step, sp, wh[0], wh[1]);
        return stabTableOld(ctx, u, aMs, bMs, sp, srcW, srcH);
    }

    static Object[] stabFrom(int[][] g, int n, double step, double sp, int w, int h) {
        float[] cx = new float[n], cy = new float[n];
        for (int i = 1; i < n; i++) {
            float[] s = blockShiftF(g[i - 1], g[i], w, h, 6);
            cx[i] = cx[i - 1] + s[0]; cy[i] = cy[i - 1] + s[1];
        }
        int win = Math.max(1, (int) Math.round(1000.0 / step / 2));
        long[] t = new long[n];
        float[] dx = new float[n], dy = new float[n];
        float lim = STAB_ZOOM - 1f;
        for (int i = 0; i < n; i++) {
            float sx = 0, sy = 0;
            int c = 0;
            for (int k = Math.max(0, i - win); k <= Math.min(n - 1, i + win); k++) { sx += cx[k]; sy += cy[k]; c++; }
            sx /= c; sy /= c;
            float ox = (sx - cx[i]) / w * 2f, oy = -((sy - cy[i]) / h * 2f);
            dx[i] = Math.max(-lim, Math.min(lim, ox)); dy[i] = Math.max(-lim, Math.min(lim, oy));
            t[i] = Math.round(i * step * 1000.0 / sp);
        }
        return new Object[]{t, dx, dy};
    }

    static Object[] stabTableOld(Context ctx, Uri u, long aMs, long bMs, double sp, int srcW, int srcH) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, u);
            long span = bMs - aMs;
            if (span < 600) return null;
            int n = (int) Math.max(4, Math.min(60, span / 150));
            double step = span / (double) (n - 1);
            int w = 96, h = Math.max(16, (int) Math.round(96.0 * Math.max(1, srcH) / Math.max(1, srcW)));
            int[][] g = new int[n][];
            for (int i = 0; i < n; i++) {
                Bitmap b = r.getScaledFrameAtTime((long) ((aMs + i * step) * 1000), MediaMetadataRetriever.OPTION_CLOSEST, w, h);
                if (b == null) return null;
                if (b.getWidth() != w || b.getHeight() != h) { Bitmap c = Bitmap.createScaledBitmap(b, w, h, true); b.recycle(); b = c; }
                g[i] = grayOf(b);
                b.recycle();
            }
            float[] cx = new float[n], cy = new float[n];
            for (int i = 1; i < n; i++) {
                int[] s = blockShift(g[i - 1], g[i], w, h, 6);
                cx[i] = cx[i - 1] + s[0]; cy[i] = cy[i - 1] + s[1];
            }
            int win = Math.max(1, (int) Math.round(1000.0 / step / 2));   // 1초 안팎
            long[] t = new long[n];
            float[] dx = new float[n], dy = new float[n];
            float lim = STAB_ZOOM - 1f;
            for (int i = 0; i < n; i++) {
                float sx = 0, sy = 0;
                int c = 0;
                for (int k = Math.max(0, i - win); k <= Math.min(n - 1, i + win); k++) { sx += cx[k]; sy += cy[k]; c++; }
                sx /= c; sy /= c;
                float ox = (sx - cx[i]) / w * 2f, oy = -((sy - cy[i]) / h * 2f);   // 화면 좌표(위가 +)
                dx[i] = Math.max(-lim, Math.min(lim, ox)); dy[i] = Math.max(-lim, Math.min(lim, oy));
                t[i] = Math.round(i * step * 1000.0 / sp);
            }
            return new Object[]{t, dx, dy};
        } catch (Throwable e) {
            Log.w(TAG, "stab fail " + e);
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    // ───────── 사람 가운데 / 움직이는 영상 배경 지우기 ─────────
    static com.google.mlkit.vision.segmentation.Segmenter newSeg() {
        return com.google.mlkit.vision.segmentation.Segmentation.getClient(
                new com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions.Builder()
                        .setDetectorMode(com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build());
    }

    /** 사람 칸 한 장: {가운데x(0~1), 가운데y(0~1), 키(0~1), 넓이} 또는 null */
    static float[] personBox(com.google.mlkit.vision.segmentation.Segmenter seg, Bitmap small) throws Exception {
        com.google.mlkit.vision.segmentation.SegmentationMask mk = com.google.android.gms.tasks.Tasks.await(
                seg.process(com.google.mlkit.vision.common.InputImage.fromBitmap(small, 0)), 40, TimeUnit.SECONDS);
        int mw = mk.getWidth(), mh = mk.getHeight();
        ByteBuffer bb = mk.getBuffer();
        bb.rewind();
        double sx = 0, sy = 0;
        int cnt = 0, minY = mh, maxY = -1;
        for (int i = 0; i < mw * mh && bb.remaining() >= 4; i++) {
            if (bb.getFloat() > 0.5f) {
                int x = i % mw, y = i / mw;
                sx += x; sy += y; cnt++;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (cnt < mw * mh * 0.01) return null;
        return new float[]{(float) (sx / cnt / mw), (float) (sy / cnt / mh), (maxY - minY + 1) / (float) mh, cnt / (float) (mw * mh)};
    }

    /** 조각에서 장면 5장을 골라 사람 가운데·키 평균: {cx, cy, 키, 찾은 장수} 또는 null */
    static float[] personCenter(Context ctx, Uri u, long aMs, long bMs, int srcW, int srcH) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        com.google.mlkit.vision.segmentation.Segmenter seg = null;
        try {
            r.setDataSource(ctx, u);
            seg = newSeg();
            double k = Math.min(1.0, 480.0 / Math.max(1, Math.max(srcW, srcH)));
            int w = Math.max(2, (int) Math.round(srcW * k)), h = Math.max(2, (int) Math.round(srcH * k));
            double sx = 0, sy = 0, sh = 0;
            int ok = 0;
            for (int i = 0; i < 5; i++) {
                long t = (long) ((aMs + (bMs - aMs) * (i + 0.5) / 5.0) * 1000);
                Bitmap b = r.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST, w, h);
                if (b == null) continue;
                try {
                    float[] bx = personBox(seg, b);
                    if (bx != null) { sx += bx[0]; sy += bx[1]; sh += bx[2]; ok++; }
                } finally { b.recycle(); }
            }
            if (ok < 2) return null;
            return new float[]{(float) (sx / ok), (float) (sy / ok), (float) (sh / ok), ok};
        } catch (Throwable e) {
            Log.w(TAG, "personCenter fail " + e);
            return null;
        } finally {
            if (seg != null) try { seg.close(); } catch (Exception ignored) { }
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /** 움직이는 영상 배경 지우기: 원본 aMs~bMs 에서 n 장을 뽑아 사람만 남기고(blur/dark) jpg 로 저장. 긴 쪽 720. */
    static List<File> bgFrames(Context ctx, Uri u, long aMs, long bMs, int n, int srcW, int srcH, File dir, String tag, String mode) throws Exception {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        List<File> out = new ArrayList<>();
        try {
            r.setDataSource(ctx, u);
            double k = Math.min(1.0, 720.0 / Math.max(1, Math.max(srcW, srcH)));
            int w = Math.max(2, (int) Math.round(srcW * k)), h = Math.max(2, (int) Math.round(srcH * k));
            double step = (bMs - aMs) / (double) n;
            for (int i = 0; i < n; i++) {
                long tUs = (long) ((aMs + (i + 0.5) * step) * 1000);
                Bitmap bm = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, w, h);
                if (bm == null) bm = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h);
                if (bm == null) throw new Exception("frame null");
                Bitmap res = PkExtra.keepPerson(bm, mode);
                bm.recycle();
                File f = new File(dir, "pickycut_rev_bg" + tag + "_" + i + ".jpg");
                try (OutputStream os = new FileOutputStream(f)) { res.compress(Bitmap.CompressFormat.JPEG, 90, os); }
                res.recycle();
                out.add(f);
            }
            return out;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }
}
