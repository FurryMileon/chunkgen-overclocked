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

import io.github.furrymileon.overclocked.ForeignHooks;
import io.github.furrymileon.overclocked.OperationHooks;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.Extensions;
import org.spongepowered.asm.mixin.transformer.ext.IExtension;
import org.spongepowered.asm.mixin.transformer.ext.ITargetClassContext;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import org.spongepowered.asm.util.Annotations;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

public final class MixinObserver implements IExtension {
    record Observed(Map<String, Set<String>> changed, Map<String, Set<String>> inside, Map<String, Set<String>> fast,
                    Set<String> replaced, Set<String> interfaces, Map<String, OperationHooks.Plan> operations,
                    Set<String> validatingWriters, Set<String> sectionWatchers,
                    Map<String, Set<String>> conditional, Map<String, Set<String>> conditions,
                    Map<String, Set<String>> forOwnObjects) {}

    private static final String PALETTE_PACKAGE = "net/minecraft/world/level/chunk/";
    private static final String SECTION = PALETTE_PACKAGE + "LevelChunkSection";
    private static final String SHAPES = "net/minecraft/world/phys/shapes/Shapes";
    private static final Set<String> CONDITIONAL = Set.of("net/minecraft/util/Mth", "net/minecraft/world/level/biome/Biome");
    private static final String PALETTE_WRITE = "write(Lnet/minecraft/network/FriendlyByteBuf;Lnet/minecraft/core/IdMap;)V";
    private static final String ID_LOOKUP = "Lnet/minecraft/core/IdMap;getId(Ljava/lang/Object;)I";

    private record Original(Map<String, Boolean> synthetic, List<String> interfaces, List<String> paletteCalls) {}

    private record Reached(String method, boolean wrapped, boolean preserved) {}

    private static final Map<String, Observed> OBSERVED = new ConcurrentHashMap<>();
    private static boolean installed;

    private final Map<String, Original> pending = new ConcurrentHashMap<>();

    private MixinObserver() {}

    static String origin(String name) {
        final String prefix = "io.github.furrymileon.overclocked.mixin.c2me.";
        return name.startsWith(prefix) ? "com.ishland.c2me." + name.substring(prefix.length()) : name;
    }

    public static String mergedOrigin(MixinMerged annotation) {
        return origin(annotation.mixin());
    }

    public static synchronized void install() {
        if (installed) return;
        installed = true;
        if (MixinEnvironment.getCurrentEnvironment().getActiveTransformer() instanceof IMixinTransformer transformer
                && transformer.getExtensions() instanceof Extensions extensions) {
            extensions.add(new MixinObserver());
        } else {
            LoggerFactory.getLogger("C2ME Worldgen")
                    .warn("Cannot observe mixins, shortcuts for classes that have any stay off");
        }
    }

    static Observed get(Class<?> type) {
        return OBSERVED.get(type.getName());
    }

    @Override
    public boolean checkActive(MixinEnvironment environment) {
        return true;
    }

    @Override
    public void preApply(ITargetClassContext context) {
        final ClassNode node = context.getClassNode();
        final Map<String, Boolean> methods = new HashMap<>(node.methods.size() * 2);
        boolean paletteType = node.name.equals(PALETTE_PACKAGE + "LinearPalette")
                || node.name.equals(PALETTE_PACKAGE + "HashMapPalette");
        List<String> paletteCalls = List.of();
        for (MethodNode method : node.methods) {
            methods.put(method.name + method.desc,
                    (method.access & (Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE)) == Opcodes.ACC_SYNTHETIC);
            if (paletteType && (method.name + method.desc).equals(PALETTE_WRITE)) {
                var calls = new ArrayList<String>();
                for (var instruction : method.instructions) {
                    if (instruction instanceof MethodInsnNode call) calls.add(invocation(call));
                }
                if (calls.contains(ID_LOOKUP)) paletteCalls = calls;
            }
        }
        this.pending.put(node.name, new Original(methods, List.copyOf(node.interfaces), paletteCalls));
        OverwrittenTargets.leaveOut(context);
    }

    @Override
    public void postApply(ITargetClassContext context) {
    }

