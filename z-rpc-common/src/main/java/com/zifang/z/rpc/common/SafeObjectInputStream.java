package com.zifang.z.rpc.common;

import java.io.IOException;
import java.io.InputStream;
import java.io.InvalidClassException;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.util.ArrayList;
import java.util.List;

/**
 * 带类白名单的 Java 原生反序列化流（Java 8 兼容，不依赖 JDK 9+ 的 ObjectInputFilter）。
 * <p>
 * 用于约束从网络 / 不可信字节流反序列化时允许出现的类，阻断常见 gadget 链
 * （第三方库类、Xalan TemplatesImpl 等不在白名单内的类直接拒绝）。
 * 白名单模式可通过系统属性 {@code z.rpc.deserialize.allow} 覆盖，
 * 分号分隔，支持 {@code prefix.**} 前缀通配与精确类名；
 * 默认 {@code com.zifang.**;java.**;javax.**}。
 */
public final class SafeObjectInputStream extends ObjectInputStream {

    public static final String ALLOW_PROPERTY = "z.rpc.deserialize.allow";
    public static final String DEFAULT_ALLOW = "com.zifang.**;java.**;javax.**";

    private final List<String> patterns;

    public SafeObjectInputStream(InputStream in) throws IOException {
        super(in);
        this.patterns = loadPatterns();
    }

    private static List<String> loadPatterns() {
        String raw = System.getProperty(ALLOW_PROPERTY, DEFAULT_ALLOW);
        List<String> result = new ArrayList<String>();
        for (String part : raw.split(";")) {
            String p = part.trim();
            if (!p.isEmpty()) {
                result.add(p);
            }
        }
        return result;
    }

    static boolean isAllowed(String className, List<String> patterns) {
        if (className == null || className.isEmpty()) {
            return false;
        }
        for (String p : patterns) {
            if (p.endsWith(".**")) {
                String prefix = p.substring(0, p.length() - 3);
                if (className.equals(prefix) || className.startsWith(prefix + ".")) {
                    return true;
                }
            } else if (className.equals(p)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String name) {
        String n = name;
        while (n.startsWith("[")) {
            n = n.substring(1);
        }
        if (n.length() > 2 && n.charAt(0) == 'L' && n.endsWith(";")) {
            n = n.substring(1, n.length() - 1);
        }
        return n;
    }

    private void check(String name) throws InvalidClassException {
        String normalized = normalize(name);
        if (isPrimitive(normalized)) {
            return;
        }
        if (!isAllowed(normalized, patterns)) {
            throw new InvalidClassException(name, "class not allowed for RPC Java deserialization");
        }
    }

    private static boolean isPrimitive(String n) {
        return "byte".equals(n) || "short".equals(n) || "int".equals(n) || "long".equals(n)
                || "float".equals(n) || "double".equals(n) || "boolean".equals(n) || "char".equals(n)
                || "void".equals(n);
    }

    @Override
    protected Class<?> resolveClass(ObjectStreamClass desc) throws IOException, ClassNotFoundException {
        check(desc.getName());
        return super.resolveClass(desc);
    }

    @Override
    protected Class<?> resolveProxyClass(String[] interfaces) throws IOException, ClassNotFoundException {
        for (String iface : interfaces) {
            check(iface);
        }
        return super.resolveProxyClass(interfaces);
    }
}
