// SPDX-License-Identifier: LGPL-3.0-only
package com.ishland.c2me.base.common.util;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class ReviewedMixin {
    private ReviewedMixin() {}

    public static boolean matches(String name, String sha256) {
        try (var stream = ReviewedMixin.class.getResourceAsStream('/' + name.replace('.', '/') + ".class")) {
            if (stream == null) return false;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes());
            return sha256.equals(HexFormat.of().formatHex(digest));
        } catch (IOException unavailable) {
            return false;
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