    @Override
    public void export(MixinEnvironment environment, String name, boolean force, ClassNode node) {
        final Original original = this.pending.remove(node.name);
        if (original == null) return;

        final Map<String, String> merged = new HashMap<>();
        for (MethodNode method : node.methods) {
            final var annotation = Annotations.getVisible(method, MixinMerged.class);
            if (annotation != null) merged.put(method.name + method.desc, origin(Annotations.getValue(annotation, "mixin")));
        }
        if (merged.isEmpty() && node.interfaces.equals(original.interfaces())) return;

        final Map<String, Set<String>> kept = ForeignHooks.weave(node, merged);
        final Map<String, List<MethodNode>> callers = callers(node, merged.keySet(), original.synthetic());
        // Every block and biome of a section has a palette entry, so its getters never return null.
        final Set<String> inert = ForeignHooks.inert(node, merged, node.name.equals(SECTION));
        callers.keySet().removeAll(inert);
        final Map<String, Set<String>> changed = new HashMap<>();
        final Map<String, Set<String>> inside = new HashMap<>();
        final Map<String, Set<String>> fast = new HashMap<>();
        final Set<String> wrappedEntries = new HashSet<>();
        for (String key : kept.keySet()) {
            int wrapper = key.indexOf("$mixinextras$wrapped$");
            if (wrapper < 0) continue;
            String root = key.substring(0, wrapper) + key.substring(key.indexOf('('));
            if (original.synthetic().containsKey(root) && !kept.containsKey(root)) wrappedEntries.add(root);
        }
        final Map<String, MethodNode> conditions = CONDITIONAL.contains(node.name) ? ForeignHooks.conditions(node, merged) : Map.of();
        final Map<String, Set<String>> conditional = new HashMap<>();
        final Set<String> replaced = new HashSet<>();
        for (MethodNode method : node.methods) {
            final String key = method.name + method.desc;
            final String mixin = merged.get(key);
            if (mixin == null || inert.contains(key)) continue;
            final Boolean synthetic = original.synthetic().get(key);
            if (synthetic != null || Annotations.getVisible(method, Overwrite.class) != null) {
                replaced.add(key);
                changed.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(method.name);
                inside.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(method.name);
                fast.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(method.name);
                if (synthetic == null || !synthetic) continue;
            }
            if (conditions.containsKey(key)) continue;
            addCallers(new Reached(key, isWrapper(method.name), false), mixin, callers, original.synthetic(),
                    changed, inside, fast, kept, wrappedEntries);
        }
        final Map<String, Set<String>> conditionsOf = new HashMap<>();
        conditions.forEach((key, condition) -> {
            final Map<String, Set<String>> reached = new HashMap<>();
            addCallers(new Reached(key, false, false), merged.get(key), callers, original.synthetic(),
                    reached, new HashMap<>(), new HashMap<>(), kept, wrappedEntries);
            reached.forEach((mixin, names) -> {
                conditional.computeIfAbsent(mixin, _ -> new TreeSet<>()).addAll(names);
                for (String target : names) conditionsOf.computeIfAbsent(target, _ -> new TreeSet<>()).add(condition.name);
            });
            node.methods.add(condition);
        });
        conditional.forEach((mixin, names) -> {
            names.removeAll(changed.getOrDefault(mixin, Set.of()));
            for (var changes : List.of(changed, inside, fast)) changes.computeIfAbsent(mixin, _ -> new TreeSet<>()).addAll(names);
        });

        final Set<String> interfaces = new HashSet<>(original.interfaces().size() * 2);
        for (String type : original.interfaces()) interfaces.add(type.replace('/', '.'));
        OBSERVED.put(node.name.replace('/', '.'), new Observed(changed, inside, fast, replaced, interfaces,
                OperationHooks.inspect(node, merged), validatingWriters(node, merged, original.paletteCalls()),
                node.name.equals(SECTION) ? ForeignHooks.watchers(node, merged, "setBlockState", "recalcBlockCounts") : Set.of(),
                conditional, conditionsOf, node.name.equals(SHAPES) ? ForeignHooks.forOwnObjects(node, merged) : Map.of()));
    }

