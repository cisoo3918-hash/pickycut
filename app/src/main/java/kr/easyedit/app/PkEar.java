package kr.easyedit.app;

import android.content.Context;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.TreeSet;

/** v2.5 귀: 그림을 차례대로 한 번만 풀어 96 폭 밝기(Y)로 뽑는다.
 *  옛 길(MediaMetadataRetriever OPTION_CLOSEST)은 2초 기준점 HEVC 에서 한 장에 1.26초·값도 PC 와 40배 어긋남(12-11 잼). */
final class PkEar {
    static final String TAG = "pickycut";
    static final long STEP = 66;

    /** 원하는 시각(ms)마다 가장 가까운 그림의 96 폭 밝기. 실패하면 null. */
    static HashMap<Long, int[]> grab(Context ctx, Uri u, List<Long> wantMs) {
        TreeSet<Long> want = new TreeSet<>(wantMs);
        if (want.isEmpty()) return new HashMap<>();
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        HashMap<Long, int[]> best = new HashMap<>();
        HashMap<Long, Long> bestDist = new HashMap<>();
        try {
            ex.setDataSource(ctx, u, null);
            int tr = -1;
            MediaFormat f = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat g = ex.getTrackFormat(i);
                String m = g.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) { tr = i; f = g; break; }
            }
            if (tr < 0) return null;
            int rot = 0;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(ctx, u);
                String s = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                if (s != null) rot = Integer.parseInt(s.trim());
            } catch (Exception ignored) {
            } finally { try { r.release(); } catch (Exception ignored) { } }
            ex.selectTrack(tr);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            dec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            dec.configure(f, null, null, 0);
            dec.start();
            long first = want.first();
            ex.seekTo(first * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            boolean inEnd = false;
            byte[] row = null;
            long guard = System.currentTimeMillis() + 60_000;
            while (System.currentTimeMillis() < guard) {
                if (!inEnd) {
                    int ii = dec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(ii);
                        int n = ex.readSampleData(ib, 0);
                        if (n < 0) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEnd = true; }
                        else { dec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                    }
                }
                int oi = dec.dequeueOutputBuffer(bi, 5000);
                if (oi < 0) continue;
                boolean end = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                long pMs = bi.presentationTimeUs / 1000;
                boolean need = false;
                Long lo = want.ceiling(pMs - 50);
                if (lo != null && lo <= pMs + 50) need = true;
                if (need && bi.size > 0) {
                    Image img = dec.getOutputImage(oi);
                    if (img == null) { dec.releaseOutputBuffer(oi, false); return null; }
                    int[] g = small(img, rot);
                    img.close();
                    for (Long t : want.subSet(pMs - 50, true, pMs + 50, true)) {
                        long d = Math.abs(t - pMs);
                        Long bd = bestDist.get(t);
                        if (bd == null || d < bd) { bestDist.put(t, d); best.put(t, g); }
                    }
                }
                dec.releaseOutputBuffer(oi, false);
                if (end) break;
                // 다 지난 시각 치우기, 다음 시각이 3초 넘게 멀면 건너뛰기
                while (!want.isEmpty() && want.first() < pMs - 50) want.pollFirst();
                if (want.isEmpty()) break;
                long nx = want.first();
                if (nx > pMs + 3000 && !inEnd) {
                    dec.flush();
                    ex.seekTo(nx * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                }
            }
            return best;
        } catch (Throwable e) {
            Log.w(TAG, "ear grab fail", e);
            return null;
        } finally {
            if (dec != null) { try { dec.stop(); } catch (Exception ignored) { } try { dec.release(); } catch (Exception ignored) { } }
            ex.release();
        }
    }

    /** Y 판을 화면 방향 기준 96 폭으로 칸 평균. 칸 순서는 돌림과 상관없이 같은 영상 안에서 늘 같다. */
    static int[] small(Image img, int rot) {
        Rect c = img.getCropRect();
        int w = c.width(), h = c.height();
        boolean turn = rot == 90 || rot == 270;
        int dw = turn ? h : w, dh = turn ? w : h;
        int oh = Math.max(8, 96 * dh / Math.max(1, dw));
        int gx = turn ? oh : 96, gy = turn ? 96 : oh;
        Image.Plane p = img.getPlanes()[0];
        ByteBuffer b = p.getBuffer();
        int rs = p.getRowStride(), ps = p.getPixelStride();
        byte[] all = new byte[b.remaining()];
        b.get(all);
        int off = ps == 2 ? 1 : 0;   // 10비트면 위 바이트
        long[] sum = new long[gx * gy];
        int[] cnt = new int[gx * gy];
        int sy = Math.max(1, h / (gy * 4)), sx = Math.max(1, w / (gx * 4));   // 칸마다 4x4 남짓만 짚음
        for (int y = 0; y < h; y += sy) {
            int cy = Math.min(gy - 1, y * gy / h);
            int base = (c.top + y) * rs;
            for (int x = 0; x < w; x += sx) {
                int idx = base + (c.left + x) * ps + off;
                if (idx >= all.length) break;
                int cx = Math.min(gx - 1, x * gx / w);
                sum[cy * gx + cx] += all[idx] & 255;
                cnt[cy * gx + cx]++;
            }
        }
        int[] g = new int[gx * gy];
        for (int i = 0; i < g.length; i++) g[i] = cnt[i] == 0 ? 0 : (int) (sum[i] / cnt[i]);
        return g;
    }

    // ───────── v2.5 점 따라가기·흔들림용: 화면 방향 그대로, 폭 W 밝기 ─────────
    interface Sink { void on(long tMs, int[] g, int W, int H); }

    /** Y 판을 화면 방향(돌림 반영) 폭 W 로 칸 평균. 반환 길이 W*H, H 는 화면 비율대로. */
    static int[] smallD(Image img, int rot, int W, int[] outH) {
        Rect c = img.getCropRect();
        int w = c.width(), h = c.height();
        boolean turn = rot == 90 || rot == 270;
        int dw = turn ? h : w, dh = turn ? w : h;
        int H = Math.max(8, W * dh / Math.max(1, dw));
        int gx = turn ? H : W, gy = turn ? W : H;   // 날 판 기준 칸 수
        Image.Plane p = img.getPlanes()[0];
        ByteBuffer b = p.getBuffer();
        int rs = p.getRowStride(), ps = p.getPixelStride();
        byte[] all = new byte[b.remaining()];
        b.get(all);
        int off = ps == 2 ? 1 : 0;
        long[] sum = new long[gx * gy];
        int[] cnt = new int[gx * gy];
        // 칸마다 6x6 남짓 짚는다(3x3 이면 잔무늬 영상에서 흔들림 값이 PC 의 두 배로 어긋남, 12-11 잼)
        int sy = Math.max(1, h / (gy * 6)), sx = Math.max(1, w / (gx * 6));
        int nxs = (w + sx - 1) / sx;
        int[] cxOf = new int[nxs], pxOf = new int[nxs];
        for (int i = 0; i < nxs; i++) { int x = i * sx; cxOf[i] = Math.min(gx - 1, x * gx / w); pxOf[i] = (c.left + x) * ps + off; }
        for (int y = 0; y < h; y += sy) {
            int row = Math.min(gy - 1, y * gy / h) * gx;
            int base = (c.top + y) * rs;
            for (int i = 0; i < nxs; i++) {
                int idx = base + pxOf[i];
                if (idx >= all.length) break;
                sum[row + cxOf[i]] += all[idx] & 255;
                cnt[row + cxOf[i]]++;
            }
        }
        int[] g = new int[W * H];
        for (int Y = 0; Y < H; Y++) for (int X = 0; X < W; X++) {
            int x, y;   // 화면 (X,Y) 가 날 판 어느 칸인가 (돌림은 시계 방향)
            if (rot == 90) { x = Y; y = gy - 1 - X; }
            else if (rot == 270) { x = gx - 1 - Y; y = X; }
            else if (rot == 180) { x = gx - 1 - X; y = gy - 1 - Y; }
            else { x = X; y = Y; }
            int k = y * gx + x;
            g[Y * W + X] = cnt[k] == 0 ? 0 : (int) (sum[k] / cnt[k]);
        }
        if (outH != null) outH[0] = H;
        return g;
    }

    /** 원하는 시각(ms, 오름차순)마다 ±50ms 안 그림을 차례로 sink 에 준다(저장 안 함). 끝까지 갔으면 true. */
    static boolean each(Context ctx, Uri u, List<Long> wantMs, int W, Sink sink, long guardMs) {
        TreeSet<Long> want = new TreeSet<>(wantMs);
        if (want.isEmpty()) return true;
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        try {
            ex.setDataSource(ctx, u, null);
            int tr = -1;
            MediaFormat f = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat g = ex.getTrackFormat(i);
                String m = g.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) { tr = i; f = g; break; }
            }
            if (tr < 0) return false;
            int rot = 0;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(ctx, u);
                String s = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                if (s != null) rot = Integer.parseInt(s.trim());
            } catch (Exception ignored) {
            } finally { try { r.release(); } catch (Exception ignored) { } }
            ex.selectTrack(tr);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            dec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            dec.configure(f, null, null, 0);
            dec.start();
            ex.seekTo(want.first() * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            boolean inEnd = false;
            int[] oh = new int[1];
            int[] last = null;
            long lastMs = 0, prevOut = -1;
            long guard = System.currentTimeMillis() + guardMs;
            while (System.currentTimeMillis() < guard) {
                if (!inEnd) {
                    int ii = dec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(ii);
                        int n = ex.readSampleData(ib, 0);
                        if (n < 0) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEnd = true; }
                        else { dec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                    }
                }
                int oi = dec.dequeueOutputBuffer(bi, 5000);
                if (oi < 0) continue;
                boolean end = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                long pMs = bi.presentationTimeUs / 1000;
                if (bi.size > 0) while (!want.isEmpty() && want.first() < pMs - 150) want.pollFirst();   // 그림 빠진 틈(3.97→4.10초)은 다음 그림이 채움   // 놓친 시각(끝 알림 칸의 시각은 믿지 않음)
                // 가장 가까운 그림을 쓴다: 이 그림 뒤 반 칸(다음 그림과의 가운데)까지의 시각만 이 그림 몫
                long half = prevOut < 0 || pMs <= prevOut ? 17 : Math.max(5, Math.min(50, (pMs - prevOut) / 2));
                if (bi.size > 0) prevOut = pMs;
                if (!want.isEmpty() && want.first() <= pMs + half && bi.size > 0) {
                    Image img = dec.getOutputImage(oi);
                    if (img == null) { dec.releaseOutputBuffer(oi, false); return false; }
                    int[] g = smallD(img, rot, W, oh);
                    img.close();
                    while (!want.isEmpty() && want.first() <= pMs + half) sink.on(want.pollFirst(), g, W, oh[0]);
                    last = g; lastMs = pMs;
                } else if (inEnd && bi.size > 0 && !want.isEmpty() && want.first() - pMs <= 300) {
                    Image img = dec.getOutputImage(oi);   // 끝 무렵 그림은 들고 있다가 영상이 끝나면 남은 시각에 쓴다
                    if (img != null) { last = smallD(img, rot, W, oh); lastMs = pMs; img.close(); }
                }
                dec.releaseOutputBuffer(oi, false);
                if (end) {   // 영상 끝: 마지막 그림에서 300ms 안 남은 시각은 그 그림으로
                    while (last != null && !want.isEmpty() && want.first() <= lastMs + 300) sink.on(want.pollFirst(), last, W, oh[0]);
                    return want.isEmpty();
                }
                if (want.isEmpty()) return true;
                long nx = want.first();
                if (nx > pMs + 3000 && !inEnd) { dec.flush(); ex.seekTo(nx * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC); }
            }
            return want.isEmpty();
        } catch (Throwable e) {
            Log.w(TAG, "each fail", e);
            return false;
        } finally {
            if (dec != null) { try { dec.stop(); } catch (Exception ignored) { } try { dec.release(); } catch (Exception ignored) { } }
            ex.release();
        }
    }

    static double diff(int[] a, int[] b) {
        if (a == null || b == null || a.length != b.length) return -1;
        long s = 0;
        for (int i = 0; i < a.length; i++) s += Math.abs(a[i] - b[i]);
        return (double) s / a.length;
    }

    static List<Long> globalTimes(long aMs, long bMs) {
        List<Long> t = new ArrayList<>();
        for (int i = 0; i < 24; i++) t.add(aMs + (long) ((bMs - aMs - STEP) * (i + 0.5) / 24));
        return t;
    }

    static List<Long> localTimes(long aMs, long bMs, long tMs) {
        List<Long> t = new ArrayList<>();
        for (long x = Math.max(aMs, tMs - 400); x + STEP <= Math.min(bMs, tMs + 400); x += STEP) t.add(x);
        return t;
    }

    /** 모든 후보·전체 쌍 시각 모아 한 번에 풀 목록 */
    static List<Long> allTimes(long aMs, long bMs, List<Long> cands) {
        List<Long> w = new ArrayList<>();
        for (long t : globalTimes(aMs, bMs)) { w.add(t); w.add(t + STEP); }
        for (long c : cands) for (long t : localTimes(aMs, bMs, c)) { w.add(t); w.add(t + STEP); }
        return w;
    }

    /** {med, p75} 영상 보통 변화 */
    static double[] globalStats(HashMap<Long, int[]> fr, long aMs, long bMs) {
        List<Double> g = new ArrayList<>();
        for (long t : globalTimes(aMs, bMs)) { double d = diff(fr.get(t), fr.get(t + STEP)); if (d >= 0) g.add(d); }
        if (g.size() < 5) return null;
        Collections.sort(g);
        return new double[]{g.get(g.size() / 2), g.get(g.size() * 3 / 4)};
    }

    /** {움직임비, 합격 1/0, local 최대}. 기준(12-11 PC 21편 맞춤): 비 = 최대/(중앙+0.3), 0.8~15, 최대 ≥ 0.85×p75 */
    static double[] judge(HashMap<Long, int[]> fr, double[] gs, long aMs, long bMs, long tMs) {
        double mx = -1;
        for (long t : localTimes(aMs, bMs, tMs)) mx = Math.max(mx, diff(fr.get(t), fr.get(t + STEP)));
        if (mx < 0 || gs == null) return new double[]{99, 0, mx};
        double r = mx / (gs[0] + 0.3);
        boolean ok = r >= 0.8 && r <= 15 && mx >= 0.85 * gs[1];
        return new double[]{r, ok ? 1 : 0, mx};
    }
}
