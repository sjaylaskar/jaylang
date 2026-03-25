/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

public record ProjectFieldInfo(String ownerInternalName,
                               String name,
                               String descriptor,
                               TypeShape shape,
                               boolean staticField,
                               boolean mutable,
                               AccessLevel accessLevel) {
}
