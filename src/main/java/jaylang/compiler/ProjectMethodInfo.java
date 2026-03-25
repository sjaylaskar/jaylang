/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.List;

public record ProjectMethodInfo(String ownerInternalName,
                                String name,
                                List<String> parameterDescriptors,
                                List<TypeShape> parameterShapes,
                                String returnDescriptor,
                                TypeShape returnShape,
                                boolean staticMethod,
                                boolean interfaceMethod,
                                AccessLevel accessLevel) {
}