    private static Set<String> validatingWriters(ClassNode node, Map<String, String> merged, List<String> original) {
        if (original.isEmpty() || merged.containsKey(PALETTE_WRITE)) return Set.of();
        var writers = new HashSet<String>();
        for (var method : node.methods) {
            if (!(method.name + method.desc).equals(PALETTE_WRITE)) continue;
            int index = 0;
            for (var instruction : method.instructions) {
                if (instruction instanceof InvokeDynamicInsnNode) return Set.of();
                if (!(instruction instanceof MethodInsnNode call)) continue;
                String origin = node.name.equals(call.owner) ? merged.get(call.name + call.desc) : null;
                if (origin != null && call.name.startsWith("modify$")
                        && WorldgenMixins.harmless(origin).contains(method.name)) continue;
                if (index == original.size()) return Set.of();
                String expected = original.get(index++);
                if (expected.equals(invocation(call))) continue;
                if (!expected.equals(ID_LOOKUP) || origin == null || !call.name.startsWith("redirect$")) return Set.of();
                var handler = node.methods.stream().filter(m -> m.name.equals(call.name) && m.desc.equals(call.desc))
                        .findFirst().orElse(null);
                if (handler == null || !ForeignHooks.validatingRedirect(handler, ID_LOOKUP)) return Set.of();
                writers.add(origin);
            }
            return index == original.size() ? Set.copyOf(writers) : Set.of();
        }
        return Set.of();
    }

    private static String invocation(MethodInsnNode call) {
        return "L" + call.owner + ";" + call.name + call.desc;
    }

    private static Map<String, List<MethodNode>> callers(ClassNode node, Set<String> merged,
                                                         Map<String, Boolean> original) {
        final Map<String, List<MethodNode>> callers = new HashMap<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.owner.equals(node.name)) {
                    addCaller(callers, call.name + call.desc, method, merged, original);
                } else if (instruction instanceof InvokeDynamicInsnNode dynamic) {
                    for (Object argument : dynamic.bsmArgs) {
                        if (argument instanceof Handle handle && handle.getOwner().equals(node.name)) {
                            addCaller(callers, handle.getName() + handle.getDesc(), method, merged, original);
                        }
                    }
                }
            }
        }
        return callers;
    }

    private static void addCaller(Map<String, List<MethodNode>> callers, String callee, MethodNode caller,
                                  Set<String> merged, Map<String, Boolean> original) {
        if (!merged.contains(callee) && Boolean.FALSE.equals(original.get(callee))) return;
        callers.computeIfAbsent(callee, _ -> new ArrayList<>(1)).add(caller);
    }

    private static boolean isWrapper(String name) {
        return name.startsWith("wrapMethod$");
    }

    private static void addCallers(Reached start, String mixin, Map<String, List<MethodNode>> callers,
                                   Map<String, Boolean> original, Map<String, Set<String>> changed,
                                   Map<String, Set<String>> inside, Map<String, Set<String>> fast,
                                   Map<String, Set<String>> kept, Set<String> wrappedEntries) {
        final List<Reached> pending = new ArrayList<>();
        final Set<Reached> seen = new HashSet<>();
        pending.add(start);
        seen.add(start);
        while (!pending.isEmpty()) {
            final Reached callee = pending.removeLast();
            for (MethodNode caller : callers.getOrDefault(callee.method(), List.of())) {
                final String key = caller.name + caller.desc;
                final Reached reached = new Reached(key, callee.wrapped() || isWrapper(caller.name),
                        callee.preserved() || kept.getOrDefault(key, Set.of()).contains(callee.method()));
                if (!seen.add(reached)) continue;
                final Boolean synthetic = original.get(key);
                if (synthetic != null) {
                    changed.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(caller.name);
                    if (!reached.wrapped()) {
                        inside.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(caller.name);
                    }
                    if (!reached.preserved() && (!reached.wrapped() || !wrappedEntries.contains(key))) {
                        fast.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(caller.name);
                    }
                }
                if (synthetic == null || synthetic) pending.add(reached);
            }
        }
    }
}
