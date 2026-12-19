package local.maple.monitor;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import dalvik.system.InMemoryDexClassLoader;

import java.io.File;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 限定在应用自己的加载器、线程和公开类信息内，检查过程中不初始化外部类。 */
final class RuntimeView {
    private static final String BRIDGE = "de.robv.android.xposed.XposedBridge";
    private static final String[] BRIDGES = {
        BRIDGE, "org.lsposed.lspd.core.Startup",
        "org.lsposed.lspd.nativebridge.NativeAPI", "io.github.lsposed.lspd.core.Startup"
    };
    private static final String[] LSPOSED_TYPES = {
        BRIDGE, "de.robv.android.xposed.XposedHelpers", "de.robv.android.xposed.IXposedHookLoadPackage",
        "de.robv.android.xposed.IXposedHookZygoteInit", "org.lsposed.lspd.core.Startup",
        "org.lsposed.lspd.nativebridge.NativeAPI", "org.lsposed.lspd.service.ILSPosedService",
        "org.lsposed.lspd.service.ILSPApplicationService", "org.lsposed.hiddenapibypass.HiddenApiBypass",
        "io.github.lsposed.lsplant.LSPHooker", "org.matrix.vector.impl.core.VectorStartup",
        "org.matrix.vector.nativebridge.NativeAPI", "org.matrix.vector.service.VectorService", "android.app.XposedBase"
    };
    private static final String[] FRAMEWORK_TYPES = {
        BRIDGE, "de.robv.android.xposed.XposedHelpers", "org.lsposed.lspd.core.Startup",
        "org.lsposed.lspd.nativebridge.NativeAPI", "io.github.libxposed.api.XposedInterface",
        "org.matrix.vector.impl.core.VectorStartup", "org.matrix.vector.nativebridge.NativeAPI",
        "com.swift.sandhook.SandHook"
    };
    private final Context app;
    private final ClassLoader loader;
    private Map<Thread, StackTraceElement[]> stacks;

    RuntimeView(Context app) {
        this.app = app;
        loader = app.getClassLoader();
    }

    Engine.Reading sample(int n) throws ReflectiveOperationException {
        switch (n) {
            case 58: case 71: return stack(n);
            case 59: case 62: case 81: return chain(n);
            case 60: case 69: case 80: return classes(n);
            case 67: return methodFlag(Throwable.class, "getStackTrace");
            case 70:
                Class<?> bridge = visibleClass(BRIDGE);
                return bridge == null ? Engine.Reading.of(false, "bridge=absent") : RuntimeChecks.bridgeMembers(bridge);
            case 73: case 84: return allStacks(n);
            case 77: return methodFlag(RuntimeView.class, "sample", int.class);
            case 78: return frameworkMethods();
            case 79: return RuntimeChecks.owners(loader);
            case 72: case 82: return handler(n);
            case 88: return methodIdentity();
            default: throw new IllegalArgumentException("Missing runtime observation " + n);
        }
    }

    private static Engine.Reading methodFlag(Class<?> owner, String name, Class<?>... args) throws NoSuchMethodException {
        boolean flagged = RuntimeChecks.nativeFlag(owner, name, args);
        return Engine.Reading.of(flagged, "native=" + flagged);
    }

    private static Engine.Reading frameworkMethods() {
        RuntimeChecks checks = new RuntimeChecks();
        checks.method(File.class, "exists");
        checks.method(File.class, "getAbsolutePath");
        checks.method(File.class, "canRead");
        checks.method(String.class, "startsWith", String.class);
        checks.method(String.class, "contains", CharSequence.class);
        checks.method(ArrayList.class, "size");
        checks.method(ContextWrapper.class, "getPackageManager");
        checks.method(ContextWrapper.class, "getPackageName");
        checks.method(Application.class, "onCreate");
        checks.method(Instrumentation.class, "callApplicationOnCreate", Application.class);
        checks.method(ContextWrapper.class, "attachBaseContext", Context.class);
        checks.method(Activity.class, "onCreate", Bundle.class);
        checks.method(ClassLoader.class, "loadClass", String.class);
        checks.method(Runtime.class, "exec", String[].class);
        checks.method(ProcessBuilder.class, "start");
        return checks.result();
    }

