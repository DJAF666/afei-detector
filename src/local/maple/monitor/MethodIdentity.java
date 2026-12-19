package local.maple.monitor;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

/** 只核对公开接口声明，不执行被检查的方法，不读取设置、网络状态或 Wi-Fi 信息。 */
final class MethodIdentity {
    private static final int NAME = 1, TYPE = 2, STATIC = 4;
    private int total, consistent, mismatches;
    private final StringBuilder details = new StringBuilder();

    void check(Class<?> owner, String name, Class<?> result, boolean isStatic, Class<?>... parameters) {
        total++;
        try {
            Method declared = owner.getDeclaredMethod(name, parameters);
            Method resolved = owner.getMethod(name, parameters);
            if (declared.getDeclaringClass() != owner || resolved.getDeclaringClass() != owner) return;
            int first = mask(declared, name, result, isStatic, parameters);
            int second = mask(resolved, name, result, isStatic, parameters);
            if (first != second) return;
            consistent++;
            if (first == 0) return;
            mismatches++;
            if (details.length() > 0) details.append(',');
            details.append(owner.getSimpleName()).append('.').append(name).append(':').append(first);
        } catch (NoSuchMethodException | SecurityException | LinkageError unavailable) {
            // 解析失败不能作为类型或静态性变化的证据，也不能据此报正常。
        }
    }

    private static int mask(Method method, String name, Class<?> result, boolean isStatic, Class<?>[] args) {
        int flags = method.getName().equals(name) ? 0 : NAME;
        if (method.getReturnType() != result || !Arrays.equals(method.getParameterTypes(), args)) flags |= TYPE;
        if (Modifier.isStatic(method.getModifiers()) != isStatic) flags |= STATIC;
        return flags;
    }

    Engine.Reading result() {
        if (mismatches == 0 && (total == 0 || consistent != total)) return Engine.Reading.missing("PARTIAL");
        String facts = details.toString();
        return Engine.Reading.of(mismatches > 0, "resolved=" + consistent + "/" + total + ", mismatches="
                + mismatches + (mismatches == 0 ? "" : ", " + facts), facts);
    }
}
