package io.github.furrymileon.overclocked.climate;

import java.util.function.Supplier;

public interface RegionalArea {
    void overclocked$partition(Supplier<RegionalArea> factory);
    int get(int x, int z);
}
