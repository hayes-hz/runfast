package com.runfast.app;

import android.nfc.Tag;
import android.os.Bundle;
import android.util.Log;

import java.lang.reflect.Constructor;

/**
 * 合成 Tag 对象。
 *
 * 背景：Android 的 Tag 类构造函数是 @hide 的，正常途径拿不到实例。
 * 物理碰卡时由 NFC 控制器创建，这里用反射走同一个构造函数。
 *
 * Android 9 之后有 hidden API 限制，反射可能被拦；
 * 失败时返回 null，由上层自行降级。
 */
public final class SyntheticTag {

    private static final String TAG = "SyntheticTag";

    private SyntheticTag() { }

    /**
     * 按给定的 UID 造一个 Tag。
     * 参数顺序按构造函数实际签名动态填充，不写死。
     */
    public static Object build(byte[] uid) {
        if (uid == null || uid.length == 0) return null;

        try {
            Class<?> cls = Class.forName("android.nfc.Tag");
            Constructor<?>[] ctors = cls.getDeclaredConstructors();

            for (Constructor<?> ctor : ctors) {
                Object instance = tryConstruct(ctor, uid);
                if (instance instanceof Tag) {
                    Log.i(TAG, "synthetic tag created");
                    return instance;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "build failed: " + e.getMessage());
        }
        return null;
    }

    private static Object tryConstruct(Constructor<?> ctor, byte[] uid) {
        try {
            ctor.setAccessible(true);
            Class<?>[] types = ctor.getParameterTypes();
            Object[] args = new Object[types.length];

            for (int i = 0; i < types.length; i++) {
                args[i] = defaultValue(types[i], uid, i);
            }
            return ctor.newInstance(args);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 按参数类型填默认值；byte[] 位置填 UID */
    private static Object defaultValue(Class<?> type, byte[] uid, int index) {
        if (type == byte[].class) {
            return uid;
        }
        if (type == int[].class) {
            // 技术列表：NFC_A(1) + NDEF(6)
            return new int[]{1, 6};
        }
        if (type == Bundle[].class) {
            // 每种技术对应一个 Bundle
            return new Bundle[]{new Bundle(), new Bundle()};
        }
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == boolean.class) return false;
        return null;
    }

    /** 把 16 进制串转成字节数组 */
    public static byte[] hexToBytes(String hex) {
        if (hex == null || hex.isEmpty()) return new byte[0];
        int n = hex.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
