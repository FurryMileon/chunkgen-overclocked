package io.github.furrymileon.overclocked;

public final class PatchOptions {
    public static final boolean syncEntityManager = Boolean.getBoolean("chunkgen.syncEntityManager");
    public static final boolean fastDeflate = Boolean.getBoolean("chunkgen.fastDeflate");
    public static final boolean nativeDeflate = Overclocked.enabled("c2me.native");
}
