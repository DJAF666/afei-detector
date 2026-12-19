package local.maple.monitor;

import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Locale;

/** 只读类型和成员声明，绝不调用被检查的方法或读取静态字段值。 */
final class RuntimeChecks {
    private static final String[] CORE_TYPES = {
        "java.io.File", "java.lang.String", "java.lang.ClassLoader", "java.lang.Runtime",
        "android.app.Application", "android.content.ContextWrapper", "android.os.SystemClock", "android.os.Process"
    };
    private static final String[] STACK_PREFIXES = {
        "de.robv.android.xposed.", "org.lsposed.", "io.github.lsposed.",
        "io.github.libxposed.", "org.matrix.vector.", "com.swift.sandhook."
    };
    private static final String[] STACK_MARKERS = {
        "lsplant", "handleloadpackage", "xposedbridge", "xposed", "lsposed", "lspd", "edxposed",
        "xc_methodhook", "de.robv.android.xposed"
    };
    private int total, resolved, hits;

    static boolean nativeFlag(Class<?> owner, String name, Class<?>... args) throws NoSuchMethodException {
        return Modifier.isNative(owner.getDeclaredMethod(name, args).getModifiers());
    }

    void method(Class<?> owner, String name, Class<?>... args) {
        total++;
        try {
            if (nativeFlag(owner, name, args)) hits++;
            resolved++;
        } catch (NoSuchMethodException | SecurityException | LinkageError unavailable) {
            // 未解析的方法留在分母里，避免把部分可见当作全部正常。
        }
    }

    static Engine.Reading owners(ClassLoader loader) {
        RuntimeChecks checks = new RuntimeChecks();
        ClassLoader boot = String.class.getClassLoader();
        for (String name : CORE_TYPES) {
            checks.total++;
            try {
                Class<?> type = Class.forName(name, false, loader);
                if (type.getClassLoader() != boot) checks.hits++;
                checks.resolved++;
            } catch (ClassNotFoundException | SecurityException | LinkageError unavailable) {
                // 类不可见与归属不符是不同的结果。
            }
        }
        return checks.result();
    }

    Engine.Reading result() {
        // 原版先取明确命中；无命中时，至少解析 60% 才能给出阴性读数。
        if (hits == 0 && (total == 0 || resolved * 5 < total * 3)) return Engine.Reading.missing("PARTIAL");
        return Engine.Reading.of(hits > 0, "resolved=" + resolved + "/" + total + ", matches=" + hits);
    }

    static Engine.Reading bridgeMembers(Class<?> bridge) {
        int matches = 0;
        for (String name : new String[]{"disableHooks", "sHookedMethodCallbacks"}) {
            try {
                bridge.getDeclaredField(name);
                matches++;
            } catch (NoSuchFieldException absent) {
                // 不同实现未必声明所有成员；仍需检查其余声明。
            }
        }
        try {
            bridge.getDeclaredMethod("getXposedVersion");
            matches++;
        } catch (NoSuchMethodException absent) {
            // 版本方法缺失不影响已经读到的字段证据。
        }
        return Engine.Reading.of(matches > 0, "members=" + matches + "/3");
    }

    static Engine.Reading proxies(Object application, Object loader, Object packageManager) {
        int missing = 0, proxies = 0;
        for (Object item : new Object[]{application, loader, packageManager}) {
            if (item == null) missing++;
            else if (Proxy.isProxyClass(item.getClass())) proxies++;
        }
        if (proxies == 0 && missing > 0) return Engine.Reading.missing("PARTIAL");
        return Engine.Reading.of(proxies > 0, "proxies=" + proxies + ", missing=" + missing);
    }

    static boolean ownCode(String location, String base, String[] splits) {
        if (location == null) return false;
        if (base != null && !base.isEmpty() && location.startsWith(base)) return true;
        if (splits == null) return false;
        for (String path : splits) {
            if (path != null && !path.isEmpty() && location.startsWith(path)) return true;
        }
        return false;
    }

    static boolean frameMarker(String name, int rule) {
        if (rule == 58) {
            String lower = name.toLowerCase(Locale.ROOT);
            for (String marker : STACK_MARKERS) if (lower.contains(marker)) return true;
            return false;
        }
        if (name.startsWith("org.lsposed.hiddenapibypass.")) return false;
        boolean strict = rule == 84 || rule == 82;
        for (String prefix : STACK_PREFIXES) {
            if (name.regionMatches(!strict, 0, prefix, 0, prefix.length())) return true;
        }
        return name.startsWith("Vector_") || name.startsWith("LSPHooker_") || name.startsWith("LLSPHooker_");
    }

    static boolean callbackMarker(String typeName) {
        String name = typeName.toLowerCase(Locale.ROOT);
        return name.contains("xposed") || name.contains("lsposed") || name.contains("lspd") || name.contains("edxp");
    }
}
