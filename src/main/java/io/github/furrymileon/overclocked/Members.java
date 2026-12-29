package io.github.furrymileon.overclocked;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;

final class Members {
    static void apply(ClassNode target) {
        var members = new ClassNode();
        try (var in = Members.class.getResourceAsStream("/overclocked/" + target.name + ".members")) {
            new ClassReader(in).accept(members, 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        target.interfaces.addAll(members.interfaces);
        target.innerClasses.addAll(members.innerClasses);
        if (members.nestMembers != null) {
            if (target.nestMembers == null) target.nestMembers = new ArrayList<>();
            target.nestMembers.addAll(members.nestMembers);
        }
        for (var field : members.fields) {
            target.fields.removeIf(f -> f.name.equals(field.name));
            target.fields.add(field);
        }
        for (var method : members.methods) {
            target.methods.removeIf(m -> m.name.equals(method.name) && m.desc.equals(method.desc));
            target.methods.add(method);
        }
    }

    static void installObserver() {
        try {
            Class.forName("com.ishland.c2me.base.common.util.OverclockedMixinObserver").getMethod("install").invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Missing worldgen mixin observer", e);
        }
    }
}
