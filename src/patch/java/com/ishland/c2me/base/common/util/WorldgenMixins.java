/*
 * SPDX-License-Identifier: LGPL-3.0-only
 *
 * This file is a part of Concurrent Chunk Management Engine,
 * a mod designed to improve the chunk performance of Minecraft.
 *
 * Copyright (c) 2021-2026 ishland
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, version 3 only.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.ishland.c2me.base.common.util;

import io.github.furrymileon.overclocked.Suspensions;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.util.collection.EmptyPaletteStorage;
import net.minecraft.util.collection.PackedIntegerArray;
import net.minecraft.util.shape.ArrayVoxelShape;
import net.minecraft.util.shape.SimpleVoxelShape;
import net.minecraft.world.BlockQueries;
import net.minecraft.world.chunk.ChunkNibbleArray;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.Palette;
import net.minecraft.world.chunk.PaletteProvider;
import net.minecraft.world.chunk.PalettedContainer;
import net.minecraft.world.chunk.ProtoChunk;
import net.minecraft.world.chunk.WorldChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

public final class WorldgenMixins {
    private static final String EVERYTHING = "*";
    private static final Logger LOGGER = LoggerFactory.getLogger("C2ME Worldgen");
    private static final String NAMES = "c2me-worldgen-names.tsv";

    private record Changes(Map<String, Set<String>> methods, Map<String, Set<String>> bodies, Map<String, Set<String>> fast,
                           Set<String> validatingWriters, Map<String, Set<String>> conditional) {}
    private enum Scope { ALL, BODY, FAST, CACHE, IDLE }

    private static final ClassValue<Changes> CHANGES = new ClassValue<>() {
        @Override
        protected Changes computeValue(Class<?> type) {
            return changes(type);
        }
    };

    private WorldgenMixins() {}

    public static boolean plainLodReads() {
        return unmodified(WorldChunk.class, "getBlockState", "getBiome", "getSectionArray", "getSectionIndex")
                && unmodified(ProtoChunk.class, "getBlockState", "getBiome", "getSection", "getSectionArray",
                        "getSectionIndex", "isOutOfHeightLimit")
                && unmodified(WorldChunk.class, "forEachLightSource", "forEachBlockMatchingPredicate", "method_51523")
                && unmodified(ProtoChunk.class, "forEachLightSource", "forEachBlockMatchingPredicate", "method_51523")
                && unmodified(BlockQueries.class, "iterateOverSectionBlocks")
                && unmodified(BlockState.class, "getLuminance", "isAir")
                && unmodified(ChunkNibbleArray.class, "get", "set")
                && unmodified(ChunkSection.class, "getBlockState", "getBiome", "isEmpty", "getBiomeContainer", "hasAny")
                && unmodified(PalettedContainer.class, "get")
                && unmodified(PaletteProvider.class.getNestMembers())
                && unmodified(PackedIntegerArray.class, EmptyPaletteStorage.class);
    }

    public static boolean applied(Class<?> type, String mixin) {
        return CHANGES.get(type).methods().containsKey(mixin);
    }

    /** Whether the mixin listens to single writes and to recounts of a section, and can cancel neither. */
    public static boolean watchesSections(String mixin) {
        MixinObserver.Observed observed = MixinObserver.get(ChunkSection.class);
        return observed != null && observed.sectionWatchers().contains(mixin);
    }

    public static boolean unmodified(Class<?>... types) {
        return unmodified(types, null);
    }

    public static boolean unmodified(Class<?>[] types, String group) {
        return unmodifiedExcept(WorldgenMixins::allowed, types, group);
    }

    public static boolean unmodifiedIncludingAdditions(Class<?> type) {
        return unmodifiedIncludingAdditions(type, null);
    }

    public static boolean unmodifiedIncludingAdditions(Class<?> type, String group) {
        if (!check(type, WorldgenMixins::allowed, null, Scope.ALL, Set.of(), group)) return false;
        for (Method method : type.getDeclaredMethods()) {
            MixinMerged origin = method.getDeclaredAnnotation(MixinMerged.class);
            if (origin == null) continue;
            String name = MixinObserver.mergedOrigin(origin);
            if (allowed(name)) continue;
            if (name.equals("de.ambertation.wover.structure.mixin.BeardifierMixin")
                    && method.getName().endsWith("$wover_addSdfGround")
                    && io.github.furrymileon.overclocked.Overclocked.enabled("wover.structure")) continue;
            if (harmless(name).contains(method.getName()) &&
                    (name.equals("cc.cassian.asphodel.mixin.HolderReferenceMixin")
                    || name.equals("cc.cassian.mru.mixin.HolderMixin")
                    || name.equals("fuzs.multiloaderdataextensions.fabric.mixin.Holder$ReferenceFabricMixin"))) continue;
            if (name.equals("com.axalotl.fabrolia.common.mixin.utils.HolderReferenceTagsMixin")
                    && method.getName().endsWith("$fabrolia$unsynchronizedTags")) continue;
            if (name.equals("com.axalotl.fabrolia.common.mixin.lithium.FabroliaLithiumCrowdCountsMixin")
                    && (method.getName().endsWith("$fabrolia$countDuringVisit")
                    || method.getName().endsWith("$fabrolia$testDuringVisit"))) continue;
            return false;
        }
        return true;
    }

    public static boolean privateStorage(Class<?> owner, Class<?> fieldType) {
        if (applied(owner, "com.axalotl.fabrolia.common.mixin.world.PalettedContainerLockMixin")
                || applied(owner, "net.caffeinemc.mods.lithium.mixin.chunk.no_locking.PalettedContainerMixin")
                || applied(owner, "com.ishland.vmp.mixins.general.no_locking.MixinPalettedContainer")) return false;
        if (!unmodifiedIncludingAdditions(owner)) return false;
        try {
            for (var field : owner.getDeclaredFields()) {
                if (field.getType() == fieldType && !Modifier.isPrivate(field.getModifiers())) return false;
            }
            return true;
        } catch (LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    public static boolean unmodifiedExcept(Predicate<String> trusted, Class<?>... types) {
        return unmodifiedExcept(trusted, types, null);
    }

    public static boolean unmodifiedExcept(Predicate<String> trusted, Class<?>[] types, String group) {
        for (Class<?> type : types) {
            if (!check(type, trusted, null, Scope.ALL, Set.of(), group)) return false;
        }
        return true;
    }

    public static boolean unmodified(Class<?> type, String method, String... methods) {
        return unmodified(type, method, methods, null);
    }

    public static boolean unmodified(Class<?> type, String method, String[] methods, String group) {
        return check(type, WorldgenMixins::allowed, Scope.ALL, method, methods, group);
    }

    // The original query still runs on every call when its result cannot be reused.
    public static boolean unmodifiedForCaching(Class<?> type, String method, String... methods) {
        return unmodifiedForCaching(type, method, methods, null);
    }

    public static boolean unmodifiedForCaching(Class<?> type, String method, String[] methods, String group) {
        return check(type, WorldgenMixins::allowed, Scope.CACHE, method, methods, group);
    }

    /** For shapes that generation made itself. Entity collisions and shapes of other mods don't take part. */
    public static boolean unmodifiedShapeJoins(Class<?> shapes) {
        return unmodifiedShapeJoins(shapes, null);
    }

    public static boolean unmodifiedShapeJoins(Class<?> shapes, String group) {
        final MixinObserver.Observed observed = MixinObserver.get(shapes);
        final Set<String> unrelated = new HashSet<>();
        if (observed != null) {
            observed.forOwnObjects().forEach((mixin, types) -> {
                if (types.stream().noneMatch(WorldgenMixins::markedAsShape)) unrelated.add(mixin);
            });
        }
        return check(shapes, name -> allowed(name) || unrelated.contains(name), null, Scope.ALL, Set.of("collide"), group);
    }

    /** A mod can add its own interface to the game's shapes. */
    private static boolean markedAsShape(String type) {
        try {
            final Class<?> own = Class.forName(type, false, WorldgenMixins.class.getClassLoader());
            return own.isAssignableFrom(ArrayVoxelShape.class) || own.isAssignableFrom(SimpleVoxelShape.class);
        } catch (ClassNotFoundException | LinkageError unavailable) {
            return true;
        }
    }

    private static final Map<Class<?>, Set<String>> CONDITIONS = new ConcurrentHashMap<>();

    // Handlers that wait for a condition of their own may stay. The caller asks activity() before every use.
    public static boolean unmodifiedWhileIdle(Class<?> type, String method, String... methods) {
        return unmodifiedWhileIdle(type, method, methods, null);
    }

    public static boolean unmodifiedWhileIdle(Class<?> type, String method, String[] methods, String group) {
        final MixinObserver.Observed observed = MixinObserver.get(type);
        final Set<String> names = new HashSet<>();
        if (!runtimeNames(type, method, names)) return false;
        for (String other : methods) if (!runtimeNames(type, other, names)) return false;
        if (observed != null) {
            final Set<String> conditions = CONDITIONS.computeIfAbsent(type, _ -> ConcurrentHashMap.newKeySet());
            for (String name : names) conditions.addAll(observed.conditions().getOrDefault(name, Set.of()));
        }
        return check(type, WorldgenMixins::allowed, Scope.IDLE, method, methods, group);
    }

    /** Whether a handler that {@link #unmodifiedWhileIdle} let pass before would act now. */
    public static BooleanSupplier activity(Class<?> type) {
        final Set<String> relevant = CONDITIONS.getOrDefault(type, Set.of());
        if (relevant.isEmpty()) return () -> false;
        final List<MethodHandle> conditions = new ArrayList<>();
        try {
            for (String name : relevant) {
                conditions.add(MethodHandles.publicLookup().findStatic(type, name, MethodType.methodType(boolean.class)));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return () -> {
            try {
                for (MethodHandle condition : conditions) if ((boolean) condition.invokeExact()) return true;
                return false;
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IllegalStateException(e);
            }
        };
    }

    public static boolean unmodifiedExcept(Predicate<String> compatible, Class<?> type, String method, String... methods) {
        return unmodifiedExcept(compatible, type, method, methods, null);
    }

    public static boolean unmodifiedExcept(Predicate<String> compatible, Class<?> type, String method,
                                           String[] methods, String group) {
        return check(type, name -> allowed(name) || compatible.test(name), Scope.ALL, method, methods, group);
    }

    public static boolean unmodifiedOutsideQueries(Class<?> type, String... methods) {
        return unmodifiedOutsideQueries(type, methods, null);
    }

    public static boolean unmodifiedOutsideQueries(Class<?> type, String[] methods, String group) {
        Set<String> names = new HashSet<>();
        for (String method : methods) if (!runtimeNames(type, method, names)) return false;
        return check(type, WorldgenMixins::allowed, null, Scope.ALL, names, group);
    }

    // Use only where both the shortcut and the original storage use identity, not Object equality.
    public static boolean unmodifiedForIdentityReads(Class<?> type) {
        return unmodifiedForIdentityReads(type, null);
    }

    public static boolean unmodifiedForIdentityReads(Class<?> type, String group) {
        return check(type, WorldgenMixins::allowed, null, Scope.ALL, Set.of("equals", "hashCode"), group);
    }

    public static boolean hasForeignQuery(Class<?> type, String method, String group) {
        return foreignQuery(type, method, group, name -> true);
    }

    private static boolean foreignQuery(Class<?> type, String method, String group, Predicate<String> report) {
        Set<String> names = new HashSet<>();
        if (!runtimeNames(type, method, names)) return true;
        boolean foreign = false;
        for (var entry : CHANGES.get(type).methods().entrySet()) {
            if (allowed(entry.getKey())) continue;
            if (!entry.getValue().contains(EVERYTHING) && Collections.disjoint(names, entry.getValue())) continue;
            foreign = true;
            if (report.test(entry.getKey())) io.github.furrymileon.overclocked.Suspensions.foreignHook(group, entry.getKey());
        }
        return foreign;
    }

    public static boolean forwardsOperationChain(String site, String group, Class<?> type, String method) {
        var observed = MixinObserver.get(type);
        var plan = observed == null ? null : observed.operations().get(site);
        if (plan != null && plan.mode() == io.github.furrymileon.overclocked.OperationHooks.Mode.REPLACES) {
            io.github.furrymileon.overclocked.Suspensions.record(group, plan.reason());
            return false;
        }
        foreignQuery(type, method, group, io.github.furrymileon.overclocked.OperationHooks::foreign);
        return plan != null && plan.mode() == io.github.furrymileon.overclocked.OperationHooks.Mode.FORWARD;
    }

    public static boolean unmodifiedFastPath(Class<?> type) {
        return unmodifiedFastPath(type, null);
    }

    public static boolean unmodifiedFastPath(Class<?> type, String group) {
        return check(type, WorldgenMixins::allowed, null, Scope.FAST, Set.of(), group);
    }

    public static boolean withForeignHooks(Predicate<String> compatible, String group, Class<?> type, String method) {
        Predicate<String> trusted = name -> allowed(name) || compatible.test(name);
        if (!check(type, trusted, Scope.FAST, method, new String[0], group)) return false;
        Set<String> names = new HashSet<>();
        if (!runtimeNames(type, method, names)) return false;
        var changes = CHANGES.get(type);
        for (var entry : changes.methods().entrySet()) {
            String mixin = entry.getKey();
            if (!trusted.test(mixin) && !Collections.disjoint(names, entry.getValue())
                    && Collections.disjoint(names, changes.fast().getOrDefault(mixin, Set.of()))) {
                io.github.furrymileon.overclocked.Suspensions.foreignHook(group, mixin);
            }
        }
        return true;
    }

    public static boolean onlyWrapped(Class<?> type, String method, String... methods) {
        return onlyWrapped(type, method, methods, null);
    }

    public static boolean onlyWrapped(Class<?> type, String method, String[] methods, String group) {
        return check(type, WorldgenMixins::allowed, Scope.BODY, method, methods, group);
    }

    public static boolean hasWrapper(Class<?> type, String method) {
        Set<String> names = new HashSet<>();
        if (!runtimeNames(type, method, names)) return false;
        Changes changes = CHANGES.get(type);
        for (var entry : changes.methods().entrySet()) {
            if (allowed(entry.getKey())) continue;
            for (var name : names) {
                if (entry.getValue().contains(name)
                        && !changes.bodies().getOrDefault(entry.getKey(), Set.of()).contains(name)) return true;
            }
        }
        return false;
    }

    private static boolean check(Class<?> type, Predicate<String> trusted, Scope scope, String method, String[] methods,
                                 String group) {
        final Set<String> names = new HashSet<>();
        if (!runtimeNames(type, method, names)) return false;
        for (String other : methods) {
            if (!runtimeNames(type, other, names)) return false;
        }
        final List<Class<?>> pending = new ArrayList<>();
        final Set<Class<?>> seen = new HashSet<>();
        pending.add(type);
        boolean unmodified = true;
        while (!pending.isEmpty()) {
            final Class<?> next = pending.removeLast();
            if (next == null || next == Object.class || !seen.add(next)) continue;
            unmodified &= check(next, trusted, names, scope, Set.of(), group);
            names.removeIf(name -> name.startsWith("<"));
            pending.add(next.getSuperclass());
            Collections.addAll(pending, next.getInterfaces());
        }
        return unmodified;
    }

    private static boolean check(Class<?> type, Predicate<String> trusted, Set<String> names, Scope scope,
                                 Set<String> excluded, String group) {
        boolean unmodified = true;
        final Changes changes = CHANGES.get(type);
        var selected = switch (scope) {
            case ALL, CACHE, IDLE -> changes.methods();
            case BODY -> changes.bodies();
            case FAST -> changes.fast();
        };
        for (var entry : selected.entrySet()) {
            final String mixin = entry.getKey();
            if (trusted.test(mixin) && (names == null || !entry.getValue().contains(EVERYTHING) || allowed(mixin))) continue;
            final Set<String> changed = new TreeSet<>(entry.getValue());
            if (!changed.contains(EVERYTHING)) {
                if (names != null) changed.retainAll(names);
                changed.removeAll(excluded);
            }
            changed.removeAll(harmless(mixin));
            if (names == null) changed.removeAll(outsideGeneration(type));
            if (scope == Scope.IDLE && changed.removeAll(changes.conditional().getOrDefault(mixin, Set.of()))
                    && group != null) Suspensions.foreignHook(group, mixin);
            // Disk packing and palette reads don't replace the packet writer.
            if (scope == Scope.ALL && names == null && changes.validatingWriters().contains(mixin)
                    && changed.remove("write") && group != null) Suspensions.foreignHook(group, mixin);
            if (changed.isEmpty()) continue;
            unmodified = false;
            if (group != null) {
                if (scope == Scope.CACHE) Suspensions.foreignHook(group, mixin);
                else Suspensions.record(group, type.getName() + "#" + String.join(", ", changed) + " changed by " + mixin);
            }
        }
        return unmodified;
    }

    /** Generation reads no packets and binds no registry entries. */
    private static Set<String> outsideGeneration(Class<?> type) {
        if (Palette.class.isAssignableFrom(type)) return Set.of("read");
        return type == RegistryEntry.Reference.class ? Set.of("bindComponents") : Set.of();
    }

    private static Changes changes(Class<?> type) {
        try {
            final MixinObserver.Observed observed = MixinObserver.get(type);
            final Map<String, Set<String>> changes = new HashMap<>();
            final Map<String, Set<String>> bodies = new HashMap<>();
            final Map<String, Set<String>> fast = new HashMap<>();
            final Map<String, Set<String>> conditional = new HashMap<>();
            if (observed != null) {
                observed.conditional().forEach((mixin, names) -> conditional.put(mixin, new TreeSet<>(names)));
                observed.changed().forEach((mixin, names) -> changes.put(mixin, new TreeSet<>(names)));
                observed.inside().forEach((mixin, names) -> bodies.put(mixin, new TreeSet<>(names)));
                observed.fast().forEach((mixin, names) -> fast.put(mixin, new TreeSet<>(names)));
            }
            final Set<Class<?>> original = observed == null ? Set.of() : originalSupertypes(type, observed);
            for (Method method : type.getDeclaredMethods()) {
                final MixinMerged origin = method.getDeclaredAnnotation(MixinMerged.class);
                if (origin == null) continue;
                String name = MixinObserver.mergedOrigin(origin);
                if (observed == null) {
                    changes.put(name, Set.of(EVERYTHING));
                    bodies.put(name, Set.of(EVERYTHING));
                    fast.put(name, Set.of(EVERYTHING));
                } else if (!observed.replaced().contains(key(method)) && declares(original, method)) {
                    conditional.getOrDefault(name, new TreeSet<>()).remove(method.getName());
                    changes.computeIfAbsent(name, _ -> new TreeSet<>()).add(method.getName());
                    bodies.computeIfAbsent(name, _ -> new TreeSet<>()).add(method.getName());
                    fast.computeIfAbsent(name, _ -> new TreeSet<>()).add(method.getName());
                }
            }
            if (observed != null) addedDefaults(type, observed, original, changes, bodies, fast);
            return new Changes(changes, bodies, fast, observed == null ? Set.of() : observed.validatingWriters(), conditional);
        } catch (LinkageError | TypeNotPresentException unavailable) {
            final Map<String, Set<String>> everything = Map.of(type.getName(), Set.of(EVERYTHING));
            return new Changes(everything, everything, everything, Set.of(), Map.of());
        }
    }

    private static void addedDefaults(Class<?> type, MixinObserver.Observed observed, Set<Class<?>> original,
                                      Map<String, Set<String>> changes, Map<String, Set<String>> bodies,
                                      Map<String, Set<String>> fast) {
        final List<Class<?>> pending = new ArrayList<>();
        Collections.addAll(pending, type.getInterfaces());
        for (int i = 0; i < pending.size(); i++) {
            final Class<?> added = pending.get(i);
            if (original.contains(added) || observed.interfaces().contains(added.getName())) continue;
            for (Method method : added.getDeclaredMethods()) {
                if (method.isDefault() && declares(original, method)) {
                    changes.computeIfAbsent(added.getName(), _ -> new TreeSet<>()).add(method.getName());
                    bodies.computeIfAbsent(added.getName(), _ -> new TreeSet<>()).add(method.getName());
                    fast.computeIfAbsent(added.getName(), _ -> new TreeSet<>()).add(method.getName());
                }
            }
            Collections.addAll(pending, added.getInterfaces());
        }
    }

    private static String key(Method method) {
        return method.getName()
                + MethodType.methodType(method.getReturnType(), method.getParameterTypes()).descriptorString();
    }

    private static Set<Class<?>> originalSupertypes(Class<?> type, MixinObserver.Observed observed) {
        final Set<Class<?>> result = new HashSet<>();
        final List<Class<?>> pending = new ArrayList<>();
        pending.add(type);
        while (!pending.isEmpty()) {
            final Class<?> next = pending.removeLast();
            final MixinObserver.Observed seen = next == type ? observed : MixinObserver.get(next);
            if (next.getSuperclass() != null && result.add(next.getSuperclass())) pending.add(next.getSuperclass());
            for (Class<?> parent : next.getInterfaces()) {
                if ((seen == null || seen.interfaces().contains(parent.getName())) && result.add(parent)) {
                    pending.add(parent);
                }
            }
        }
        return result;
    }

    private static boolean declares(Set<Class<?>> supertypes, Method method) {
        if (Modifier.isStatic(method.getModifiers()) || Modifier.isPrivate(method.getModifiers())) return false;
        for (Class<?> parent : supertypes) {
            final MixinObserver.Observed above = MixinObserver.get(parent);
            for (Method inherited : parent.getDeclaredMethods()) {
                if (inherited.getName().equals(method.getName())
                        && Arrays.equals(inherited.getParameterTypes(), method.getParameterTypes())
                        && !Modifier.isStatic(inherited.getModifiers()) && !Modifier.isPrivate(inherited.getModifiers())
                        && (!inherited.isAnnotationPresent(MixinMerged.class)
                        || above == null || above.replaced().contains(key(inherited)))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean runtimeNames(Class<?> type, String name, Set<String> into) {
        if (name.startsWith("<") || Names.IDENTITY || !(type.getName().startsWith("net.minecraft.") || type.getName().startsWith("com.mojang."))) {
            int separator = name.indexOf(':');
            into.add(separator < 0 ? name : name.substring(0, separator));
            return true;
        }
        final List<String> names = Names.TABLE.get(type.getName() + ' ' + name);
        if (names == null) {
            LOGGER.error("No runtime name for {}.{}, using vanilla code", type.getName(), name);
            return false;
        }
        into.addAll(names);
        return true;
    }

    private static final class Names {
        static final boolean IDENTITY = FabricLoader.getInstance().getMappingResolver()
                .getCurrentRuntimeNamespace().equals("named");
        static final Map<String, List<String>> TABLE = IDENTITY ? Map.of() : load();

        private static Map<String, List<String>> load() {
            final Map<String, List<String>> table = new HashMap<>();
            try {
                for (URL url : Collections.list(WorldgenMixins.class.getClassLoader().getResources(NAMES))) {
                    try (var reader = new BufferedReader(new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
                        reader.lines().forEach(line -> {
                            final String[] parts = line.split("\t");
                            table.put(parts[0] + ' ' + parts[1], List.of(parts[2].split(",")));
                        });
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return table;
        }
    }

    static Set<String> harmless(String mixin) {
        return switch (mixin) {
            case "dev.architectury.mixin.fabric.MixinChunkMap",
                 "com.seibel.distanthorizons.fabric.mixins.server.MixinChunkMap" -> Set.of("save");
            case "dev.isxander.debugify.mixins.basic.mc224729.ChunkMapMixin" ->
                    Set.of("saveAllChunks", "saveChunkIfNeeded");
            case "org.embeddedt.modernfix.common.mixin.perf.worldgen_allocation.ClimateRTreeMixin" -> Set.of("create");
            case "dev.worldgen.lithostitched.mixin.common.BeardifierMixin" -> Set.of("forStructuresInChunk");
            case "de.ambertation.wover.structure.mixin.BeardifierMixin" ->
                    io.github.furrymileon.overclocked.Overclocked.enabled("wover.structure") ? Set.of("forStructuresInChunk") : Set.of();
            case "de.ambertation.wover.structure.mixin.MaterialRuleContextMixin" ->
                    io.github.furrymileon.overclocked.Overclocked.enabled("wover.structure") ? Set.of("getMinSurfaceLevel") : Set.of();
            case "dev.worldgen.lithostitched.mixin.common.mnbs.MNBSMixin" -> Set.of("<clinit>");
            case "dev.worldgen.lithostitched.mixin.common.BlockPredicateMixin" -> Set.of("<clinit>");
            case "dev.worldgen.lithostitched.mixin.common.timeline.BiomeMixin" -> Set.of("<clinit>");
            case "net.countered.settlementroads.mixin.SnowAndFreezeFeatureMixin" -> Set.of("place");
            case "org.embeddedt.modernfix.common.mixin.perf.worldgen_allocation.SurfaceRulesMixin" -> Set.of("test");
            case "toni.redirected.mixin.net.minecraft.world.level.chunk.ChunkGeneratorMixin" -> Set.of("applyBiomeDecoration");
            case "toni.redirected.mixin.net.minecraft.world.level.block.RotationMixin" -> Set.of("getRandom", "getShuffled");
            case "eu.pb4.polymer.core.mixin.block.packet.PalettedContainerDataMixin",
                 "eu.pb4.polymer.core.mixin.compat.lithium_BlockPaletteMixin",
                 "eu.pb4.polymer.core.mixin.block.packet.BlockPaletteMixin" -> Set.of("getSerializedSize", "write");
            case "cc.cassian.asphodel.mixin.HolderReferenceMixin" -> Set.of("asphodel$identifier", "asphodel$key");
            case "cc.cassian.mru.mixin.HolderMixin", "cc.cassian.mru.mixin.HolderDirectMixin" -> Set.of("mru$identifier");
            case "fuzs.multiloaderdataextensions.fabric.mixin.Holder$ReferenceFabricMixin" ->
                    Set.of("multiloaderdataextensions$getData");
            case "com.telepathicgrunt.repurposedstructures.mixins.features.NoGeodesInStructuresMixin" -> Set.of("place");
            case "com.telepathicgrunt.repurposedstructures.mixins.features.SmarterSnowPlacingInStructuresMixin" ->
                    Set.of("place");
            case "com.finndog.moogs_structures.mixins.structures.CarverGuardMixin" -> Set.of("generateCarvingMask");
            case "net.blay09.mods.waystones.mixin.JigsawPlacementPlacerMixin" -> Set.of("tryPlacingChildren");
            case "net.countered.terrainslabs.mixin.generation.MixinDiskFeature" -> Set.of("placeColumn");
            case "net.countered.terrainslabs.mixin.generation.SnowAndFreezeFeatureMixin" -> Set.of("place");
            case "com.axalotl.fabrolia.common.mixin.world.PalettedContainerLockMixin" ->
                    Set.of("getAndSet", "getAndSetUnchecked", "set", "swap", "swapUnsafe", "setUnsafe");
            case "com.axalotl.fabrolia.common.mixin.utils.HolderReferenceTagsMixin" -> Set.of("bindTags", "setTags");
            case "com.axalotl.fabrolia.common.mixin.lithium.FabroliaLithiumCrowdCountsMixin" ->
                    Set.of("getBlockCount", "maybeHasAnyBlock");
            case "com.axalotl.fabrolia.common.mixin.world.GenerationRandomMixin" ->
                    Set.of("generateCarvingMask", "spawnOriginalMobs", "applyBiomeDecoration",
                            "getPotentialStructureChunk", "place", "makeRandom");
            case "com.axalotl.fabrolia.common.mixin.world.ProtoChunkMixin" -> Set.of("<init>", "setPersistedStatus");
            case "com.axalotl.fabrolia.common.mixin.utils.ThreadSafeLegacyRandomSourceMixin" ->
                    Set.of("next", "setSeed", "nextGaussian");
            case "com.axalotl.fabrolia.common.mixin.utils.CrowdRandomMixin" -> Set.of("next", "nextGaussian");
            case "com.axalotl.fabrolia.common.mixin.c2me.FabroliaC2meWorkerChunkCacheMixin",
                 "com.axalotl.fabrolia.common.mixin.server.PortalPreparationChunkMixin",
                 "net.caffeinemc.mods.lithium.mixin.world.chunk_access.ServerChunkCacheMixin" -> Set.of("getChunk");
            case "com.axalotl.fabrolia.common.mixin.server.ServerChunkCacheMixin" -> Set.of("getChunk", "getChunkNow");
            case "com.axalotl.fabrolia.common.mixin.c2me.FabroliaC2meHolderStatusTransitionMixin" -> Set.of("setStatus");
            case "com.axalotl.fabrolia.common.mixin.c2me.FabroliaC2meDeferredStatusTransitionMixin" ->
                    Set.of("updateDeferredStatus");
            case "com.axalotl.fabrolia.common.mixin.server.ChunkMapMixin" ->
                    Set.of("saveChunkIfNeeded", "getVisibleChunkIfPresent");
            case "com.axalotl.fabrolia.common.mixin.server.ThreadedLevelLightEngineMixin" -> Set.of("updateChunkStatus");
            case "carpet.mixins.DirectionMixin" -> Set.of("orderedByNearest");
            case "carpet.mixins.Level_scarpetPlopMixin" -> Set.of("getHeight");
            case "net.caffeinemc.mods.lithium.mixin.shapes.specialized_shapes.ShapesMixin" -> Set.of("create");
            case "net.caffeinemc.mods.lithium.mixin.shapes.specialized_shapes.VoxelShapeMixin" ->
                    Set.of("collideX", "findIndex");
            case "net.caffeinemc.mods.lithium.mixin.shapes.precompute_shape_arrays.CubeVoxelShapeMixin" ->
                    Set.of("<init>", "getCoords");
            case "net.caffeinemc.mods.lithium.mixin.shapes.precompute_shape_arrays.CubePointRangeMixin" ->
                    Set.of("<init>", "getDouble");
            case "net.caffeinemc.mods.lithium.mixin.shapes.shape_merging.ShapesMixin" -> Set.of("createIndexMerger");
            case "net.caffeinemc.mods.lithium.mixin.shapes.optimized_matching.ShapesMixin" -> Set.of("joinIsNotEmpty");
            case "com.ishland.vmp.mixins.general.no_locking.MixinPalettedContainer",
                 "net.caffeinemc.mods.lithium.mixin.chunk.no_locking.PalettedContainerMixin" ->
                    Set.of("acquire", "release", "lock", "unlock");
            case "net.caffeinemc.mods.lithium.mixin.chunk.no_locking.LevelChunkSectionMixin" -> Set.of("setBlockState");
            case "net.caffeinemc.mods.lithium.mixin.chunk.no_validation.SimpleBitStorageMixin",
                 "net.caffeinemc.mods.lithium.mixin.chunk.no_validation.ZeroBitStorageMixin" ->
                    Set.of("get", "set", "getAndSet", "swap");
            case "net.caffeinemc.mods.lithium.mixin.chunk.palette.StrategyMixin$Strategy1Mixin",
                 "net.caffeinemc.mods.lithium.mixin.chunk.palette.StrategyMixin$Strategy2Mixin" ->
                    Set.of("getConfigurationForBitCount", "createType");
            case "net.caffeinemc.mods.lithium.mixin.math.fast_blockpos.BlockPosMixin" ->
                    Set.of("above", "below", "north", "east", "south", "west", "up", "down");
            case "net.caffeinemc.mods.lithium.mixin.math.fast_blockpos.DirectionMixin" ->
                    Set.of("<init>", "getStepX", "getStepY", "getStepZ", "getOffsetX", "getOffsetY", "getOffsetZ");
            case "net.caffeinemc.mods.lithium.mixin.math.fast_util.DirectionMixin" ->
                    Set.of("getOpposite", "getRandom", "random");
            case "net.caffeinemc.mods.lithium.mixin.math.fast_util.AxisCycleDirectionMixin$ForwardMixin",
                 "net.caffeinemc.mods.lithium.mixin.math.fast_util.AxisCycleDirectionMixin$BackwardMixin" -> Set.of("cycle");
            case "net.caffeinemc.mods.lithium.mixin.world.inline_height.LevelMixin" ->
                    Set.of("getHeight", "getMinY", "getMaxY", "isOutsideBuildHeight",
                            "getBottomY", "getTopYInclusive", "isOutOfHeightLimit");
            case "net.caffeinemc.mods.lithium.mixin.math.sine_lut.MthMixin" -> Set.of("sin", "cos");
            case "net.caffeinemc.mods.lithium.mixin.block.flatten_states.FluidStateMixin" -> Set.of("isEmpty");
            case "net.caffeinemc.mods.lithium.mixin.world.temperature_cache.BiomeMixin" -> Set.of("getTemperature");
            case "net.caffeinemc.mods.lithium.mixin.world.chunk_ticking.spread_ice.BiomeMixin" -> Set.of("shouldFreeze");
            case "net.caffeinemc.mods.lithium.mixin.alloc.nbt.CompoundTagMixin" -> Set.of("<init>", "copy", "shallowCopy");
            case "malte0811.ferritecore.mixin.fastmap.FastMapStateHolderMixin" -> Set.of("setValueInternal");
            case "malte0811.ferritecore.mixin.accessors.DiscreteVSAccess" -> Set.of("getXSize", "getYSize", "getZSize");
            case "snownee.passablefoliage.mixin.MultifaceBlockMixin" -> Set.of("canAttachTo");
            case "snownee.passablefoliage.mixin.BlockStateMixin" -> Set.of("getBlockSupportShape");
            default -> Set.of();
        };
    }

    private static boolean allowed(String name) {
        if (name.startsWith("io.github.furrymileon.overclocked.mixin.members.com.ishland.")) return true;
        return switch (name) {
            case "org.embeddedt.modernfix.common.mixin.perf.remove_biome_temperature_cache.BiomeMixin",
                 "com.telepathicgrunt.repurposedstructures.mixins.level.WorldGenRegionMixin",
                 "net.fabricmc.fabric.mixin.block.LevelChunkSectionMixin",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.column.MixinColumnReuse",
                 "com.ishland.c2me.opts.allocs.mixin.object_pooling_caching.MixinChunkGenerator",
                 "com.ishland.c2me.opts.allocs.mixin.object_pooling_caching.StructureStartsAccess",
                 "com.ishland.c2me.opts.allocs.mixin.object_pooling_caching.MixinChunkNoiseSampler",
                 "com.ishland.c2me.opts.worldgen.general.mixin.fluid.MixinDryWrite",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.structure_weight_sampler.MixinBeardifier",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.structure_weight_sampler.BeardContributions",
                 "com.ishland.c2me.base.mixin.access.IStructureWeightSampler",
                 "com.ishland.c2me.opts.worldgen.general.mixin.fluid.MixinDryColumn",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.surface.MixinChunkTerrainBuilder",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.terrain.CarvingMaskAccess",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.carver.MixinNoiseChunkGenerator",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.terrain.MixinChunkSection",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.terrain.MixinSurfaceSampler",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.column.ColumnStates",
                 "com.ishland.c2me.opts.allocs.mixin.object_pooling_caching.MixinMaterialRuleContext",
                 "com.ishland.c2me.opts.worldgen.general.mixin.density.MixinUpscaleSampler",
                 "com.ishland.c2me.opts.worldgen.general.mixin.density.MixinRangeChoiceSampler",
                 "com.ishland.c2me.opts.worldgen.general.mixin.columns.MixinColumnRange",
                 "com.ishland.c2me.opts.worldgen.general.mixin.columns.MixinClampedSampler",
                 "com.ishland.c2me.opts.dfc.mixin.MixinSplineFunction",
                 "com.ishland.c2me.opts.worldgen.general.mixin.ridges.MixinRangeChoice",
                 "com.ishland.c2me.opts.worldgen.general.mixin.ridges.MixinTerrainMinimum",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.crown.BitSetShapeAccess",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.crown.MixinTreeDecoratorGenerator",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.crown.MixinTreeFeature",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.crown.MixinStructureTemplate",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.disk.MixinDiskFeature",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.geode.MixinGeodeFeature",
                 "com.ishland.c2me.opts.worldgen.general.mixin.random_instances.MixinRedirectAtomicSimpleRandom",
                 "com.ishland.c2me.opts.worldgen.general.mixin.fiddle.MixinCachedChunkBiomeResolver",
                 "com.ishland.c2me.opts.worldgen.general.mixin.fiddle.ChunkBiomeSupplierAccess",
                 "com.ishland.c2me.opts.worldgen.general.mixin.fiddle.MixinChunkGenerating",
                 "net.fabricmc.fabric.mixin.event.lifecycle.ChunkStatusTasksMixin",
                 "com.ishland.c2me.opts.natives_math.mixin.MixinGenerationBiomeView",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinChunkLightSources",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinChunkSkyLight",
                 "com.ishland.c2me.opts.worldgen.general.mixin.region.MixinHeightmap",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.ore.MixinHeightmapPeak",
                 "com.ishland.c2me.opts.worldgen.general.mixin.shape.MixinBitSetVoxelSet",
                 "com.ishland.c2me.base.mixin.access.IWorldChunk",
                 "com.ishland.c2me.notickvd.mixin.MixinWorldChunk",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.MixinWorldChunk",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.fluid_postprocessing.MixinWorldChunk",
                 "net.fabricmc.fabric.mixin.event.lifecycle.server.LevelChunkMixin",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinChunkLightProvider",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinChunkSkyLightProvider",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinDeferBlockLight",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinLightStorage",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinPalettedContainer",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinSubmitOwnLight",
                 "com.ishland.c2me.threading.lighting.mixin.vanilla_engine.MixinSplitServerLighting",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.fixes.MixinLightStorage",
                 "com.ishland.c2me.fixes.worldgen.threading_issues.mixin.threading.MixinLightStorage",
                 "com.ishland.c2me.opts.math.mixin.blend.MixinBlendLimits",
                 "com.ishland.c2me.opts.math.mixin.lattice.MixinSmearedPerlinNoise",
                 "com.ishland.c2me.opts.worldgen.general.mixin.region.MixinNearbyRegion",
                 "com.ishland.c2me.opts.worldgen.general.mixin.border.MixinUnshiftedSampler",
                 "com.ishland.c2me.opts.worldgen.general.mixin.cave.MixinPerlinStack",
                 "com.ishland.c2me.opts.math.mixin.lattice.MixinPerlinNoise",
                 "com.ishland.c2me.opts.worldgen.general.mixin.density.MixinDensityVolume",
                 "com.ishland.c2me.opts.worldgen.general.mixin.shift.NoiseOffsets",
                 "com.ishland.c2me.opts.worldgen.general.mixin.shift.MixinShiftedXzSampler",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.aquifer.column.MixinNoiseChunk",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.aquifer.column.MixinNoiseConfig",
                 "com.ishland.c2me.opts.natives_math.mixin.MixinLatticedNoiseSampler",
                 "com.ishland.c2me.opts.natives_math.mixin.MixinSampleBuffer",
                 "com.ishland.c2me.opts.natives_math.mixin.MixinAddSampler",
                 "com.ishland.c2me.opts.natives_math.mixin.MixinMinSampler",
                 "com.ishland.c2me.opts.natives_math.mixin.MixinSqueezeSampler",
                 "com.ishland.c2me.base.mixin.access.IInterpolatedNoiseSampler",
                 "com.ishland.c2me.base.mixin.access.IMultiNoiseBiomeSource",
                 "com.ishland.c2me.fixes.worldgen.threading_issues.mixin.threading.MixinStructure",
                 "com.ishland.c2me.base.mixin.access.ICompositeNoiseSampler",
                 "com.ishland.c2me.base.mixin.access.ILatticedNoiseSampler",
                 "com.ishland.c2me.base.mixin.access.IPerlinNoiseSampler",
                 "com.ishland.c2me.base.mixin.access.ISampleBuffer",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.sculk.MixinSculkCursors",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.sculk.MixinCursorOffsets",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.sculk.MixinStateFaceSides",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.sculk.MixinMultifaceSides",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.sculk.ChargeCursorAccess",
                 "com.ishland.c2me.opts.worldgen.general.mixin.region.MixinChunkRegion",
                 "com.ishland.c2me.opts.worldgen.general.mixin.palette.MixinPalettedContainer",
                 "com.ishland.c2me.opts.worldgen.general.mixin.palette.MixinArrayPalette",
                 "com.ishland.c2me.opts.worldgen.general.mixin.palette.MixinChunkTickScheduler",
                 "com.ishland.c2me.base.mixin.access.IChunkTickScheduler",
                 "com.ishland.c2me.opts.worldgen.general.mixin.palette.PaletteProviderAccess",
                 "com.ishland.c2me.opts.worldgen.general.mixin.palette.MixinSavedTagHolder",
                 "com.ishland.c2me.base.mixin.access.INbtCompound",
                 "com.ishland.c2me.base.mixin.access.INbtList",
                 "com.ishland.c2me.opts.allocs.mixin.MixinNbtCompound",
                 "com.ishland.c2me.opts.allocs.mixin.MixinNbtList",
                 "com.ishland.c2me.opts.allocs.mixin.MixinChunkRegionAttributes",
                 "com.ishland.c2me.opts.worldgen.general.mixin.region.BlockPaletteAccess",
                 "com.ishland.c2me.opts.worldgen.general.mixin.region.HeightOwner",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.snow.MixinEnvironmentScanPlacementModifier",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.snow.MatchingBlockTagPredicateAccess",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.snow.OffsetPredicateAccess",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.disk.DiskTargetAccess",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.snow.SturdyAccess",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.lichen.MixinMultifaceGrowthFeature",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.snow.MixinFreezeTopLayerFeature",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.ore.MixinOreFeature",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.ore.OreTagAccess",
                 "com.ishland.c2me.opts.worldgen.general.mixin.placement.MixinDecoration",
                 "io.github.furrymileon.overclocked.mixin.ColumnScope",
                 "com.ishland.c2me.opts.worldgen.general.mixin.placement.MixinDecorationState",
                 "com.ishland.c2me.opts.worldgen.general.mixin.placement.MixinFeaturePlacer",
                 "com.ishland.c2me.opts.worldgen.general.mixin.placement.MixinPlacedFeature",
                 "com.ishland.c2me.opts.worldgen.general.mixin.featureloops.MixinLayerScan",
                 "com.ishland.c2me.opts.worldgen.general.mixin.featureloops.MixinPredicate",
                 "com.ishland.c2me.opts.worldgen.general.mixin.regionnoise.MixinClimatePlanes",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.templaterules.MixinRuleProcessor",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.templaterules.ProcessorInput",
                 "com.ishland.c2me.opts.worldgen.general.mixin.temperature.MixinBiomeTemperature",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.dungeon.MixinDungeonFeature",
                 "com.ishland.c2me.opts.allocs.mixin.predicates.MixinOffsetPredicate",
                 "com.ishland.c2me.opts.allocs.mixin.MixinUtil",
                 "com.ishland.c2me.opts.chunkio.mixin.MixinAutosave",
                 "com.ishland.c2me.base.mixin.access.IWorld",
                 "com.ishland.c2me.fixes.worldgen.threading_issues.mixin.threading.MixinServerWorld",
                 "com.ishland.c2me.fixes.worldgen.threading_issues.mixin.threading_detections.random_instances.MixinWorld",
                 "com.ishland.c2me.notickvd.mixin.MixinWorld",
                 "com.ishland.c2me.opts.scheduling.mixin.mid_tick_chunk_tasks.MixinServerWorld",
                 "com.ishland.c2me.opts.scheduling.mixin.mid_tick_chunk_tasks.MixinWorld",
                 "com.ishland.c2me.opts.scheduling.mixin.shutdown.MixinServerWorld",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.tlcache.MixinBlock",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.sync_entities.MixinServerWorld",
                 "com.ishland.c2me.opts.worldgen.vanilla.mixin.sculk.MixinWorldgenSpread",
                 "com.ishland.c2me.fixes.worldgen.threading_issues.mixin.threading.MixinChunkRegion",
                 "com.ishland.c2me.fixes.worldgen.threading_issues.mixin.threading_detections.readonly_protection.MixinChunkRegion",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.async_serialization.MixinChunkRegion",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.async_serialization.MixinProtoChunk",
                 "com.ishland.c2me.base.mixin.access.IChunkSection",
                 "com.ishland.c2me.base.mixin.access.IServerLightingProvider",
                 "com.ishland.c2me.threading.lighting.mixin.MixinServerLightingProvider",
                 "com.ishland.c2me.base.mixin.instrumentation.MixinServerChunkManager",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.MixinServerChunkManager",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.MixinThreadedAnvilChunkStorage",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.MixinChunkTaskScheduler",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.MixinLevelPrioritizedQueue",
                 "com.ishland.c2me.rewrites.chunksystem.mixin.MixinServerLightingProvider" -> true;
            default -> false;
        };
    }
}
