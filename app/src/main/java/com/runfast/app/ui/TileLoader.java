package com.runfast.app.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.LruCache;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 地图瓦片加载器。
 *
 * 职责：
 *   - 按 z/x/y 拼出瓦片地址
 *   - 内存缓存（LRU）
 *   - 后台下载，完成后通知界面重绘
 *
 * 设计取舍：
 *   - 只做内存缓存，不做磁盘缓存 —— 单次跑步看的地图范围有限，
 *     内存够用；磁盘缓存要考虑失效和清理，不值得。
 *   - 下载串行化（单线程池）—— 并发太高反而被限流。
 */
public final class TileLoader {

    private static final String TAG = "TileLoader";

    /** 瓦片边长（像素），主流地图服务都是 256 */
    public static final int TILE_SIZE = 256;

    /** 最多缓存多少张 */
    private static final int CACHE_TILES = 48;

    /** 瓦片地址模板，{x}{y}{z} 会被替换 */
    /** 卫星影像：Esri 优先 */
    private static final String[] URL_TEMPLATES_SAT = {
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}",
            "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}",
            "https://webst01.is.autonavi.com/appmaptile?style=6&x={x}&y={y}&z={z}",
    };

    private static final String[] URL_TEMPLATES = {
            "https://webrd01.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
            "https://webrd02.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
            "https://tile.openstreetmap.org/{z}/{x}/{y}.png",
    };

    /** 瓦片到位后的通知 */
    public interface Listener {
        void onTileReady();
    }

    private static final long DISK_LIMIT = 60L * 1024 * 1024;   // 磁盘缓存上限 60MB

    private final LruCache<String, Bitmap> cache;
    private java.io.File diskDir;
    private final ExecutorService pool = Executors.newFixedThreadPool(6);
    private final Set<String> loading = new HashSet<>();
    private final List<Listener> listeners = new ArrayList<>();

    public TileLoader() {
        this(null);
    }

    /** 传入 cacheDir 就启用磁盘缓存 */
    public TileLoader(java.io.File cacheDir) {
        if (cacheDir != null) {
            diskDir = new java.io.File(cacheDir, "tiles");
            if (!diskDir.exists()) diskDir.mkdirs();
        }
        cache = new LruCache<String, Bitmap>(CACHE_TILES) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return 1;
            }
        };
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    /** 缓存命中直接返回，未命中返回 null 并触发后台加载 */
    /** 只查内存缓存，不触发任何请求（缩放/拖动时用） */
    public Bitmap peek(boolean satellite, int z, int x, int y) {
        return cache.get((satellite ? "S" : "R") + z + "/" + x + "/" + y);
    }

    /** 带图层选择的取瓦片：satellite=true 取影像，false 取路网 */
    public Bitmap get(boolean satellite, int z, int x, int y) {
        String key = (satellite ? "S" : "R") + z + "/" + x + "/" + y;

        Bitmap hit = cache.get(key);
        if (hit != null) return hit;

        // 磁盘命中：直接解码，不占线程池
        Bitmap fromDisk = readDisk(key);
        if (fromDisk != null) {
            cache.put(key, fromDisk);
            return fromDisk;
        }

        request(satellite, z, x, y, key);
        return null;
    }

    public Bitmap get(int z, int x, int y) {
        String key = key(z, x, y);

        Bitmap hit = cache.get(key);
        if (hit != null) return hit;

        request(false, z, x, y, key);
        return null;
    }

    private void request(final boolean satellite, final int z, final int x, final int y, final String key) {
        synchronized (loading) {
            if (loading.contains(key)) return;
            loading.add(key);
        }

        pool.execute(() -> {
            Bitmap bmp = null;
            for (String tpl : (satellite ? URL_TEMPLATES_SAT : URL_TEMPLATES)) {
                bmp = download(tpl, z, x, y);
                if (bmp != null) break;
            }

            synchronized (loading) {
                loading.remove(key);
            }

            if (bmp != null) {
                cache.put(key, bmp);
                writeDisk(key, bmp);
                notifyReady();
            }
        });
    }

    private Bitmap download(String template, int z, int x, int y) {
        HttpURLConnection conn = null;
        try {
            String url = template
                    .replace("{x}", String.valueOf(x))
                    .replace("{y}", String.valueOf(y))
                    .replace("{z}", String.valueOf(z));

            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setUseCaches(true);
            conn.setRequestProperty("User-Agent", "Runfast/2.5");

            int code = conn.getResponseCode();
            if (code != 200) return null;

            InputStream in = conn.getInputStream();
            Bitmap bmp;
            try {
                bmp = BitmapFactory.decodeStream(in);
            } finally {
                try { in.close(); } catch (Throwable ignored) { }
            }
            return bmp;
        } catch (Throwable e) {
            Log.w(TAG, "tile " + z + "/" + x + "/" + y + " failed: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ==================== 磁盘缓存 ====================

    private java.io.File diskFile(String key) {
        if (diskDir == null) return null;
        // key 里的 / 换成 _ 做文件名；S/R 前缀天然区分图层
        String name = key.replace('/', '_') + ".t";
        return new java.io.File(diskDir, name);
    }

    private Bitmap readDisk(String key) {
        java.io.File f = diskFile(key);
        if (f == null || !f.exists()) return null;
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;   // 省一半内存
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            // 碰一下修改时间，LRU 淘汰时能保活
            f.setLastModified(System.currentTimeMillis());
            return bmp;
        } catch (Throwable e) {
            return null;
        }
    }

    private void writeDisk(String key, Bitmap bmp) {
        java.io.File f = diskFile(key);
        if (f == null) return;
        java.io.FileOutputStream out = null;
        try {
            out = new java.io.FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out);
        } catch (Throwable ignored) {
        } finally {
            if (out != null) {
                try { out.close(); } catch (Throwable ignored) { }
            }
        }
        trimDisk();
    }

    /** 超过上限就按修改时间删最旧的一半 */
    private void trimDisk() {
        if (diskDir == null) return;
        try {
            java.io.File[] files = diskDir.listFiles();
            if (files == null || files.length < 400) return;

            long total = 0;
            for (java.io.File f : files) total += f.length();
            if (total <= DISK_LIMIT) return;

            java.util.Arrays.sort(files, new java.util.Comparator<java.io.File>() {
                @Override public int compare(java.io.File a, java.io.File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            for (int i = 0; i < files.length / 2; i++) {
                files[i].delete();
            }
            Log.i(TAG, "trimDisk: removed " + (files.length / 2) + " tiles");
        } catch (Throwable ignored) { }
    }

    private void notifyReady() {
        for (Listener l : listeners) {
            try { l.onTileReady(); } catch (Throwable ignored) { }
        }
    }

    /** 清空缓存并停止后台任务 */
    /** 清空缓存（切换图层时用，不销毁线程池） */
    public void clear() {
        cache.evictAll();
        synchronized (loading) { loading.clear(); }
    }

    public void shutdown() {
        try { pool.shutdownNow(); } catch (Throwable ignored) { }
        cache.evictAll();
        synchronized (loading) { loading.clear(); }
    }

    private static String key(int z, int x, int y) {
        return z + "/" + x + "/" + y;
    }
}
