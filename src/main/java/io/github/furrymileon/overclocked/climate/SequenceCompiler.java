package io.github.furrymileon.overclocked.climate;

public interface SequenceCompiler<R> {
    R overclocked$sequence(R[] children, R original);
}