    private Engine.Reading chain(int number) {
        boolean memory = false, suspicious = false;
        Set<ClassLoader> seen = new HashSet<>();
        ClassLoader current = loader;
        if (current == null) return Engine.Reading.missing("NO_LOADER");
        while (current != null && seen.add(current)) {
            memory |= current instanceof InMemoryDexClassLoader;
            suspicious |= ProcessView.framework(current.getClass().getName());
            current = current.getParent();
        }
        if (number == 81) {
            for (Thread thread : threadStacks().keySet()) {
                ClassLoader other = thread.getContextClassLoader();
                if (other == null || !seen.add(other)) continue;
                memory |= other instanceof InMemoryDexClassLoader;
                suspicious |= ProcessView.framework(other.getClass().getName());
            }
            suspicious |= memory;
        }
        return Engine.Reading.of(number == 62 ? memory : suspicious,
                "loaders=" + seen.size() + ", inMemory=" + memory + ", marker=" + suspicious);
    }

    private Class<?> visibleClass(String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException absent) {
            // 类型不可见是有效的阴性观察；链接失败由采样器标为受限。
            return null;
        }
    }

    private boolean ownClass(Class<?> type) {
        ProtectionDomain domain = type.getProtectionDomain();
        CodeSource source = domain == null ? null : domain.getCodeSource();
        if (source == null || source.getLocation() == null) return false;
        ApplicationInfo info = app.getApplicationInfo();
        return RuntimeChecks.ownCode(source.getLocation().getPath(), info.sourceDir, info.splitSourceDirs);
    }

    private Engine.Reading classes(int number) {
        String[] names = number == 60 ? BRIDGES : number == 69 ? LSPOSED_TYPES : FRAMEWORK_TYPES;
        int hits = 0;
        for (String name : names) {
            Class<?> type = visibleClass(name);
            if (type != null && (number == 60 || !ownClass(type))) hits++;
        }
        return Engine.Reading.of(hits > 0, "visible=" + hits + "/" + names.length);
    }

    private static int count(StackTraceElement[] stack, int number) {
        int hits = 0;
        for (StackTraceElement frame : stack) {
            if (RuntimeChecks.frameMarker(frame.getClassName(), number)) hits++;
        }
        return hits;
    }

    private static Engine.Reading stack(int number) {
        StackTraceElement[] frames = new Throwable().getStackTrace();
        if (frames.length == 0) return Engine.Reading.missing("EMPTY");
        int hits = count(frames, number);
        return Engine.Reading.of(hits > 0, "frames=" + frames.length + ", matches=" + hits);
    }

    private Map<Thread, StackTraceElement[]> threadStacks() {
        if (stacks == null) stacks = Thread.getAllStackTraces();
        return stacks;
    }

    private Engine.Reading allStacks(int number) {
        int hits = 0, checked = 0;
        for (StackTraceElement[] stack : threadStacks().values()) {
            hits += count(stack, number);
            checked += stack.length;
        }
        if (checked == 0) return Engine.Reading.missing("EMPTY");
        return Engine.Reading.of(hits > 0, "frames=" + checked + ", matches=" + hits);
    }

    @SuppressWarnings("deprecation")
    private static Engine.Reading methodIdentity() {
        MethodIdentity checks = new MethodIdentity();
        Class<?> resolver = android.content.ContentResolver.class;
        Class<?> secure = android.provider.Settings.Secure.class;
        Class<?> network = android.net.NetworkInfo.class;
        checks.check(secure, "getInt", int.class, true, resolver, String.class, int.class);
        checks.check(secure, "getString", String.class, true, resolver, String.class);
        checks.check(android.net.wifi.WifiInfo.class, "getSSID", String.class, false);
        checks.check(android.provider.Settings.Global.class, "getInt", int.class, true, resolver, String.class, int.class);
        checks.check(network, "isConnected", boolean.class, false);
        checks.check(network, "isConnectedOrConnecting", boolean.class, false);
        checks.check(network, "getType", int.class, false);
        checks.check(android.net.NetworkCapabilities.class, "hasTransport", boolean.class, false, int.class);
        return checks.result();
    }

    private static Engine.Reading handler(int number) {
        Thread.UncaughtExceptionHandler h = Thread.getDefaultUncaughtExceptionHandler();
        if (h == null) return Engine.Reading.missing("NO_HANDLER");
        String name = h.getClass().getName();
        boolean marker = number == 72 ? RuntimeChecks.callbackMarker(name) : RuntimeChecks.frameMarker(name, number);
        return Engine.Reading.of(marker, "marker=" + marker);
    }
}
