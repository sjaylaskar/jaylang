/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.List;

public enum AccessLevel {
    PUBLIC,
    PROTECTED,
    PACKAGE,
    PRIVATE;

    public static AccessLevel fromModifiers(List<String> modifiers, boolean defaultPublic) {
        if (modifiers.contains("public")) {
            return PUBLIC;
        }
        if (modifiers.contains("private")) {
            return PRIVATE;
        }
        if (modifiers.contains("protected")) {
            return PROTECTED;
        }
        return defaultPublic ? PUBLIC : PACKAGE;
    }
}
