/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.List;

public record ProjectConstructorInfo(String ownerInternalName,
                                     List<String> parameterDescriptors,
                                     List<TypeShape> parameterShapes,
                                     AccessLevel accessLevel) {
}
