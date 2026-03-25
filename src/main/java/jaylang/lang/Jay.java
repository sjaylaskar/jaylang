/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class Jay {
    private Jay() {
    }

    public static void print(Object value) {
        System.out.print(value);
    }

    public static void println(Object value) {
        System.out.println(value);
    }

    @SafeVarargs
    public static <T> List<T> list(T... values) {
        return java.util.Collections.unmodifiableList(new ArrayList<>(Arrays.asList(values)));
    }

    @SafeVarargs
    public static <T> List<T> mutableList(T... values) {
        return new ArrayList<>(Arrays.asList(values));
    }

    @SafeVarargs
    public static <T> Set<T> set(T... values) {
        return new LinkedHashSet<>(Arrays.asList(values));
    }

    public static Seq<Integer> range(int startInclusive, int endExclusive) {
        return Seq.range(startInclusive, endExclusive);
    }

    public static String arg(String[] args, int index, String fallback) {
        if (args == null || index < 0 || index >= args.length) {
            return fallback;
        }
        String value = args[index];
        return value == null ? fallback : value;
    }

    public static int intArg(String[] args, int index, int fallback) {
        String value = arg(args, index, null);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return Integer.parseInt(value);
    }

    public static long longArg(String[] args, int index, long fallback) {
        String value = arg(args, index, null);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return Long.parseLong(value);
    }
}
