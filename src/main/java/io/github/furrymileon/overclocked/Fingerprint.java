package io.github.furrymileon.overclocked;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

final class Fingerprint {
    static String owner(String target) {
        int hash = target.indexOf('#');
        return hash < 0 ? target : target.substring(0, hash);
    }

    static Map<String, String> methods(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        Map<String, String> result = new LinkedHashMap<>();
        for (var method : node.methods) {
            ClassWriter out = new ClassWriter(0);
            out.visit(node.version, Opcodes.ACC_PUBLIC, node.name, null, node.superName, null);
            method.accept(out);
            out.visitEnd();
            result.put(method.name + method.desc, sha256(out.toByteArray()));
        }
        return result;
    }

    static String digest(byte[] bytes, String target) {
        if (bytes == null) return null;
        int hash = target.indexOf('#');
        if (hash >= 0) {
            String selector = target.substring(hash + 1);
            ClassNode node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            ClassWriter out = new ClassWriter(0);
            out.visit(node.version, Opcodes.ACC_PUBLIC, node.name, null, node.superName, null);
            boolean found = false;
            for (var method : node.methods) {
                if (!selector.equals(method.name) && !selector.equals(method.name + method.desc)) continue;
                method.accept(out);
                found = true;
            }
            if (!found) return null;
            out.visitEnd();
            bytes = out.toByteArray();
        }
        return sha256(bytes);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
