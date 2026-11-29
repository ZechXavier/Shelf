package dev.roy.applibrary.lsp;

public final class HostClassLookup {
    private HostClassLookup() {}

    public static Class<?> load(String name, boolean initialize, ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(name, initialize, loader);
    }
}
