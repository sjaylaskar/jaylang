/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.List;

public record TypeShape(String descriptor, List<TypeShape> arguments) {
    public TypeShape {
        arguments = arguments == null ? List.of() : List.copyOf(arguments);
    }

    public static TypeShape raw(String descriptor) {
        return new TypeShape(descriptor, List.of());
    }

    public static TypeShape fromSource(TypeResolver types,
                                       Ast.SourceFile file,
                                       java.util.Set<String> localTypeNames,
                                       String rawType,
                                       boolean allowVoid) {
        if (rawType == null || rawType.isBlank()) {
            return raw(allowVoid ? "V" : "Ljava/lang/Object;");
        }
        String descriptor = types.descriptor(file, rawType, localTypeNames, allowVoid);
        String trimmed = rawType.trim();
        int genericStart = trimmed.indexOf('<');
        int genericEnd = trimmed.lastIndexOf('>');
        if (genericStart < 0 || genericEnd <= genericStart) {
            return raw(descriptor);
        }
        String inside = trimmed.substring(genericStart + 1, genericEnd);
        List<TypeShape> arguments = new ArrayList<>();
        for (String part : splitTopLevelTypes(inside)) {
            arguments.add(box(fromSource(types, file, localTypeNames, stripWildcardType(part), false)));
        }
        return new TypeShape(descriptor, arguments);
    }

    public static TypeShape fromReflectType(Type type) {
        if (type == null) {
            return raw("Ljava/lang/Object;");
        }
        if (type instanceof Class<?> cls) {
            if (cls.isArray()) {
                return raw(descriptorOf(cls));
            }
            return raw(descriptorOf(cls));
        }
        if (type instanceof ParameterizedType parameterizedType) {
            Type rawType = parameterizedType.getRawType();
            if (rawType instanceof Class<?> rawClass) {
                List<TypeShape> arguments = new ArrayList<>();
                for (Type argument : parameterizedType.getActualTypeArguments()) {
                    arguments.add(box(fromReflectType(argument)));
                }
                return new TypeShape(descriptorOf(rawClass), arguments);
            }
        }
        if (type instanceof GenericArrayType genericArrayType) {
            TypeShape component = fromReflectType(genericArrayType.getGenericComponentType());
            return raw('[' + component.descriptor());
        }
        if (type instanceof WildcardType wildcardType) {
            Type[] upperBounds = wildcardType.getUpperBounds();
            if (upperBounds.length > 0) {
                return box(fromReflectType(upperBounds[0]));
            }
            return raw("Ljava/lang/Object;");
        }
        if (type instanceof TypeVariable<?> typeVariable) {
            Type[] bounds = typeVariable.getBounds();
            if (bounds.length > 0) {
                return box(fromReflectType(bounds[0]));
            }
            return raw("Ljava/lang/Object;");
        }
        return raw("Ljava/lang/Object;");
    }

    public static TypeShape box(TypeShape shape) {
        if (shape == null) {
            return raw("Ljava/lang/Object;");
        }
        return switch (shape.descriptor()) {
            case "Z" -> raw("Ljava/lang/Boolean;");
            case "B" -> raw("Ljava/lang/Byte;");
            case "C" -> raw("Ljava/lang/Character;");
            case "S" -> raw("Ljava/lang/Short;");
            case "I" -> raw("Ljava/lang/Integer;");
            case "J" -> raw("Ljava/lang/Long;");
            case "F" -> raw("Ljava/lang/Float;");
            case "D" -> raw("Ljava/lang/Double;");
            case "V" -> raw("Ljava/lang/Void;");
            default -> shape;
        };
    }

    public static String stripWildcardType(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.startsWith("? extends ")) {
            return trimmed.substring("? extends ".length()).trim();
        }
        if (trimmed.startsWith("? super ")) {
            return trimmed.substring("? super ".length()).trim();
        }
        if (trimmed.equals("?")) {
            return "Object";
        }
        return trimmed;
    }

    public static List<String> splitTopLevelTypes(String value) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int angleDepth = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '<' -> angleDepth++;
                case '>' -> angleDepth = Math.max(0, angleDepth - 1);
                case '[' -> bracketDepth++;
                case ']' -> bracketDepth = Math.max(0, bracketDepth - 1);
                case '(' -> parenDepth++;
                case ')' -> parenDepth = Math.max(0, parenDepth - 1);
                case ',' -> {
                    if (angleDepth == 0 && bracketDepth == 0 && parenDepth == 0) {
                        parts.add(current.toString().trim());
                        current.setLength(0);
                        continue;
                    }
                }
                default -> {
                }
            }
            current.append(ch);
        }
        if (!current.isEmpty()) {
            parts.add(current.toString().trim());
        }
        return parts;
    }

    private static String descriptorOf(Class<?> type) {
        if (type.isArray()) {
            return type.getName().replace('.', '/');
        }
        if (type.isPrimitive()) {
            if (type == void.class) return "V";
            if (type == boolean.class) return "Z";
            if (type == byte.class) return "B";
            if (type == char.class) return "C";
            if (type == short.class) return "S";
            if (type == int.class) return "I";
            if (type == long.class) return "J";
            if (type == float.class) return "F";
            if (type == double.class) return "D";
        }
        return 'L' + type.getName().replace('.', '/') + ';';
    }
}
